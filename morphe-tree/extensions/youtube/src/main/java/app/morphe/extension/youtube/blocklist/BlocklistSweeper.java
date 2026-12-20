package app.morphe.extension.youtube.blocklist;

import android.app.Activity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.youtube.settings.Settings;

/**
 * Second net, after the cards are shown. Some cards, such as the videos of the "more about this game"
 * shelves, carry no channel id when the filter sees them, but their description (the one read by
 * accessibility) lists the author between dashes: "title – length – Name - views". So the cards on
 * screen are checked now and then, and the ones of a blocked author are hidden, a little at a time
 * as the page loads and scrolls. A video that only mentions the name in its title is not touched,
 * because the author is taken from its own place in the description.
 */
public final class BlocklistSweeper {

    private static boolean started;
    private static boolean reportedDescriptions;
    private static boolean scanning;
    private static String markersFor;
    private static List<String> markers = new ArrayList<>();

    private BlocklistSweeper() {
    }

    /**
     * Starts watching the screen. Safe to call often, and from any thread.
     */
    public static void ensureStarted() {
        if (started) return;
        started = true;
        Utils.runOnMainThread(BlocklistSweeper::attach);
    }

    /** A description that was read, to find out whether the cards of the shelves expose theirs. */
    private static int descriptionsSeen;

    private static void attach() {
        try {
            Activity activity = Utils.getActivity();
            if (activity == null) {
                started = false; // Try again at the next call.
                return;
            }
            View decor = activity.getWindow().getDecorView();
            // Runs just before each frame is drawn, so a blocked card is made invisible before the
            // user can see it, not a moment after.
            decor.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
                @Override
                public boolean onPreDraw() {
                    if (!scanning && Settings.BLOCKLIST_ENABLED.get()) {
                        scanning = true;
                        try {
                            scan();
                        } finally {
                            scanning = false;
                        }
                    }
                    return true;
                }
            });
            BlocklistLog.event("sweeper_started", "ok");
        } catch (Exception ex) {
            started = false;
            Logger.printDebug(() -> "Could not start the blocklist sweeper", ex);
        }
    }

    private static void scan() {
        try {
            refreshMarkers();
            if (markers.isEmpty()) {
                // Nothing is blocked any more: give back what was hidden.
                for (View view : new ArrayList<>(hiddenViews.keySet())) restore(view);
                return;
            }

            Activity activity = Utils.getActivity();
            if (activity != null) {
                BlocklistSearchBlock.check(activity);
                descriptionsSeen = 0;
                sweep(activity.getWindow().getDecorView());
                // Once per session: how many views carried a description in the first pass.
                if (!reportedDescriptions && descriptionsSeen > 0) {
                    reportedDescriptions = true;
                    BlocklistLog.event("sweeper_descriptions", "views_with_description=" + descriptionsSeen);
                }
            }
        } catch (Exception ex) {
            BlocklistLog.error("sweeper", ex);
        }
    }

    private static void refreshMarkers() {
        // Reference comparison is intentional: the setting returns the same instance until it changes.
        String current = Settings.BLOCKLIST_CHANNEL_DATA.get();
        //noinspection StringEquality
        if (current == markersFor) return;

        markersFor = current;
        List<String> found = new ArrayList<>();
        for (BlocklistStore.Channel channel : BlocklistStore.getChannels()) {
            if (channel.enabled && channel.name.length() >= 3 && !channel.name.equals(channel.id)) {
                found.add("– " + channel.name + " - ");
            }
        }
        markers = found;
    }

    /**
     * Cards hidden by the sweeper. A card is made invisible where it is, not removed or resized: the
     * lists of the app compute the place of every item themselves, and a view that was given another
     * size overlapped its neighbours and came back when the list was scrolled.
     */
    private static final Map<View, Boolean> hiddenViews = new WeakHashMap<>();

    private static void hideInPlace(View view, CharSequence description) {
        if (hiddenViews.put(view, Boolean.TRUE) == null) {
            BlocklistLog.hidden("sweep", "card", "");
            BlocklistLog.detail("sweep", "card");
            BlocklistLog.uniqueVideo(description, null, false, false);
        }
        view.setAlpha(0f);
        view.setEnabled(false);
    }

    private static void restore(View view) {
        hiddenViews.remove(view);
        view.setAlpha(1f);
        view.setEnabled(true);
    }

    private static void sweep(View view) {
        CharSequence description = view.getContentDescription();
        if ((description == null || description.length() == 0) && view instanceof ViewGroup && view.isClickable()) {
            // Cards drawn by Litho give their text to accessibility, not always as a plain description.
            description = accessibilityText(view);
        }
        if (description != null && description.length() > 0) descriptionsSeen++;
        if (description != null && description.length() > 0 && isBlockedAuthor(description.toString())) {
            hideInPlace(view, description);
            return;
        }
        // The list may have put another card in a view that was hidden.
        if (hiddenViews.containsKey(view)) restore(view);

        if (view instanceof ViewGroup group) {
            for (int i = 0, count = group.getChildCount(); i < count; i++) {
                sweep(group.getChildAt(i));
            }
        }
    }

    @SuppressWarnings("deprecation")
    private static CharSequence accessibilityText(View view) {
        try {
            AccessibilityNodeInfo info = view.createAccessibilityNodeInfo();
            if (info == null) return null;
            CharSequence text = info.getContentDescription();
            info.recycle();
            return text;
        } catch (Exception ex) {
            return null;
        }
    }

    private static boolean isBlockedAuthor(String description) {
        for (String marker : markers) {
            if (description.contains(marker)) return true;
        }
        return false;
    }
}
