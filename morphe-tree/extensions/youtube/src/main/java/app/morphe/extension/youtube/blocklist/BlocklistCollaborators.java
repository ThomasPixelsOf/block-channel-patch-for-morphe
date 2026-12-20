package app.morphe.extension.youtube.blocklist;

import static app.morphe.extension.shared.StringRef.str;

import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.ResourceUtils;
import app.morphe.extension.shared.ResourceType;
import app.morphe.extension.shared.Utils;

/**
 * Adds a "⋮" button to each channel of the "Collaborators" sheet of a video made by several channels,
 * to block that channel or all of them at once.
 *
 * <p>The rows of that sheet do not give their channel id, only the name and the @handle in their
 * description, so the id is looked up with the same search as the "Search" tab. The buttons are
 * put on top of the sheet's window instead of inside the rows, which are drawn by Litho and
 * would remove views they did not create.
 */
public final class BlocklistCollaborators {

    private static final Pattern HANDLE = Pattern.compile("@[\\p{L}\\p{N}._\\-·]+");
    private static final String OVERLAY_TAG = "blocklist_collab_overlay";
    private static final long DELAY_MILLISECONDS = 120;

    private record Row(String name, String handle, View view) {
    }

    private BlocklistCollaborators() {
    }

    /**
     * Called when a bottom sheet is shown. Does nothing unless it is a list of collaborators.
     */
    public static void onSheetShown(@Nullable Dialog dialog) {
        try {
            if (dialog == null || dialog.getWindow() == null || !BlocklistFlyout.isPatchIncluded()) return;

            final View decor = dialog.getWindow().getDecorView();
            final boolean[] pending = {false};
            decor.getViewTreeObserver().addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener() {
                @Override
                public void onGlobalLayout() {
                    if (pending[0]) return;
                    pending[0] = true;
                    decor.postDelayed(() -> {
                        pending[0] = false;
                        refresh(dialog, decor);
                    }, DELAY_MILLISECONDS);
                }
            });
            decor.postDelayed(() -> refresh(dialog, decor), 300);
        } catch (Exception ex) {
            Logger.printDebug(() -> "Collaborators: could not watch the sheet", ex);
        }
    }

    // region Finding the rows

    private static void refresh(Dialog dialog, View decor) {
        try {
            if (!(decor instanceof ViewGroup root)) return;

            List<Row> rows = findRows(root);
            FrameLayout overlay = findOverlay(root);
            if (rows.size() < 2) { // A single channel has no group to block.
                if (overlay != null) root.removeView(overlay);
                return;
            }
            if (overlay == null) {
                overlay = new FrameLayout(root.getContext());
                overlay.setTag(OVERLAY_TAG);
                // Never takes touches itself, only its buttons do.
                overlay.setClickable(false);
                root.addView(overlay, new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }
            layoutButtons(dialog, root, overlay, rows);
        } catch (Exception ex) {
            BlocklistLog.error("collaborators", ex);
        }
    }

    @Nullable
    private static FrameLayout findOverlay(ViewGroup root) {
        for (int i = 0; i < root.getChildCount(); i++) {
            View child = root.getChildAt(i);
            if (OVERLAY_TAG.equals(child.getTag()) && child instanceof FrameLayout frame) return frame;
        }
        return null;
    }

    private static List<Row> findRows(ViewGroup root) {
        List<Row> rows = new ArrayList<>();
        int listId = ResourceUtils.getIdentifier(ResourceType.ID, "bottom_sheet_list");
        View list = listId == 0 ? null : root.findViewById(listId);
        if (!(list instanceof ViewGroup group)) return rows;

        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            CharSequence description = child.getContentDescription();
            if (description == null || child.getVisibility() != View.VISIBLE) continue;

            Matcher matcher = HANDLE.matcher(description);
            if (!matcher.find()) continue;

            String name = description.subSequence(0, matcher.start()).toString().strip();
            // A verified channel reads "Name, verified": drop the single word after the comma.
            int comma = name.lastIndexOf(',');
            if (comma > 0 && name.indexOf(' ', comma + 2) < 0) name = name.substring(0, comma).strip();
            if (!name.isEmpty()) rows.add(new Row(name, matcher.group(), child));
        }
        return rows;
    }

    // endregion

    // region Buttons

    private static void layoutButtons(Dialog dialog, ViewGroup root, FrameLayout overlay, List<Row> rows) {
        int[] rootLocation = new int[2];
        root.getLocationOnScreen(rootLocation);
        final int size = dp(root, 48);

        // One button per row, reused between passes.
        while (overlay.getChildCount() < rows.size()) overlay.addView(newButton(root, size));
        for (int i = 0; i < overlay.getChildCount(); i++) {
            overlay.getChildAt(i).setVisibility(i < rows.size() ? View.VISIBLE : View.GONE);
        }

        for (int i = 0; i < rows.size(); i++) {
            Row row = rows.get(i);
            int[] rowLocation = new int[2];
            row.view().getLocationOnScreen(rowLocation);

            // The arrow is at the right end of the row: the button goes just before it.
            int arrowSpace = dp(root, 72);
            int left = rowLocation[0] - rootLocation[0] + row.view().getWidth() - arrowSpace - size;
            int top = rowLocation[1] - rootLocation[1] + (row.view().getHeight() - size) / 2;

            View button = overlay.getChildAt(i);
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(size, size, Gravity.TOP | Gravity.START);
            params.leftMargin = left;
            params.topMargin = top;
            button.setLayoutParams(params);
            button.setOnClickListener(v -> showMenu(dialog, v, row, rows));
        }
    }

    private static View newButton(ViewGroup root, int size) {
        TextView button = new TextView(root.getContext());
        button.setText("⋮");
        button.setTextSize(24);
        button.setGravity(Gravity.CENTER);
        button.setTextColor(Color.WHITE);
        GradientDrawable ring = new GradientDrawable();
        ring.setShape(GradientDrawable.OVAL);
        ring.setColor(0x22FFFFFF);
        button.setBackground(ring);
        button.setContentDescription(str("morphe_blocklist_collab_block_one"));
        button.setMinimumWidth(size);
        button.setMinimumHeight(size);
        return button;
    }

    private static void showMenu(Dialog dialog, View anchor, Row row, List<Row> rows) {
        // Drawn here instead of a PopupMenu, whose default colors are white on white in the dark theme.
        LinearLayout card = new LinearLayout(anchor.getContext());
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable background = new GradientDrawable();
        background.setColor(0xFF2A2A2A);
        background.setCornerRadius(dp(anchor, 12));
        card.setBackground(background);
        card.setElevation(dp(anchor, 8));

        PopupWindow popup = new PopupWindow(card, ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, true);
        popup.setElevation(dp(anchor, 8));

        card.addView(menuItem(anchor, str("morphe_blocklist_collab_block_one"), () -> {
            popup.dismiss();
            block(dialog, List.of(row));
        }));
        card.addView(menuItem(anchor, str("morphe_blocklist_collab_block_all", rows.size()), () -> {
            popup.dismiss();
            block(dialog, new ArrayList<>(rows));
        }));

        // Opens upward from the button, as the sheet is at the bottom of the screen.
        card.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        popup.showAsDropDown(anchor, -(card.getMeasuredWidth() - anchor.getWidth()),
                -(card.getMeasuredHeight() + anchor.getHeight()));
    }

    private static TextView menuItem(View anchor, String text, Runnable action) {
        TextView item = new TextView(anchor.getContext());
        item.setText(text);
        item.setTextSize(16);
        item.setTextColor(Color.WHITE);
        item.setPadding(dp(anchor, 20), dp(anchor, 14), dp(anchor, 20), dp(anchor, 14));
        item.setOnClickListener(v -> action.run());
        return item;
    }

    // endregion

    // region Blocking

    /**
     * Looks the channels up by their @handle, blocks them, and closes the sheet.
     */
    private static void block(Dialog dialog, List<Row> toBlock) {
        Utils.runOnBackgroundThread(() -> {
            List<BlocklistStore.Channel> found = new ArrayList<>();
            for (Row row : toBlock) {
                BlocklistStore.Channel channel = lookUp(row);
                if (channel != null) found.add(channel);
            }
            Utils.runOnMainThread(() -> {
                if (found.isEmpty()) {
                    Utils.showToastShort(str("morphe_blocklist_collab_failed"));
                    return;
                }
                for (BlocklistStore.Channel channel : found) BlocklistStore.blockChannel(channel);
                // One toast with a line per channel: separate toasts replace each other or queue up
                // for several seconds each.
                StringBuilder message = new StringBuilder();
                for (BlocklistStore.Channel channel : found) {
                    if (message.length() > 0) message.append('\n');
                    message.append(str("morphe_blocklist_flyout_blocked_toast", channel.name));
                }
                Utils.showToastLong(message.toString());
                dialog.dismiss();
                // Blocking one channel of the sheet: its other channels may be listed on its page.
                if (found.size() == 1) RelatedChannels.suggestAfterBlock(found.get(0).id, found.get(0).name);
                // The cards on screen are hidden now, the filter only acts on new ones.
                Utils.runOnMainThreadDelayed(() -> {
                    for (BlocklistStore.Channel channel : found) BlocklistFlyout.hideShownCardsOf(channel.name);
                }, 300);
            });
        });
    }

    @Nullable
    private static BlocklistStore.Channel lookUp(@NonNull Row row) {
        try {
            for (ChannelSearchClient.Result result : ChannelSearchClient.search(row.handle())) {
                if (result.handle.equalsIgnoreCase(row.handle())) return result.toChannel();
            }
            // The handle did not match: fall back to the exact name.
            for (ChannelSearchClient.Result result : ChannelSearchClient.search(row.name())) {
                if (result.name.equalsIgnoreCase(row.name())) return result.toChannel();
            }
        } catch (Exception ex) {
            BlocklistLog.error("collaborators_lookup", ex);
        }
        return null;
    }

    // endregion

    private static int dp(View view, int value) {
        return (int) (value * view.getResources().getDisplayMetrics().density + 0.5f);
    }
}
