package app.morphe.extension.youtube.blocklist;

import androidx.annotation.NonNull;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.youtube.settings.Settings;

/**
 * How many videos each blocked channel has published, for the card of the Blocked tab: the total
 * grows with every channel blocked. Counts are read once per channel in the background, kept on the
 * device, and refreshed after a week.
 */
public final class BlocklistVideoCounts {

    /** Pause between two requests, to stay gentle with YouTube when many channels are missing. */
    private static final long PAUSE_MILLISECONDS = 400;

    private static volatile boolean running;
    /** Length used for a channel whose videos show no duration. */
    private static final long TYPICAL_SECONDS = 12 * 60;
    /** The card currently on screen, told after each new count. Only the card is redrawn, never the list. */
    private static volatile Runnable listener;

    public static void setListener(Runnable onChange) {
        listener = onChange;
    }

    public static boolean isRunning() {
        return running;
    }

    private static void notifyListener() {
        Runnable current = listener;
        if (current != null) Utils.runOnMainThread(current);
    }

    private BlocklistVideoCounts() {
    }

    /** Counts read but not saved yet, so the card can show them as they arrive. */
    private static volatile JSONObject pending;

    private static JSONObject load() {
        JSONObject current = pending;
        if (current != null) return current;
        try {
            return new JSONObject(Settings.BLOCKLIST_VIDEO_COUNTS.get());
        } catch (Exception ex) {
            return new JSONObject();
        }
    }

    /**
     * @return {total videos of the enabled blocked channels, channels counted, channels enabled,
     *         total length of those videos in seconds}.
     */
    @NonNull
    public static long[] total() {
        JSONObject counts = load();
        long videos = 0, counted = 0, enabled = 0, seconds = 0;
        for (BlocklistStore.Channel channel : BlocklistStore.getChannels()) {
            if (!channel.enabled) continue;
            enabled++;
            JSONObject entry = counts.optJSONObject(channel.id);
            if (entry == null) continue;
            long channelVideos = Math.max(0, entry.optLong("videos"));
            videos += channelVideos;
            // Average length of the latest videos of the channel, or a typical length when unknown.
            long average = entry.optLong("seconds", 0);
            seconds += channelVideos * (average > 0 ? average : TYPICAL_SECONDS);
            if (entry.has("seconds")) counted++; // fully read, length included
        }
        return new long[]{videos, counted, enabled, seconds};
    }

    /**
     * Counts the channels not counted yet, in the background. Safe to call often: only one runs.
     */
    public static void refresh() {
        if (running) return;
        running = true;
        Utils.runOnBackgroundThread(() -> {
            // Low priority, one request at a time with a pause: videos and scrolling stay smooth.
            int priority = android.os.Process.getThreadPriority(android.os.Process.myTid());
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            JSONObject counts = load();
            int done = 0;
            try {
                long now = System.currentTimeMillis();
                List<String> todo = new ArrayList<>();
                for (BlocklistStore.Channel channel : BlocklistStore.getChannels()) {
                    JSONObject entry = counts.optJSONObject(channel.id);
                    // A channel is counted once: each new block only adds its own count. Counts saved
                    // before lengths were read are completed once.
                    if (entry == null || !entry.has("seconds")) {
                        todo.add(channel.id);
                    }
                }
                for (String id : todo) {
                    long[] stats = ChannelSearchClient.uploadsStats(id);
                    if (stats != null) {
                        counts.put(id, new JSONObject().put("videos", stats[0]).put("seconds", stats[1]).put("at", now));
                        done++;
                        // Saved as it goes: an interrupted count resumes where it stopped.
                        if (done % 10 == 0) Settings.BLOCKLIST_VIDEO_COUNTS.save(counts.toString());
                        pending = new JSONObject(counts.toString()); // a copy: the screen reads it from another thread
                        notifyListener();
                    }
                    Thread.sleep(PAUSE_MILLISECONDS);
                }
                if (done > 0) BlocklistLog.event("video_counts", "read=" + done + " of " + todo.size());
            } catch (Exception ex) {
                Logger.printDebug(() -> "Could not read the video counts", ex);
            } finally {
                if (done > 0) Settings.BLOCKLIST_VIDEO_COUNTS.save(counts.toString());
                pending = null;
                android.os.Process.setThreadPriority(priority);
                running = false;
                notifyListener();
            }
        });
    }
}
