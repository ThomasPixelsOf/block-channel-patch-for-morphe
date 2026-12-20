package app.morphe.extension.youtube.blocklist;

import androidx.annotation.NonNull;
import java.util.Locale;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.youtube.patches.components.BlocklistFilter;
import app.morphe.extension.youtube.settings.Settings;

/**
 * Blocked channels and blocked words, as shown on the blocklist screen.
 *
 * <p>The channels are kept as JSON (id, name, logo and on/off state). Each change also rewrites
 * {@link Settings#BLOCKLIST_CHANNELS}, the plain list of names that {@link BlocklistFilter} reads.
 * The words are kept directly in {@link Settings#BLOCKLIST_WORDS}, one per line,
 * where a leading {@link BlocklistFilter#DISABLED_PREFIX} turns an entry off.
 */
public final class BlocklistStore {

    public static final class Channel {
        public final String id;
        public final String name;
        public final String handle;
        public final String avatarUrl;
        public final boolean enabled;

        public Channel(@NonNull String id, @NonNull String name, @NonNull String handle,
                       @NonNull String avatarUrl, boolean enabled) {
            this.id = id;
            this.name = name;
            this.handle = handle;
            this.avatarUrl = avatarUrl;
            this.enabled = enabled;
        }

        Channel withEnabled(boolean value) {
            return new Channel(id, name, handle, avatarUrl, value);
        }
    }

    public static final class Word {
        public final String text;
        public final boolean enabled;

        Word(String text, boolean enabled) {
            this.text = text;
            this.enabled = enabled;
        }
    }

    private static final String EMPTY_LIST = "[]";
    private static final String EXPORT_TYPE = "morphe_blocklist";

    private BlocklistStore() {
    }

    // region Backup, export and import

    public static synchronized boolean hasBackup() {
        return !EMPTY_LIST.equals(Settings.BLOCKLIST_CHANNEL_BACKUP.get());
    }

    /**
     * Adds the channels of the automatic backup that are missing. Nothing is ever removed.
     *
     * @return How many channels were added.
     */
    public static synchronized int restoreBackup() {
        try {
            return mergeChannels(new JSONArray(Settings.BLOCKLIST_CHANNEL_BACKUP.get()));
        } catch (JSONException ex) {
            Logger.printException(() -> "Could not restore the backup", ex);
            return 0;
        }
    }

    /**
     * @return The channels and the words as a file that {@link #importJson(String)} reads back.
     */
    @NonNull
    public static synchronized String exportJson() throws JSONException {
        JSONArray words = new JSONArray();
        for (Word word : getWords()) {
            words.put(new JSONObject().put("text", word.text).put("enabled", word.enabled));
        }
        return new JSONObject()
                .put("type", EXPORT_TYPE)
                .put("version", 1)
                .put("channels", new JSONArray(Settings.BLOCKLIST_CHANNEL_DATA.get()))
                .put("words", words)
                .toString(2);
    }

    /**
     * Merges an exported file into the lists. Entries that are already present are kept as they are,
     * and nothing is removed, so an empty or partial file cannot erase the lists.
     *
     * @return How many channels and how many words were added.
     * @throws JSONException If the text is not a file made by {@link #exportJson()}.
     */
    @NonNull
    public static synchronized int[] importJson(@NonNull String json) throws JSONException {
        JSONObject root = new JSONObject(json);
        if (!EXPORT_TYPE.equals(root.optString("type"))) {
            throw new JSONException("Not a blocklist file");
        }

        int channelsAdded = mergeChannels(root.optJSONArray("channels"));

        int wordsAdded = 0;
        JSONArray words = root.optJSONArray("words");
        if (words != null) {
            List<Word> current = getWords();
            for (int i = 0, length = Math.min(words.length(), MAX_WORDS); i < length; i++) {
                if (current.size() >= MAX_WORDS) break;
                JSONObject entry = words.optJSONObject(i);
                if (entry == null) continue;
                String text = cleanText(entry.optString("text")).replace('\n', ' ');
                if (text.startsWith(BlocklistFilter.DISABLED_PREFIX)) continue;
                if (text.length() < BlocklistFilter.MINIMUM_ENTRY_LENGTH) continue;

                boolean present = false;
                for (Word word : current) {
                    if (word.text.equalsIgnoreCase(text)) {
                        present = true;
                        break;
                    }
                }
                if (!present) {
                    current.add(new Word(text, entry.optBoolean("enabled", true)));
                    wordsAdded++;
                }
            }
            if (wordsAdded > 0) saveWords(current);
        }

        if (channelsAdded > 0 || wordsAdded > 0) Settings.BLOCKLIST_ENABLED.save(true);
        return new int[]{channelsAdded, wordsAdded};
    }

    // region Checks of imported data. A list file can come from anywhere, so nothing in it is trusted.

    public static final int MAX_IMPORT_BYTES = 4 * 1024 * 1024;
    private static final int MAX_CHANNELS = 20000;
    private static final int MAX_WORDS = 5000;
    private static final int MAX_TEXT_LENGTH = 200;
    private static final java.util.regex.Pattern CHANNEL_ID = java.util.regex.Pattern.compile("UC[A-Za-z0-9_-]{22}");

    /** @return true for an https address on one of the servers YouTube uses for channel logos. */
    public static boolean isSafeAvatarUrl(@Nullable String url) {
        if (url == null || url.isEmpty()) return false;
        try {
            java.net.URI uri = new java.net.URI(url);
            if (!"https".equals(uri.getScheme()) || uri.getUserInfo() != null || uri.getPort() != -1) return false;
            String host = uri.getHost();
            if (host == null) return false;
            host = host.toLowerCase(Locale.ROOT);
            return host.endsWith(".ggpht.com") || host.endsWith(".googleusercontent.com")
                    || host.endsWith(".ytimg.com");
        } catch (Exception ex) {
            return false;
        }
    }

    /** Removes control characters and cuts overlong text. */
    private static String cleanText(@Nullable String text) {
        if (text == null) return "";
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < text.length() && out.length() < MAX_TEXT_LENGTH; i++) {
            char c = text.charAt(i);
            out.append(Character.isISOControl(c) ? ' ' : c);
        }
        return out.toString().strip();
    }

    // endregion

    private static int mergeChannels(@Nullable JSONArray imported) {
        if (imported == null) return 0;

        List<Channel> channels = getChannels();
        int added = 0;
        for (int i = 0, length = Math.min(imported.length(), MAX_CHANNELS); i < length; i++) {
            if (channels.size() >= MAX_CHANNELS) break;
            JSONObject json = imported.optJSONObject(i);
            if (json == null) continue;

            String id = json.optString("id");
            if (!CHANNEL_ID.matcher(id).matches()) continue;

            boolean present = false;
            for (Channel channel : channels) {
                if (channel.id.equals(id)) {
                    present = true;
                    break;
                }
            }
            if (!present) {
                String avatar = json.optString("avatar");
                channels.add(new Channel(id, cleanText(json.optString("name")), cleanText(json.optString("handle")),
                        isSafeAvatarUrl(avatar) ? avatar : "", json.optBoolean("enabled", true)));
                added++;
            }
        }
        if (added > 0) saveChannels(channels);
        return added;
    }

    // endregion

    // region Channels

    @NonNull
    public static synchronized List<Channel> getChannels() {
        List<Channel> channels = new ArrayList<>();
        try {
            JSONArray array = new JSONArray(Settings.BLOCKLIST_CHANNEL_DATA.get());
            for (int i = 0, length = array.length(); i < length; i++) {
                JSONObject json = array.getJSONObject(i);
                channels.add(new Channel(
                        json.optString("id"),
                        json.optString("name"),
                        json.optString("handle"),
                        json.optString("avatar"),
                        json.optBoolean("enabled", true)
                ));
            }
        } catch (JSONException ex) {
            Logger.printException(() -> "Could not read blocked channels", ex);
        }
        return channels;
    }

    private static void saveChannels(List<Channel> channels) {
        try {
            JSONArray array = new JSONArray();
            StringBuilder names = new StringBuilder();
            for (Channel channel : channels) {
                array.put(new JSONObject()
                        .put("id", channel.id)
                        .put("name", channel.name)
                        .put("handle", channel.handle)
                        .put("avatar", channel.avatarUrl)
                        .put("enabled", channel.enabled));

                // Lines are the names, which is what the video cards contain.
                String name = channel.name.replace('\n', ' ').strip();
                if (!name.isEmpty()) {
                    if (names.length() > 0) names.append('\n');
                    if (!channel.enabled) names.append(BlocklistFilter.DISABLED_PREFIX);
                    names.append(name);
                }
            }
            // Keep the previous version, so a mistake or a bad import can be undone.
            String previous = Settings.BLOCKLIST_CHANNEL_DATA.get();
            String next = array.toString();
            if (!previous.equals(next) && !EMPTY_LIST.equals(previous)) {
                Settings.BLOCKLIST_CHANNEL_BACKUP.save(previous);
            }
            Settings.BLOCKLIST_CHANNEL_DATA.save(next);
            Settings.BLOCKLIST_CHANNELS.save(names.toString());
        } catch (JSONException ex) {
            Logger.printException(() -> "Could not save blocked channels", ex);
        }
        writeSharedCopy();
    }

    /**
     * Keeps a copy of the whole list (same format as the export) in the app's folder of the shared
     * storage, Android/data/&lt;package&gt;/files/blocklist-export.json, so a computer can save it
     * with adb before an update, without going through the screens. Never read back by the app.
     */
    public static void writeSharedCopy() {
        try {
            String json;
            synchronized (BlocklistStore.class) {
                json = exportJson();
            }
            if (getChannels().isEmpty() && getWords().isEmpty()) return; // Never overwrite with nothing.
            app.morphe.extension.shared.Utils.runOnBackgroundThread(() -> {
                try {
                    java.io.File dir = app.morphe.extension.shared.Utils.getContext().getExternalFilesDir(null);
                    if (dir == null) return;
                    java.io.File file = new java.io.File(dir, "blocklist-export.json");
                    java.nio.file.Files.write(file.toPath(), json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    //noinspection ResultOfMethodCallIgnored
                    file.setReadable(true, false);
                } catch (Exception ex) {
                    Logger.printDebug(() -> "Could not write the shared copy of the blocklist", ex);
                }
            });
        } catch (Exception ex) {
            Logger.printDebug(() -> "Could not prepare the shared copy of the blocklist", ex);
        }
    }

    public static synchronized boolean isBlocked(@Nullable String channelId) {
        if (channelId == null || channelId.isEmpty()) return false;
        for (Channel channel : getChannels()) {
            if (channel.enabled && channel.id.equals(channelId)) return true;
        }
        return false;
    }

    /**
     * Adds the channel, or turns it back on if it is already in the list.
     * Also turns the blocklist itself on, so a blocked channel is never silently ignored.
     */
    public static synchronized void blockChannel(@NonNull Channel channel) {
        List<Channel> channels = getChannels();
        boolean found = false;
        for (int i = 0; i < channels.size(); i++) {
            if (channels.get(i).id.equals(channel.id)) {
                channels.set(i, channels.get(i).withEnabled(true));
                found = true;
                break;
            }
        }
        if (!found) channels.add(new Channel(channel.id, channel.name, channel.handle, channel.avatarUrl, true));
        saveChannels(channels);
        Settings.BLOCKLIST_ENABLED.save(true);
        BlocklistLog.event("channel_blocked", "channel=" + BlocklistLog.shorten(channel.id)
                + " total=" + channels.size());
        // Its number of videos joins the total of the Blocked tab.
        BlocklistVideoCounts.refresh(null);
        // Optional: the name also becomes a blocked word, for videos of other channels about it.
        if (Settings.BLOCKLIST_NAME_AS_WORD.get() && channel.name != null
                && !channel.name.equals(channel.id)) {
            addWord(channel.name);
        }
    }

    public static synchronized void setChannelEnabled(@NonNull String channelId, boolean enabled) {
        List<Channel> channels = getChannels();
        for (int i = 0; i < channels.size(); i++) {
            if (channels.get(i).id.equals(channelId)) {
                channels.set(i, channels.get(i).withEnabled(enabled));
                break;
            }
        }
        saveChannels(channels);
        BlocklistLog.event(enabled ? "channel_enabled" : "channel_disabled",
                "channel=" + BlocklistLog.shorten(channelId));
    }

    public static synchronized void removeChannel(@NonNull String channelId) {
        List<Channel> channels = getChannels();
        channels.removeIf(channel -> channel.id.equals(channelId));
        saveChannels(channels);
        BlocklistLog.event("channel_removed", "channel=" + BlocklistLog.shorten(channelId)
                + " total=" + channels.size());
    }

    // endregion

    // region Words

    @NonNull
    public static synchronized List<Word> getWords() {
        List<Word> words = new ArrayList<>();
        for (String line : Settings.BLOCKLIST_WORDS.get().split("\n")) {
            String text = line.strip();
            if (text.isEmpty()) continue;
            boolean enabled = !text.startsWith(BlocklistFilter.DISABLED_PREFIX);
            if (!enabled) text = text.substring(BlocklistFilter.DISABLED_PREFIX.length()).strip();
            if (!text.isEmpty()) words.add(new Word(text, enabled));
        }
        return words;
    }

    private static void saveWords(List<Word> words) {
        StringBuilder lines = new StringBuilder();
        for (Word word : words) {
            if (lines.length() > 0) lines.append('\n');
            if (!word.enabled) lines.append(BlocklistFilter.DISABLED_PREFIX);
            lines.append(word.text);
        }
        Settings.BLOCKLIST_WORDS.save(lines.toString());
        writeSharedCopy();
    }

    /**
     * @return false if the word is too short to be filtered, or is already in the list.
     */
    public static synchronized boolean addWord(@NonNull String text) {
        String word = text.replace('\n', ' ').strip();
        if (word.length() < BlocklistFilter.MINIMUM_ENTRY_LENGTH) return false;

        List<Word> words = getWords();
        for (int i = 0; i < words.size(); i++) {
            if (words.get(i).text.equalsIgnoreCase(word)) {
                if (words.get(i).enabled) return false;
                words.set(i, new Word(words.get(i).text, true));
                saveWords(words);
                Settings.BLOCKLIST_ENABLED.save(true);
                return true;
            }
        }
        words.add(new Word(word, true));
        saveWords(words);
        Settings.BLOCKLIST_ENABLED.save(true);
        return true;
    }

    public static synchronized void setWordEnabled(@NonNull String text, boolean enabled) {
        List<Word> words = getWords();
        for (int i = 0; i < words.size(); i++) {
            if (words.get(i).text.equals(text)) {
                words.set(i, new Word(text, enabled));
                break;
            }
        }
        saveWords(words);
    }

    public static synchronized void removeWord(@NonNull String text) {
        List<Word> words = getWords();
        words.removeIf(word -> word.text.equals(text));
        saveWords(words);
    }

    // endregion
}
