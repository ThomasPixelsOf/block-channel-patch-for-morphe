package app.morphe.extension.youtube.blocklist;

import android.content.Context;
import android.content.pm.PackageInfo;

import androidx.annotation.NonNull;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;
import java.util.Map;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.youtube.settings.Settings;

/**
 * Keeps a small log of what the blocklist did, to find out later why something was missed
 * or stopped working after a YouTube update. Everything stays on the device: nothing is sent,
 * and the user exports the file by hand if it is needed.
 *
 * <p>Privacy: the log holds no video titles and no channel names. Channel ids are shortened,
 * and components are named by their type only.
 *
 * <p>Two things are kept: counters per place (feed, search, comments...) that survive restarts,
 * and a rotating text file of events that is cut in half when it gets too big.
 */
public final class BlocklistLog {

    private static final String FILE_NAME = "blocklist-log.txt";
    private static final long MAX_FILE_BYTES = 200 * 1024;
    private static final int EVENTS_SHOWN_IN_SUMMARY = 12;

    /** Flush the counters after this many changes, or at the next event. */
    private static final int COUNTERS_FLUSH_EVERY = 25;

    /** A warning if a blocklist with channels hid nothing among this many examined components. */
    private static final int WATCHDOG_EXAMINED = 3000;

    private static final Object LOCK = new Object();
    private static final Map<String, Long> counters = new TreeMap<>();
    private static int unsavedChanges;
    private static boolean countersLoaded;

    private static long examinedThisSession;
    private static long hiddenThisSession;
    private static boolean watchdogReported;
    private static boolean startupLogged;

    private BlocklistLog() {
    }

    // region Recording

    /**
     * Writes the versions once per session. Called when the filter is created.
     */
    public static void logStartup() {
        synchronized (LOCK) {
            if (startupLogged) return;
            startupLogged = true;
        }
        String version = "unknown";
        try {
            Context context = Utils.getContext();
            PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            version = info.versionName;
        } catch (Exception ignored) {
        }
        event("start", "app=" + version + " channels=" + BlocklistStore.getChannels().size()
                + " words=" + BlocklistStore.getWords().size());
        BlocklistStore.writeSharedCopy();
    }

    /**
     * Counts a component that was examined by the filter, for the watchdog.
     */
    public static void examined() {
        boolean report = false;
        synchronized (LOCK) {
            examinedThisSession++;
            if (!watchdogReported && examinedThisSession >= WATCHDOG_EXAMINED && hiddenThisSession == 0) {
                watchdogReported = true;
                report = true;
            }
        }
        if (report && !BlocklistStore.getChannels().isEmpty()) {
            event("watchdog", "no component hidden among " + WATCHDOG_EXAMINED
                    + " examined; normal if none came from a blocked channel, "
                    + "but check after a YouTube update");
            showAlert("nothing hidden among " + WATCHDOG_EXAMINED + " examined");
        }
    }

    private static long perfCalls;
    private static long perfTotalNanos;
    private static long perfMaxNanos;

    /**
     * Records how long the filter took for one component, and writes a summary line every
     * 1500 components, to see whether the filter itself makes the app slow.
     */
    public static void perf(long nanos) {
        String report = null;
        synchronized (LOCK) {
            perfCalls++;
            perfTotalNanos += nanos;
            if (nanos > perfMaxNanos) perfMaxNanos = nanos;
            if (perfCalls >= 1500) {
                report = String.format(Locale.ROOT, "calls=%d avgUs=%d maxMs=%d totalMs=%d",
                        perfCalls, perfTotalNanos / perfCalls / 1000, perfMaxNanos / 1_000_000,
                        perfTotalNanos / 1_000_000);
                perfCalls = 0;
                perfTotalNanos = 0;
                perfMaxNanos = 0;
            }
        }
        if (report != null) event("perf", report);
    }

    /**
     * Counts a component that was hidden, by place.
     */
    public static void hidden(@NonNull String place, @NonNull String componentType, String channelId) {
        boolean firstOfPlace;
        synchronized (LOCK) {
            loadCounters();
            hiddenThisSession++;
            long total = counters.getOrDefault(place, 0L) + 1;
            counters.put(place, total);
            firstOfPlace = total == 1;
            unsavedChanges++;
            if (unsavedChanges >= COUNTERS_FLUSH_EVERY) saveCounters();
        }
        // The very first time a place hides something is worth a line.
        if (firstOfPlace) {
            event("first_hide", place + " component=" + componentType + " channel=" + shorten(channelId));
        }
    }

    // region Unique videos, for the "time saved" card

    private static final String SEEN_FILE_NAME = "blocklist-seen-v3.txt";
    private static final int SEEN_MAX = 20000;
    private static final java.util.LinkedHashSet<Integer> seen = new java.util.LinkedHashSet<>();
    private static boolean seenLoaded;
    private static final java.util.regex.Pattern HOURS =
            java.util.regex.Pattern.compile("(\\d+) (?:heures?|hours?)");
    private static final java.util.regex.Pattern MINUTES =
            java.util.regex.Pattern.compile("(\\d+) minutes?");

    /**
     * Counts a hidden video once, however many times YouTube draws it again. The video is known by
     * its accessibility text (title, author, length), kept only as a number (a hash). Its length is
     * read from that text when it is there, otherwise a typical length is used.
     *
     * @param isShort true for a Short, which counts for half a minute.
     */
    public static void uniqueVideo(@androidx.annotation.Nullable CharSequence description,
                                   @androidx.annotation.Nullable byte[] buffer, boolean isShort) {
        // The video id, read from the address of its thumbnail, tells two showings of the same video
        // apart; the description is the fallback. The raw data of a card changes every time.
        if (BlocklistSearchBlock.onSearchPage) return; // Search results: see BlocklistSearchBlock.
        String videoId = buffer == null ? null : videoIdOf(buffer);
        final int key;
        if (videoId != null) key = videoId.hashCode();
        else if (description != null && description.length() >= 10) key = description.toString().hashCode();
        else return;

        double minutes = isShort ? 0.5 : 12.0;
        if (!isShort && description != null) {
            String text = description.toString();
            java.util.regex.Matcher h = HOURS.matcher(text);
            java.util.regex.Matcher m = MINUTES.matcher(text);
            double read = 0;
            if (h.find()) read += Integer.parseInt(h.group(1)) * 60;
            if (m.find()) read += Integer.parseInt(m.group(1));
            if (read > 0) minutes = read;
        }
        synchronized (LOCK) {
            loadSeen();
            if (!seen.add(key)) return;
            if (seen.size() > SEEN_MAX) {
                Iterator<Integer> oldest = seen.iterator();
                oldest.next();
                oldest.remove();
            }
            loadCounters();
            counters.put("feed_videos", counters.getOrDefault("feed_videos", 0L) + 1);
            counters.put("feed_minutes", counters.getOrDefault("feed_minutes", 0L) + Math.round(minutes));
            unsavedChanges++;
            if (unsavedChanges >= COUNTERS_FLUSH_EVERY) saveCounters();
        }
        final String keyLine = key + "\n";
        Utils.runOnBackgroundThread(() -> {
            synchronized (LOCK) {
                File file = seenFile();
                if (file == null) return;
                try (FileOutputStream stream = new FileOutputStream(file, true)) {
                    stream.write(keyLine.getBytes(StandardCharsets.UTF_8));
                } catch (IOException ignored) {
                }
            }
        });
    }

    private static final byte[] THUMBNAIL_MARKER = "/vi/".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] THUMBNAIL_MARKER_WEBP = "/vi_webp/".getBytes(StandardCharsets.US_ASCII);

    /** @return the 11 characters id of the video, from a thumbnail address such as i.ytimg.com/vi/ID/. */
    @androidx.annotation.Nullable
    static String videoIdOf(byte[] buffer) {
        String id = idAfter(buffer, THUMBNAIL_MARKER);
        return id != null ? id : idAfter(buffer, THUMBNAIL_MARKER_WEBP);
    }

    private static String idAfter(byte[] buffer, byte[] marker) {
        outer:
        for (int i = 0; i + marker.length + 12 <= buffer.length; i++) {
            for (int j = 0; j < marker.length; j++) {
                if (buffer[i + j] != marker[j]) continue outer;
            }
            int start = i + marker.length;
            for (int k = 0; k < 11; k++) {
                byte c = buffer[start + k];
                boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                        || c == '-' || c == '_';
                if (!ok) continue outer;
            }
            if (buffer[start + 11] != '/') continue;
            return new String(buffer, start, 11, StandardCharsets.US_ASCII);
        }
        return null;
    }

    private static File seenFile() {
        try {
            return new File(Utils.getContext().getFilesDir(), SEEN_FILE_NAME);
        } catch (Exception ex) {
            return null;
        }
    }

    private static void loadSeen() {
        if (seenLoaded) return;
        seenLoaded = true;
        File file = seenFile();
        if (file == null || !file.exists()) return;
        try {
            List<String> lines = Files.readAllLines(file.toPath(), StandardCharsets.UTF_8);
            int from = Math.max(0, lines.size() - SEEN_MAX);
            for (int i = from; i < lines.size(); i++) {
                try {
                    seen.add(Integer.parseInt(lines.get(i).trim()));
                } catch (NumberFormatException ignored) {
                }
            }
            if (lines.size() > SEEN_MAX * 2) {
                StringBuilder kept = new StringBuilder();
                for (Integer value : seen) kept.append(value).append('\n');
                Files.write(file.toPath(), kept.toString().getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException ignored) {
        }
    }

    // endregion

    // region Detailed log and alerts

    /** Every hidden card gets a line (place and component type only, no title, no name). */
    public static void detail(@NonNull String place, @NonNull String componentType) {
        if (!Settings.BLOCKLIST_LOG_DETAILED.get()) return;
        event("hide", place + " component=" + componentType);
    }

    private static boolean alertShown;

    /**
     * Warns the user once per session, on screen, when the filter looks broken: it examined
     * many cards and hid none of them although the list is not empty, as after the YouTube
     * change of December 2026.
     */
    private static void showAlert(String reason) {
        synchronized (LOCK) {
            if (alertShown) return;
            alertShown = true;
        }
        event("alert", reason);
        try {
            Utils.runOnMainThread(() -> Utils.showToastLong(
                    app.morphe.extension.shared.StringRef.str("morphe_blocklist_alert_toast")));
        } catch (Exception ignored) {
        }
    }

    // endregion

    /**
     * Appends one line to the log. Runs on a background thread.
     */
    public static void event(@NonNull String type, @NonNull String details) {
        final String line = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date())
                + " " + type + " " + details + "\n";
        try {
            Utils.runOnBackgroundThread(() -> appendLine(line));
        } catch (Exception ex) {
            appendLine(line);
        }
    }

    public static void error(@NonNull String where, @NonNull Throwable throwable) {
        event("error", where + " " + throwable.getClass().getSimpleName() + ": " + throwable.getMessage());
    }

    @NonNull
    public static String shorten(String channelId) {
        if (channelId == null || channelId.length() < 8) return "?";
        return channelId.substring(0, 6) + "…";
    }

    // endregion

    // region Reading

    /**
     * Rough length of the hidden videos, in minutes per place: a Short is short, everything else
     * is counted as a typical video. Places that are not videos (comments, posts, channel cards) count nothing.
     */
    private static final Map<String, Double> MINUTES_PER_PLACE = Map.of(
            "video", 12.0, "shelf_video", 12.0, "channel_page_video", 12.0, "word", 12.0,
            "sweep", 12.0, "flyout_instant", 12.0, "short", 0.5
    );

    /**
     * @return {number of videos hidden, estimated minutes they would have taken}, since the counters began.
     */
    public static long[] savedTime() {
        long videos = 0;
        double minutes = 0;
        synchronized (LOCK) {
            loadCounters();
            // Videos counted once each, since the unique count began.
            Long unique = counters.get("feed_videos");
            if (unique != null) {
                return new long[]{unique, counters.getOrDefault("feed_minutes", 0L)};
            }
            //noinspection ConstantValue
            if (unique == null) return new long[]{0, 0};
            for (Map.Entry<String, Long> entry : counters.entrySet()) {
                Double perVideo = MINUTES_PER_PLACE.get(entry.getKey());
                if (perVideo == null) continue;
                videos += entry.getValue();
                minutes += entry.getValue() * perVideo;
            }
        }
        return new long[]{videos, Math.round(minutes)};
    }

    /**
     * @return A short summary, for the screen.
     */
    @NonNull
    public static String summary() {
        StringBuilder text = new StringBuilder();
        synchronized (LOCK) {
            loadCounters();
            saveCounters();
            if (counters.isEmpty()) {
                text.append("—\n");
            } else {
                for (Map.Entry<String, Long> entry : counters.entrySet()) {
                    text.append(entry.getKey()).append(": ").append(entry.getValue()).append('\n');
                }
            }
        }

        text.append('\n');
        List<String> lines = readLines();
        int from = Math.max(0, lines.size() - EVENTS_SHOWN_IN_SUMMARY);
        for (int i = from; i < lines.size(); i++) text.append(lines.get(i)).append('\n');
        return text.toString().strip();
    }

    /**
     * @return The whole log as text, with the counters on top, to save as a file.
     */
    @NonNull
    public static String exportText() {
        StringBuilder text = new StringBuilder("# Blocklist log\n# counters\n");
        synchronized (LOCK) {
            loadCounters();
            saveCounters();
            for (Map.Entry<String, Long> entry : counters.entrySet()) {
                text.append("# ").append(entry.getKey()).append(' ').append(entry.getValue()).append('\n');
            }
        }
        text.append("# events\n");
        for (String line : readLines()) text.append(line).append('\n');
        return text.toString();
    }

    public static void clear() {
        synchronized (LOCK) {
            counters.clear();
            unsavedChanges = 0;
            Settings.BLOCKLIST_STATS.save("{}");
            File file = logFile();
            if (file != null) //noinspection ResultOfMethodCallIgnored
                file.delete();
        }
    }

    // endregion

    // region Storage

    private static File cachedLogFile;

    /**
     * The log lives in the app's folder of the shared storage
     * (Android/data/&lt;package&gt;/files), so a computer can read it with
     * {@code adb pull}, without going through the app. A log kept in the old private place is moved there.
     */
    private static File logFile() {
        if (cachedLogFile != null) return cachedLogFile;
        try {
            Context context = Utils.getContext();
            File privateFile = new File(context.getFilesDir(), FILE_NAME);
            File dir = context.getExternalFilesDir(null);
            if (dir == null) return privateFile;
            File shared = new File(dir, FILE_NAME);
            if (privateFile.exists() && !shared.exists()) {
                try {
                    Files.copy(privateFile.toPath(), shared.toPath());
                    //noinspection ResultOfMethodCallIgnored
                    privateFile.delete();
                } catch (IOException ex) {
                    return privateFile;
                }
            }
            cachedLogFile = shared;
            return shared;
        } catch (Exception ex) {
            return null;
        }
    }

    private static void appendLine(String line) {
        synchronized (LOCK) {
            File file = logFile();
            if (file == null) return;
            try {
                if (file.length() > MAX_FILE_BYTES) trimFile(file);
                try (FileOutputStream stream = new FileOutputStream(file, true)) {
                    stream.write(line.getBytes(StandardCharsets.UTF_8));
                }
                // Readable by adb (the shell user), not only by the app.
                //noinspection ResultOfMethodCallIgnored
                file.setReadable(true, false);
                if (unsavedChanges > 0) saveCounters();
            } catch (IOException ex) {
                Logger.printDebug(() -> "Could not write the blocklist log", ex);
            }
        }
    }

    /** Keeps the newest half of the file. */
    private static void trimFile(File file) throws IOException {
        List<String> lines = Files.readAllLines(file.toPath(), StandardCharsets.UTF_8);
        List<String> kept = lines.subList(lines.size() / 2, lines.size());
        Files.write(file.toPath(), (String.join("\n", kept) + "\n").getBytes(StandardCharsets.UTF_8));
    }

    @NonNull
    private static List<String> readLines() {
        synchronized (LOCK) {
            File file = logFile();
            if (file == null || !file.exists()) return new ArrayList<>();
            try {
                return new ArrayList<>(Files.readAllLines(file.toPath(), StandardCharsets.UTF_8));
            } catch (IOException ex) {
                return new ArrayList<>();
            }
        }
    }

    private static void loadCounters() {
        if (countersLoaded) return;
        countersLoaded = true;
        try {
            JSONObject json = new JSONObject(Settings.BLOCKLIST_STATS.get());
            for (Iterator<String> keys = json.keys(); keys.hasNext(); ) {
                String key = keys.next();
                counters.put(key, json.optLong(key));
            }
            // Wrong counts of a first try (every showing of a video was counted).
            counters.remove("unique_videos");
            counters.remove("unique_minutes");
            counters.remove("saved_videos");
            counters.remove("saved_minutes");
        } catch (JSONException ex) {
            Logger.printDebug(() -> "Could not read the blocklist counters", ex);
        }
    }

    private static void saveCounters() {
        try {
            JSONObject json = new JSONObject();
            for (Map.Entry<String, Long> entry : counters.entrySet()) json.put(entry.getKey(), entry.getValue());
            Settings.BLOCKLIST_STATS.save(json.toString());
            unsavedChanges = 0;
        } catch (JSONException ex) {
            Logger.printDebug(() -> "Could not save the blocklist counters", ex);
        }
    }

    // endregion
}
