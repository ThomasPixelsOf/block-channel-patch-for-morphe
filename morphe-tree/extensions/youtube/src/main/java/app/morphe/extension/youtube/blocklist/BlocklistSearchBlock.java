package app.morphe.extension.youtube.blocklist;

import static app.morphe.extension.shared.StringRef.str;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;

import java.lang.ref.WeakReference;
import java.util.Locale;
import java.util.Random;

import app.morphe.extension.shared.ResourceType;
import app.morphe.extension.shared.ResourceUtils;

/**
 * A search for a blocked word or the name of a blocked channel can only give hidden results:
 * YouTube then shows an empty page that keeps loading. Instead, the results are covered right away
 * by a page that says why there is nothing, with the size of the blocklist, in a light tone.
 *
 * <p>Runs from the sweeper, before each frame: it reads the text of the search bar of the results page.
 */
public final class BlocklistSearchBlock {

    private static final String[] JOKES = {
            "morphe_blocklist_search_block_joke_1",
            "morphe_blocklist_search_block_joke_2",
            "morphe_blocklist_search_block_joke_3",
            "morphe_blocklist_search_block_joke_4",
    };

    private static int searchQueryId;
    private static WeakReference<View> overlayRef = new WeakReference<>(null);
    private static String overlayQuery;

    /**
     * True while the results of a search are on screen. Videos hidden there are not counted as
     * time saved: a search loads many results the user would never have watched.
     */
    public static volatile boolean onSearchPage;

    private static String checkedQuery;
    @Nullable
    private static String checkedReason;
    private static int checkedList;

    private BlocklistSearchBlock() {
    }

    /** Changes when the lists change: the settings return the same string until they are saved again. */
    private static int listVersion() {
        return System.identityHashCode(app.morphe.extension.youtube.settings.Settings.BLOCKLIST_WORDS.get())
                * 31 + System.identityHashCode(app.morphe.extension.youtube.settings.Settings.BLOCKLIST_CHANNEL_DATA.get());
    }

    static void check(Activity activity) {
        if (searchQueryId == 0) {
            searchQueryId = ResourceUtils.getIdentifier(ResourceType.ID, "search_query");
            if (searchQueryId == 0) searchQueryId = -1;
        }
        if (searchQueryId < 0) return;

        View found = activity.findViewById(searchQueryId);
        String query = null;
        if (found instanceof TextView text && found.isShown() && text.getText() != null) {
            query = text.getText().toString().trim();
        }
        onSearchPage = query != null;
        String reason;
        if (query == null || query.isEmpty()) {
            reason = null;
        } else if (query.equals(checkedQuery) && checkedList == listVersion()) {
            reason = checkedReason; // Checked already: this runs before every frame.
        } else {
            reason = blockedPart(query);
            checkedQuery = query;
            checkedReason = reason;
            checkedList = listVersion();
        }

        View overlay = overlayRef.get();
        if (reason == null) {
            if (overlay != null) removeOverlay(overlay);
            return;
        }
        if (overlay != null && overlay.getParent() != null && query.equals(overlayQuery)) return;
        if (overlay != null) removeOverlay(overlay);
        showOverlay(activity, found, query, reason);
    }

    /**
     * @return the blocked word or channel name found in the query, or null.
     */
    @Nullable
    private static String blockedPart(String query) {
        String lower = query.toLowerCase(Locale.getDefault());
        for (BlocklistStore.Word word : BlocklistStore.getWords()) {
            if (word.enabled && word.text.length() >= 3
                    && lower.contains(word.text.toLowerCase(Locale.getDefault()))) {
                return word.text;
            }
        }
        for (BlocklistStore.Channel channel : BlocklistStore.getChannels()) {
            if (channel.enabled && channel.name.length() >= 3 && !channel.name.equals(channel.id)
                    && lower.contains(channel.name.toLowerCase(Locale.getDefault()))) {
                return channel.name;
            }
        }
        return null;
    }

    /** @return true while the page of a blocked search is shown. */
    public static boolean isShowing() {
        View overlay = overlayRef.get();
        return overlay != null && overlay.getParent() != null;
    }

    private static void removeOverlay(View overlay) {
        if (overlay.getParent() instanceof ViewGroup parent) parent.removeView(overlay);
        overlayRef = new WeakReference<>(null);
        overlayQuery = null;
    }

    private static int dp(Activity activity, float value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                activity.getResources().getDisplayMetrics());
    }

    private static void showOverlay(Activity activity, View searchQuery, String query, String reason) {
        ViewGroup content = activity.findViewById(android.R.id.content);
        if (content == null) return;

        // Below the bar of the search, which stays usable to change the search.
        int[] contentPos = new int[2];
        int[] barPos = new int[2];
        content.getLocationOnScreen(contentPos);
        View bar = searchQuery.getParent() instanceof View parent ? parent : searchQuery;
        bar.getLocationOnScreen(barPos);
        int top = Math.max(0, barPos[1] - contentPos[1] + bar.getHeight() + dp(activity, 8));

        LinearLayout page = new LinearLayout(activity);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setGravity(Gravity.CENTER_HORIZONTAL);
        page.setPadding(dp(activity, 24), dp(activity, 48), dp(activity, 24), dp(activity, 24));
        page.setBackgroundColor(0xFF0F0F0F);
        page.setClickable(true); // The hidden results underneath cannot be touched.

        TextView emoji = new TextView(activity);
        emoji.setText("🙈");
        emoji.setTextSize(56);
        emoji.setGravity(Gravity.CENTER);
        page.addView(emoji);

        TextView title = new TextView(activity);
        title.setText(str("morphe_blocklist_search_block_title"));
        title.setTextSize(20);
        title.setTextColor(Color.WHITE);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, dp(activity, 16), 0, dp(activity, 8));
        page.addView(title);

        TextView why = new TextView(activity);
        why.setText(str("morphe_blocklist_search_block_reason", reason));
        why.setTextSize(15);
        why.setTextColor(0xFFAAAAAA);
        why.setGravity(Gravity.CENTER);
        page.addView(why);

        // Same total as the card of the Blocked tab: every video of the blocked channels, plus the
        // videos hidden by words.
        long spared = BlocklistVideoCounts.total()[0] + BlocklistLog.savedTime()[2];
        TextView card = new TextView(activity);
        card.setText(str("morphe_blocklist_search_block_stats",
                String.format(Locale.getDefault(), "%,d", spared),
                BlocklistStore.getChannels().size(),
                BlocklistStore.getWords().size())
                + "\n\n" + str(JOKES[new Random().nextInt(JOKES.length)]));
        card.setTextSize(15);
        card.setTextColor(Color.WHITE);
        card.setGravity(Gravity.CENTER);
        card.setLineSpacing(0, 1.15f);
        int pad = dp(activity, 16);
        card.setPadding(pad, pad, pad, pad);
        GradientDrawable background = new GradientDrawable();
        background.setColor(0x223EA6FF);
        background.setCornerRadius(dp(activity, 12));
        card.setBackground(background);
        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardParams.topMargin = dp(activity, 24);
        page.addView(card, cardParams);

        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        params.topMargin = top;
        content.addView(page, params);
        overlayRef = new WeakReference<>(page);
        overlayQuery = query;
        BlocklistLog.event("search_blocked", "reason_length=" + reason.length());
    }
}
