package app.morphe.extension.youtube.blocklist;

import static app.morphe.extension.shared.StringRef.str;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;

/**
 * After a channel is blocked, offers to block the other channels of the same person.
 *
 * <p>The clue is the "Channels" tab of the blocked channel, where its owner lists their other
 * channels (a main channel, a gaming one, a replay one...). A listed channel whose name contains the
 * name of the blocked one ("Name" and "Name Gaming") is almost surely the same person and is
 * ticked; the others are listed but left unticked, because a channel can also list friends.
 * Nothing is blocked without the user's confirmation.
 */
public final class RelatedChannels {

    private RelatedChannels() {
    }

    /**
     * Looks for the related channels of a channel that was just blocked, and asks about them.
     * Safe to call from any thread; does nothing if there are none.
     */
    public static void suggestAfterBlock(@NonNull String channelId, @NonNull String channelName) {
        Utils.runOnBackgroundThread(() -> {
            try {
                List<ChannelSearchClient.Result> featured = ChannelSearchClient.featuredChannels(channelId);
                if (featured == null) return;

                List<ChannelSearchClient.Result> candidates = new ArrayList<>();
                for (ChannelSearchClient.Result result : featured) {
                    if (!BlocklistStore.isBlocked(result.id)) candidates.add(result);
                }
                if (candidates.isEmpty()) return;

                BlocklistLog.event("related_found", "for=" + BlocklistLog.shorten(channelId)
                        + " count=" + candidates.size());
                Utils.runOnMainThread(() -> showDialog(channelName, candidates));
            } catch (Exception ex) {
                BlocklistLog.error("related_channels", ex);
            }
        });
    }

    private static boolean looksSamePerson(String blockedName, String otherName) {
        String blocked = normalize(blockedName);
        return blocked.length() >= 4 && normalize(otherName).contains(blocked);
    }

    private static String normalize(String text) {
        String plain = Normalizer.normalize(text, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        return plain.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
    }

    private static void showDialog(String blockedName, List<ChannelSearchClient.Result> candidates) {
        try {
            Activity activity = Utils.getActivity();
            if (activity == null || activity.isFinishing()) return;

            final int pad = dp(activity, 20);
            LinearLayout content = new LinearLayout(activity);
            content.setOrientation(LinearLayout.VERTICAL);
            content.setPadding(pad, pad, pad, dp(activity, 12));
            GradientDrawable background = new GradientDrawable();
            background.setColor(0xFF212121);
            background.setCornerRadius(dp(activity, 20));
            content.setBackground(background);

            content.addView(label(activity, str("morphe_blocklist_related_title", blockedName), 20, Color.WHITE));
            TextView hint = label(activity, str("morphe_blocklist_related_hint"), 14, 0xFFAAAAAA);
            hint.setPadding(0, dp(activity, 6), 0, dp(activity, 8));
            content.addView(hint);

            LinearLayout list = new LinearLayout(activity);
            list.setOrientation(LinearLayout.VERTICAL);
            List<CheckBox> boxes = new ArrayList<>();
            for (ChannelSearchClient.Result candidate : candidates) {
                CheckBox box = new CheckBox(activity);
                box.setText(candidate.name);
                box.setTextColor(Color.WHITE);
                box.setTextSize(16);
                box.setChecked(looksSamePerson(blockedName, candidate.name));
                box.setPadding(dp(activity, 8), dp(activity, 10), 0, dp(activity, 10));
                list.addView(box);
                boxes.add(box);
            }
            ScrollView scroll = new ScrollView(activity);
            scroll.addView(list);
            content.addView(scroll, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            Dialog dialog = new Dialog(activity);
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

            LinearLayout buttons = new LinearLayout(activity);
            buttons.setGravity(Gravity.END);
            buttons.setPadding(0, dp(activity, 8), 0, 0);
            TextView no = label(activity, str("morphe_blocklist_related_no"), 15, 0xFFAAAAAA);
            no.setPadding(dp(activity, 16), dp(activity, 12), dp(activity, 16), dp(activity, 12));
            no.setOnClickListener(v -> dialog.dismiss());
            TextView yes = label(activity, str("morphe_blocklist_related_block"), 15, 0xFF3EA6FF);
            yes.setPadding(dp(activity, 16), dp(activity, 12), dp(activity, 16), dp(activity, 12));
            yes.setOnClickListener(v -> {
                dialog.dismiss();
                List<BlocklistStore.Channel> chosen = new ArrayList<>();
                for (int i = 0; i < boxes.size(); i++) {
                    if (boxes.get(i).isChecked()) chosen.add(candidates.get(i).toChannel());
                }
                blockAll(chosen);
            });
            buttons.addView(no);
            buttons.addView(yes);
            content.addView(buttons);

            dialog.setContentView(content);
            if (dialog.getWindow() != null) {
                dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                dialog.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            }
            dialog.show();
        } catch (Exception ex) {
            Logger.printDebug(() -> "Could not show the related channels", ex);
        }
    }

    private static void blockAll(List<BlocklistStore.Channel> chosen) {
        if (chosen.isEmpty()) return;

        StringBuilder message = new StringBuilder();
        for (BlocklistStore.Channel channel : chosen) {
            BlocklistStore.blockChannel(channel);
            if (message.length() > 0) message.append('\n');
            message.append(str("morphe_blocklist_flyout_blocked_toast", channel.name));
        }
        Utils.showToastLong(message.toString());
        BlocklistLog.event("related_blocked", "count=" + chosen.size());
        Utils.runOnMainThreadDelayed(() -> {
            for (BlocklistStore.Channel channel : chosen) BlocklistFlyout.hideShownCardsOf(channel.name);
        }, 300);
    }

    private static TextView label(Activity activity, String text, int size, int color) {
        TextView view = new TextView(activity);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private static int dp(Activity activity, int value) {
        return (int) (value * activity.getResources().getDisplayMetrics().density + 0.5f);
    }
}
