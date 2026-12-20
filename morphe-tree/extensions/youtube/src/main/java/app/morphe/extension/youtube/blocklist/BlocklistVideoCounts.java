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

    private static final long REFRESH_AFTER_MILLISECONDS = 7L * 24 * 60 * 60 * 1000;
    /** Pause between two requests, to stay gentle with YouTube when many channels are missing. */
    private static final long PAUSE_MILLISECONDS = 400;

    private static volatile boolean running;

    private BlocklistVideoCounts() {
    }

    private static JSONObject load() {
        try {
            return new JSONObject(Settings.BLOCKLIST_VIDEO_COUNTS.get());
        } catch (Exception ex) {
            return new JSONObject();
        }
    }

    /**
     * @return {total videos of the enabled blocked channels, channels counted, channels enabled}.
     */
    @NonNull
    public static long[] total() {
        JSONObject counts = load();
        long videos = 0, counted = 0, enabled = 0;
        for (BlocklistStore.Channel channel : BlocklistStore.getChannels()) {
            if (!channel.enabled) continue;
            enabled++;
            JSONObject entry = counts.optJSONObject(channel.id);
            if (entry == null) continue;
            videos += Math.max(0, entry.optLong("videos"));
            counted++;
        }
        return new long[]{videos, counted, enabled};
    }

    /**
     * Reads the missing or old counts in the background. Safe to call often.
     *
     * @param onProgress Runs on the main thread each time a few counts were added, or null.
     */
    public static void refresh(Runnable onProgress) {
        if (running) return;
        running = true;
        Utils.runOnBackgroundThread(() -> {
            try {
                JSONObject counts = load();
                long now = System.currentTimeMillis();
                List<String> todo = new ArrayList<>();
                for (BlocklistStore.Channel channel : BlocklistStore.getChannels()) {
                    JSONObject entry = counts.optJSONObject(channel.id);
                    if (entry == null || now - entry.optLong("at") > REFRESH_AFTER_MILLISECONDS) {
                        todo.add(channel.id);
                    }
                }
                int done = 0;
                for (String id : todo) {
                    long videos = ChannelSearchClient.uploadsCount(id);
                    if (videos >= 0) {
                        counts.put(id, new JSONObject().put("videos", videos).put("at", now));
                        done++;
                        if (done % 10 == 0) {
                            Settings.BLOCKLIST_VIDEO_COUNTS.save(counts.toString());
                            if (onProgress != null) Utils.runOnMainThread(onProgress);
                        }
                    }
                    Thread.sleep(PAUSE_MILLISECONDS);
                }
                Settings.BLOCKLIST_VIDEO_COUNTS.save(counts.toString());
                if (done > 0) BlocklistLog.event("video_counts", "read=" + done + " of " + todo.size());
                if (onProgress != null) Utils.runOnMainThread(onProgress);
            } catch (Exception ex) {
                Logger.printDebug(() -> "Could not read the video counts", ex);
            } finally {
                running = false;
            }
        });
    }
}
