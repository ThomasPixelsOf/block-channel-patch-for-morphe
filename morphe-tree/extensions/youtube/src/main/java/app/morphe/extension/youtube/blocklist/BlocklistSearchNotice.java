package app.morphe.extension.youtube.blocklist;

import static app.morphe.extension.shared.StringRef.str;

import app.morphe.extension.shared.Utils;
import app.morphe.extension.youtube.settings.Settings;

/**
 * When every result of a search is hidden, YouTube keeps loading more results and shows nothing,
 * which looks like an endless loading. This tells the user that the results exist but were all
 * hidden by the blocklist, and how many.
 *
 * <p>Video cards are counted over short windows of time: a window where many cards were hidden
 * and almost none was left visible is the sign of a page that stays empty.
 */
public final class BlocklistSearchNotice {

    private static final long WINDOW_MILLISECONDS = 10_000;
    private static final int MIN_HIDDEN = 100;
    /**
     * At most one card left for this many hidden ones. YouTube also builds cards it never shows
     * while it loads an empty page (about one for three hidden ones), so a few do not mean results.
     */
    private static final int HIDDEN_PER_VISIBLE = 2;
    private static final long MIN_INTERVAL_BETWEEN_NOTICES = 60_000;

    private static long windowStart;
    private static int hiddenInWindow;
    private static int visibleInWindow;
    private static long lastShown;

    private BlocklistSearchNotice() {
    }

    /**
     * Called for every video card (feeds and search results) the filter examined.
     *
     * @param hidden true if the card was hidden.
     */
    public static void onSearchResult(boolean hidden) {
        final int count;
        synchronized (BlocklistSearchNotice.class) {
            long now = System.currentTimeMillis();
            if (now - windowStart > WINDOW_MILLISECONDS) {
                if (hiddenInWindow + visibleInWindow > 0 && Settings.BLOCKLIST_LOG_DETAILED.get()) {
                    BlocklistLog.event("cards_window", "hidden=" + hiddenInWindow + " visible=" + visibleInWindow);
                }
                windowStart = now;
                hiddenInWindow = 0;
                visibleInWindow = 0;
            }
            if (hidden) hiddenInWindow++;
            else visibleInWindow++;

            if (hiddenInWindow < MIN_HIDDEN
                    || visibleInWindow * HIDDEN_PER_VISIBLE > hiddenInWindow
                    || now - lastShown < MIN_INTERVAL_BETWEEN_NOTICES) {
                return;
            }
            lastShown = now;
            count = hiddenInWindow;
        }
        BlocklistLog.event("search_all_hidden", "hidden=" + count);
        Utils.runOnMainThread(() -> {
            // The page of a blocked search already says it.
            if (BlocklistSearchBlock.isShowing()) return;
            Utils.showToastLong(str("morphe_blocklist_search_empty_toast", count + "+"));
        });
    }
}
