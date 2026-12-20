package app.morphe.extension.youtube.patches.components;

import static app.morphe.extension.shared.StringRef.str;

import android.app.Activity;
import android.content.Context;
import android.media.AudioManager;
import android.view.KeyEvent;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

import app.morphe.extension.shared.ByteTrieSearch;
import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.ResourceType;
import app.morphe.extension.shared.ResourceUtils;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.patches.components.BufferAsciiStrings;
import app.morphe.extension.shared.patches.components.ContextInterface;
import app.morphe.extension.shared.patches.components.Filter;
import app.morphe.extension.shared.patches.components.StringFilterGroup;
import app.morphe.extension.youtube.blocklist.BlocklistLog;
import app.morphe.extension.youtube.blocklist.BlocklistSearchNotice;
import app.morphe.extension.youtube.blocklist.BlocklistStore;
import app.morphe.extension.youtube.blocklist.BlocklistSweeper;
import app.morphe.extension.youtube.patches.VideoInformation;
import app.morphe.extension.youtube.settings.Settings;

/**
 * Makes the blocked channels and blocked words disappear from YouTube.
 *
 * <p>A blocked channel is recognised by its channel id, never by its name, so a video that only
 * mentions the channel is left alone. The id is in every card of the channel: videos, Shorts,
 * posts, comments, the channel card and the channel page. Words are matched in the whole video card,
 * which is what makes them useful against spoilers.
 *
 * <p>Opening a blocked channel, or one of its videos, by a link, a notification or autoplay
 * leaves the page again, so the channel cannot be reached.
 *
 * <p>Entries of the word list that start with {@link #DISABLED_PREFIX} are kept but ignored.
 */
@SuppressWarnings("unused")
public final class BlocklistFilter extends Filter {

    /** Marks a list entry as present but turned off. */
    public static final String DISABLED_PREFIX = "#";

    /** Shorter entries are ignored, as they would hide far too many videos. */
    public static final int MINIMUM_ENTRY_LENGTH = 3;

    /** Closing the page twice would leave the app, and a page header is made of many components. */
    private static final long CLOSE_PAGE_MINIMUM_INTERVAL_MILLISECONDS = 2500;

    // region Filter groups. The place is the name used in the log counters.

    /** Video cards of the feeds, the search results and the suggestions. Words are matched here too. */
    private final StringFilterGroup videoCardFilter = new StringFilterGroup(
            Settings.BLOCKLIST_ENABLED,
            "home_video_with_context.e",
            "search_video_with_context.e",
            "video_with_context.e",
            "related_video_with_context.e",
            "video_lockup_with_attachment.e",
            "compact_video.e"
    );

    /** Video cards inside a shelf, such as the latest videos of a channel in the search results. */
    private final StringFilterGroup shelfCardFilter = new StringFilterGroup(
            Settings.BLOCKLIST_ENABLED, "video_card.e");

    /** The card of a channel, such as in the search results. */
    private final StringFilterGroup channelCardFilter = new StringFilterGroup(
            Settings.BLOCKLIST_ENABLED, "compact_channel.e");

    /** Community posts of a channel. Component names are the ones the Morphe post filter uses. */
    private final StringFilterGroup postFilter = new StringFilterGroup(
            Settings.BLOCKLIST_ENABLED,
            "images_post_responsive_root.e",
            "images_post_root.e",
            "images_post_root_slim.e",
            "options_post_responsive_root.e",
            "options_post_root.e",
            "poll_post_responsive_root.e",
            "poll_post_root.e",
            "post_base_wrapper_slim.e",
            "shared_post_responsive_root.e",
            "shared_post_root.e",
            "text_post_responsive_root.e",
            "text_post_root.e",
            "text_post_root_slim.e",
            "videos_post_responsive_root.e",
            "videos_post_root.e"
    );

    /** Shorts cells of the feeds and the search results. */
    private final StringFilterGroup shortsCardFilter = new StringFilterGroup(
            Settings.BLOCKLIST_ENABLED,
            "shorts_lockup_cell.e",
            "shorts_video_cell",
            "inline_shorts",
            "shorts_pivot_item.e"
    );

    /** Comments, so the comments of a blocked channel disappear too. */
    private final StringFilterGroup commentFilter = new StringFilterGroup(
            Settings.BLOCKLIST_ENABLED, "comment_thread.e");

    /** Videos listed on a channel page. */
    private final StringFilterGroup channelPageVideosFilter = new StringFilterGroup(
            Settings.BLOCKLIST_ENABLED, "grid_video_wrapper.e");

    /**
     * A whole shelf, such as "latest posts of a channel". Hidden only when every channel id in it
     * is blocked, so a shelf that mixes blocked and other channels stays, and only
     * the cards of the blocked channels disappear from it.
     */
    private final StringFilterGroup shelfFilter = new StringFilterGroup(
            Settings.BLOCKLIST_ENABLED, "horizontal_shelf.e");

    /** The header of a channel page. If it is the page of a blocked channel, the page is closed. */
    private final StringFilterGroup channelPageFilter = new StringFilterGroup(
            Settings.BLOCKLIST_ENABLED, "page_header.e");

    // endregion

    private static long lastPageClosed;
    private static boolean observingVideoChannel;

    private volatile String lastChannelsParsed;
    private volatile String lastWordsParsed;
    private volatile ByteTrieSearch channelIdSearch;
    private volatile ByteTrieSearch wordSearch;
    private volatile Set<String> blockedIds = Set.of();
    /** "– Name - ": how the description of a card lists its author, for the cards that hold no channel id. */
    private volatile Set<String> authorMarkers = Set.of();

    private static Set<String> collectAuthorMarkers() {
        Set<String> markers = new LinkedHashSet<>();
        for (BlocklistStore.Channel channel : BlocklistStore.getChannels()) {
            if (channel.enabled && channel.name.length() >= 3 && !channel.name.equals(channel.id)) {
                markers.add("– " + channel.name + " - ");
            }
        }
        return markers;
    }

    /**
     * Some cards, such as the videos of the "more about this game" shelves, do not carry the id of
     * their channel. Their description still lists the author in a fixed place between dashes,
     * so a video that only mentions the name in its title is not matched.
     */
    private boolean authorIsBlocked(@Nullable String description) {
        if (description == null || description.isEmpty()) return false;
        for (String marker : authorMarkers) {
            if (description.contains(marker)) return true;
        }
        return false;
    }

    public BlocklistFilter() {
        addPathCallbacks(videoCardFilter, shelfCardFilter, channelCardFilter, postFilter,
                shortsCardFilter, commentFilter, channelPageVideosFilter, shelfFilter, channelPageFilter);

        BlocklistLog.logStartup();
        BlocklistSweeper.ensureStarted();

        synchronized (BlocklistFilter.class) {
            if (!observingVideoChannel) {
                observingVideoChannel = true;
                VideoInformation.onChannelIdChange.addObserver(BlocklistFilter::onVideoChannelKnown);
            }
        }
        // Lists are parsed on the first call to isFiltered().
    }

    // region Lists

    /**
     * @return the active (not disabled, long enough) entries of a raw word list.
     */
    @NonNull
    public static Set<String> activeEntries(@NonNull String rawList) {
        Set<String> entries = new LinkedHashSet<>();
        for (String line : rawList.split("\n")) {
            String entry = line.strip();
            if (entry.isEmpty() || entry.startsWith(DISABLED_PREFIX)) continue;
            if (entry.length() < MINIMUM_ENTRY_LENGTH) continue;
            entries.add(entry);
        }
        return entries;
    }

    private static ByteTrieSearch buildWordSearch(String rawList) {
        ByteTrieSearch search = new ByteTrieSearch();
        Locale defaultLocale = Locale.getDefault();
        for (String entry : activeEntries(rawList)) {
            // Buffers are matched case-sensitively, so add the usual casing variants.
            Set<String> variations = new LinkedHashSet<>();
            variations.add(entry);
            variations.add(entry.toLowerCase(Locale.ROOT));
            variations.add(entry.toLowerCase(defaultLocale));
            variations.add(entry.toUpperCase(Locale.ROOT));
            variations.add(entry.toUpperCase(defaultLocale));
            // Titles usually start their words with a capital ("Mario Kart"), which none of the
            // variants above give for an entry typed in lower case.
            String lower = entry.toLowerCase(defaultLocale);
            variations.add(capitalizeFirst(lower, defaultLocale));
            variations.add(capitalizeWords(lower, defaultLocale));
            for (String variation : variations) {
                search.addPattern(variation.getBytes(StandardCharsets.UTF_8));
            }
        }
        return search;
    }

    private static String capitalizeFirst(String text, Locale locale) {
        if (text.isEmpty()) return text;
        return text.substring(0, 1).toUpperCase(locale) + text.substring(1);
    }

    private static String capitalizeWords(String text, Locale locale) {
        StringBuilder out = new StringBuilder(text.length());
        boolean start = true;
        for (int i = 0; i < text.length(); i++) {
            String c = text.substring(i, i + 1);
            out.append(start ? c.toUpperCase(locale) : c);
            start = Character.isWhitespace(text.charAt(i));
        }
        return out.toString();
    }

    private boolean holdsBlockedWord(byte[] buffer) {
        ByteTrieSearch words = wordSearch;
        if (words == null) return false;
        if (words.matches(buffer)) return true;
        // Letter case is ignored: the card is compared again with its ASCII letters in lower case
        // (accented letters keep the lower and upper case variants added to the patterns).
        byte[] lower = new byte[buffer.length];
        for (int i = 0; i < buffer.length; i++) {
            byte b = buffer[i];
            lower[i] = (b >= 'A' && b <= 'Z') ? (byte) (b + 32) : b;
        }
        return words.matches(lower);
    }

    private static Set<String> collectBlockedIds() {
        Set<String> ids = new LinkedHashSet<>();
        for (BlocklistStore.Channel channel : BlocklistStore.getChannels()) {
            if (channel.enabled && !channel.id.isEmpty()) ids.add(channel.id);
        }
        return ids;
    }

    private static ByteTrieSearch buildChannelIdSearch(Set<String> ids) {
        ByteTrieSearch search = new ByteTrieSearch();
        for (String id : ids) search.addPattern(id.getBytes(StandardCharsets.UTF_8));
        return search;
    }

    // Synchronized because Litho filters on several threads.
    private synchronized void reparseIfNeeded() {
        String channels = Settings.BLOCKLIST_CHANNEL_DATA.get();
        String words = Settings.BLOCKLIST_WORDS.get();

        // Reference comparison is intentional: the setting returns the same instance until it changes.
        //noinspection StringEquality
        if (channels != lastChannelsParsed) {
            Set<String> ids = collectBlockedIds();
            blockedIds = ids;
            authorMarkers = collectAuthorMarkers();
            channelIdSearch = buildChannelIdSearch(ids);
            lastChannelsParsed = channels;
            Logger.printDebug(() -> "Blocklist channels reloaded: " + ids.size());
        }
        //noinspection StringEquality
        if (words != lastWordsParsed) {
            wordSearch = buildWordSearch(words);
            lastWordsParsed = words;
            Logger.printDebug(() -> "Blocklist words: " + activeEntries(words));
        }
    }

    // endregion

    // region Filtering

    @Override
    public boolean isFiltered(ContextInterface contextInterface,
                              String identifier,
                              String accessibility,
                              CharSequence path,
                              byte[] buffer,
                              BufferAsciiStrings asciiStrings,
                              StringFilterGroup matchedGroup,
                              FilterContentType contentType,
                              int contentIndex) {
        // Every component below a card also starts with the path of the card, so Litho calls this
        // for all of them. Only the component itself is examined, not its many children,
        // which would mean scanning their large buffers again and again.
        if (!isOwnComponent(path, matchedGroup)) return false;

        // The screen is not there yet when the filter is created, so this is retried until it is.
        BlocklistSweeper.ensureStarted();

        final long startNanos = System.nanoTime();
        currentAccessibility.set(accessibility);
        currentBuffer.set(buffer);
        try {
            reparseIfNeeded();
            BlocklistLog.examined();

            if (matchedGroup == channelPageFilter) {
                final boolean blockedPage = holdsBlockedId(buffer);
                if (blockedPage) closeBlockedChannelPage(buffer);
                return blockedPage;
            }

            if (matchedGroup == shelfFilter) {
                return hideIf(holdsOnlyBlockedIds(buffer), "shelf", path, buffer);
            }

            if (matchedGroup == shelfCardFilter) {
                if (hideIf(holdsBlockedId(buffer) || authorIsBlocked(accessibility), "shelf_video", path, buffer)) return true;
                return hideWord(holdsBlockedWord(buffer), path);
            }
            if (matchedGroup == shortsCardFilter) {
                if (hideIf(holdsBlockedId(buffer), "short", path, buffer)) return true;
                return hideWord(holdsBlockedWord(buffer), path);
            }
            if (matchedGroup == channelCardFilter) {
                if (hideIf(holdsBlockedId(buffer), "channel_card", path, buffer)) return true;
                // A channel whose name holds a blocked word ("Zelda") goes too.
                if (holdsBlockedWord(buffer)) {
                    BlocklistLog.hidden("channel_card_word", typeOf(path), "");
                    return true;
                }
                return false;
            }
            if (matchedGroup == postFilter) return hideIf(holdsBlockedId(buffer), "post", path, buffer);
            if (matchedGroup == commentFilter) return hideIf(holdsBlockedId(buffer), "comment", path, buffer);
            if (matchedGroup == channelPageVideosFilter) {
                return hideIf(holdsBlockedId(buffer), "channel_page_video", path, buffer);
            }

            // Video cards. isOwnComponent already left out the inner text and thumbnail components,
            // and a card inside a shelf (the "more about this game" shelves) is not at index 0.
            final boolean hidden = hideIf(holdsBlockedId(buffer) || authorIsBlocked(accessibility), "video", path, buffer)
                    || hideWord(holdsBlockedWord(buffer), path);
            BlocklistSearchNotice.onSearchResult(hidden);
            return hidden;
        } catch (Exception ex) {
            // A bug here must never break the feed.
            Logger.printException(() -> "Blocklist filter failure", ex);
            BlocklistLog.error("isFiltered", ex);
        } finally {
            BlocklistLog.perf(System.nanoTime() - startNanos);
        }
        return false;
    }

    /**
     * @return true if the component that is being built is the one of the group, and not one of its
     *         children. Segments of the path that hold a component name contain ".e" (as in ".eml");
     *         the others are ids and layout markers.
     */
    /** The card being examined, on the Litho thread that examines it, for the unique video count. */
    private static final ThreadLocal<String> currentAccessibility = new ThreadLocal<>();
    private static final ThreadLocal<byte[]> currentBuffer = new ThreadLocal<>();

    private static void countVideo(String place, CharSequence path) {
        final boolean isVideo = !place.equals("channel_card") && !place.equals("post")
                && !place.equals("comment") && !place.equals("shelf");
        BlocklistLog.detail(place, typeOf(path));
        if (isVideo) {
            BlocklistLog.uniqueVideo(currentAccessibility.get(), currentBuffer.get(), place.equals("short"), place.equals("word"));
        }
    }

    private static boolean hideWord(boolean hasWord, CharSequence path) {
        if (!hasWord) return false;
        countVideo("word", path);
        BlocklistLog.hidden("word", typeOf(path), "");
        Logger.printDebug(() -> "Hid card with blocked word, path: " + path);
        return true;
    }

    private static boolean isOwnComponent(CharSequence path, StringFilterGroup group) {
        String text = path.toString();
        int end = text.length();
        while (end > 0) {
            int start = text.lastIndexOf('|', end - 1) + 1;
            String segment = text.substring(start, end);
            if (segment.contains(".e")) {
                for (CharSequence pattern : group.filters) {
                    if (segment.contains(pattern)) return true;
                }
                return false;
            }
            end = start - 1;
        }
        return true; // Unknown shape: stay safe and examine it.
    }

    private boolean hideIf(boolean condition, String place, CharSequence path, byte[] buffer) {
        if (!condition) return false;

        countVideo(place, path);
        BlocklistLog.hidden(place, typeOf(path), firstBlockedId(buffer));
        Logger.printDebug(() -> "Hid " + place + " of a blocked channel, path: " + path);
        return true;
    }

    private boolean holdsBlockedId(byte[] buffer) {
        ByteTrieSearch search = channelIdSearch;
        return search != null && search.matches(buffer);
    }

    /**
     * @return true if the buffer holds at least one channel id, and all of them are blocked.
     */
    private boolean holdsOnlyBlockedIds(byte[] buffer) {
        Set<String> blocked = blockedIds;
        if (blocked.isEmpty()) return false;

        boolean foundAny = false;
        for (int i = 0; i + 24 <= buffer.length; i++) {
            if (!isChannelIdAt(buffer, i)) continue;

            foundAny = true;
            if (!blocked.contains(new String(buffer, i, 24, StandardCharsets.US_ASCII))) return false;
            i += 23;
        }
        return foundAny;
    }

    @Nullable
    private String firstBlockedId(byte[] buffer) {
        Set<String> blocked = blockedIds;
        for (int i = 0; i + 24 <= buffer.length; i++) {
            if (!isChannelIdAt(buffer, i)) continue;

            String id = new String(buffer, i, 24, StandardCharsets.US_ASCII);
            if (blocked.contains(id)) return id;
            i += 23;
        }
        return null;
    }

    /** A channel id is "UC" followed by 22 letters, digits, underscores or dashes. */
    private static boolean isChannelIdAt(byte[] buffer, int index) {
        if (buffer[index] != 'U' || buffer[index + 1] != 'C') return false;

        for (int j = index + 2; j < index + 24; j++) {
            byte b = buffer[j];
            if (!((b >= 'A' && b <= 'Z') || (b >= 'a' && b <= 'z') || (b >= '0' && b <= '9')
                    || b == '_' || b == '-')) {
                return false;
            }
        }
        return true;
    }

    /** The first component of a path, without the numbers that change from one card to the next. */
    private static String typeOf(CharSequence path) {
        String text = path.toString();
        int end = text.indexOf('|');
        String first = end < 0 ? text : text.substring(0, end);
        return first.replaceAll("-(js-)?fe$", "");
    }

    // endregion

    // region Leaving a blocked page

    /**
     * A video of a blocked channel was opened, such as by a shared link, a notification or autoplay:
     * stop it and leave the player.
     */
    private static void onVideoChannelKnown(String channelId) {
        if (!Settings.BLOCKLIST_ENABLED.get() || !BlocklistStore.isBlocked(channelId)) return;
        if (!canLeavePage()) return;

        BlocklistLog.event("video_closed", "channel=" + BlocklistLog.shorten(channelId));
        BlocklistLog.hidden("video_opened", "player", channelId);
        Utils.runOnMainThread(() -> {
            Activity activity = Utils.getActivity();
            if (activity == null) return;

            AudioManager audio = (AudioManager) activity.getSystemService(Context.AUDIO_SERVICE);
            if (audio != null) {
                audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE));
                audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE));
            }
            Utils.showToastShort(str("morphe_blocklist_channel_blocked_toast"));
            activity.onBackPressed();

            // Leaving the player turns it into the miniplayer, which is closed too.
            // It appears with an animation, so it's tried twice.
            Utils.runOnMainThreadDelayed(BlocklistFilter::closeMiniplayer, 500);
            Utils.runOnMainThreadDelayed(BlocklistFilter::closeMiniplayer, 1300);
        });
    }

    /**
     * Leaves the page of a blocked channel, as if the back button was pressed.
     */
    private void closeBlockedChannelPage(byte[] buffer) {
        if (!canLeavePage()) return;

        BlocklistLog.event("page_closed", "channel=" + BlocklistLog.shorten(firstBlockedId(buffer)));
        BlocklistLog.hidden("channel_page", "page_header", firstBlockedId(buffer));
        Utils.runOnMainThread(() -> {
            Activity activity = Utils.getActivity();
            if (activity == null) return;

            Utils.showToastShort(str("morphe_blocklist_channel_blocked_toast"));
            activity.onBackPressed();
        });
    }

    /** The header of a page is built from many components at once, so leaving is rate limited. */
    private static boolean canLeavePage() {
        final long now = System.currentTimeMillis();
        synchronized (BlocklistFilter.class) {
            if (now - lastPageClosed < CLOSE_PAGE_MINIMUM_INTERVAL_MILLISECONDS) return false;
            lastPageClosed = now;
            return true;
        }
    }

    private static void closeMiniplayer() {
        try {
            Activity activity = Utils.getActivity();
            if (activity == null) return;

            View close = activity.findViewById(
                    ResourceUtils.getIdentifierOrThrow(ResourceType.ID, "modern_miniplayer_close"));
            if (close != null && close.isShown()) {
                Logger.printDebug(() -> "Closing the miniplayer of a blocked channel");
                close.performClick();
            }
        } catch (Exception ex) {
            Logger.printDebug(() -> "Could not close the miniplayer", ex);
        }
    }

    // endregion
}
