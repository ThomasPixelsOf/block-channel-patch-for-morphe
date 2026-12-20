package app.morphe.extension.youtube.blocklist;

import static app.morphe.extension.shared.StringRef.str;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.graphics.drawable.Drawable;
import android.util.Pair;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.ResourceUtils;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.youtube.patches.VideoInformation;
import app.morphe.extension.youtube.patches.utils.FlyoutUtils;
import app.morphe.extension.youtube.patches.utils.requests.ChannelIdRequest;

/**
 * Adds "Block channel" to the three dots menu of a video.
 */
@SuppressWarnings("unused")
public final class BlocklistFlyout {

    /**
     * Injection point. Set to true while patching, if the blocklist patch is included.
     */
    public static boolean isPatchIncluded() {
        return false;
    }

    /**
     * Hides the cards on screen whose author is the channel. A card is recognised by its
     * accessibility description, which lists the author between dashes ("title – length – Name - views"),
     * so a video that only mentions the name in its title is not touched.
     */
    static void hideShownCardsOf(String channelName) {
        try {
            Activity activity = Utils.getActivity();
            if (activity == null || channelName.isBlank()) return;

            hideMatching(activity.getWindow().getDecorView(), "– " + channelName + " - ");
        } catch (Exception ex) {
            Logger.printDebug(() -> "Could not hide the shown cards", ex);
        }
    }

    private static void hideMatching(View view, String authorMarker) {
        CharSequence description = view.getContentDescription();
        if (description != null && description.toString().contains(authorMarker)) {
            hideUntilRecycled(view, true);
            return;
        }
        if (view instanceof ViewGroup group) {
            for (int i = 0, count = group.getChildCount(); i < count; i++) {
                hideMatching(group.getChildAt(i), authorMarker);
            }
        }
    }

    /**
     * Hides the card, and shows the view again when it leaves the screen. Lists reuse their views
     * for other cards, which must never be left hidden.
     */
    static void hideUntilRecycled(View card, boolean animate) {
        // The description is on the card itself or on a view inside it: hide the whole item.
        View target = card;
        for (int i = 0; i < 3; i++) {
            ViewParent parent = target.getParent();
            if (parent instanceof ViewGroup group && group.getChildCount() == 1 && group.getParent() instanceof ViewGroup) {
                target = group;
            } else {
                break;
            }
        }

        final View hidden = target;
        final ViewGroup.LayoutParams params = hidden.getLayoutParams();
        final int originalHeight = params == null ? 0 : params.height;
        final int originalWidth = params == null ? 0 : params.width;

        hidden.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                // Lists reuse their views: give it back as it was.
                v.animate().cancel();
                v.setVisibility(View.VISIBLE);
                // Always fully opaque: a card that was still fading in when it was hidden would keep
                // that half transparency, and look dimmed when the list reuses the view.
                v.setAlpha(1f);
                ViewGroup.LayoutParams p = v.getLayoutParams();
                if (p != null) {
                    p.height = originalHeight;
                    p.width = originalWidth;
                    v.setLayoutParams(p);
                }
                v.removeOnAttachStateChangeListener(this);
            }
        });

        // Fade out while the item shrinks, like YouTube's own "not interested".
        int startHeight = hidden.getHeight();
        if (!animate || params == null || startHeight <= 0) {
            hidden.setVisibility(View.GONE);
        } else {
            ValueAnimator shrink = ValueAnimator.ofInt(startHeight, 0);
            shrink.setDuration(280);
            shrink.addUpdateListener(animation -> {
                ViewGroup.LayoutParams p = hidden.getLayoutParams();
                if (p == null) return;
                p.height = (int) animation.getAnimatedValue();
                hidden.setLayoutParams(p);
                hidden.setAlpha(1f - animation.getAnimatedFraction());
            });
            shrink.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    hidden.setVisibility(View.GONE);
                }
            });
            shrink.start();
        }
        BlocklistLog.hidden(animate ? "flyout_instant" : "sweep", "card", "");
    }

    /**
     * Called by {@link FlyoutUtils} while it builds the menu.
     *
     * @return The index for the next button.
     */
    public static int addFlyoutButton(Object flyoutPanel, int index, boolean isMyTabHistoryFlyout) {
        if (isMyTabHistoryFlyout || !isPatchIncluded()) return index;

        Drawable icon = ResourceUtils.getDrawable(Utils.appIsUsingBoldIcons()
                ? "yt_fill_lock_vd_theme_24" : "yt_outline_lock_vd_theme_24");

        ChannelIdRequest request = FlyoutUtils.getFlyoutChannelIdRequest();
        if (request == null) {
            // Menus without a video of their own, such as the player settings, belong to the playing video.
            String id = VideoInformation.getChannelId();
            if (id.isEmpty()) return index;
            String name = VideoInformation.getChannelName();
            return FlyoutUtils.addFlyoutButton(flyoutPanel, icon, title(id),
                    view -> onClick(id, name.isEmpty() ? id : name), index);
        }

        // The channel of the video is looked up when the menu opens: the button is disabled
        // until it is known, then shows "Block" or "Unblock".
        return FlyoutUtils.addFlyoutButton(
                flyoutPanel,
                icon,
                str("morphe_blocklist_flyout_block"),
                view -> {
                    // The button is only enabled once the request is done, so this does not wait.
                    Pair<String, String> channelInfo = request.getChannelInfo();
                    if (channelInfo != null && !channelInfo.second.isEmpty()) {
                        String name = channelInfo.first.isEmpty() ? channelInfo.second : channelInfo.first;
                        onClick(channelInfo.second, name);
                    } else {
                        FlyoutUtils.dismissFlyout();
                    }
                },
                index,
                new FlyoutUtils.FlyoutButtonResource(request.getFuture(), text -> {
                    Pair<String, String> channelInfo = request.getChannelInfo();
                    String id = channelInfo == null ? "" : channelInfo.second;
                    if (id.isEmpty()) return false;
                    if (text != null) text.setText(title(id));
                    return true;
                })
        );
    }

    private static String title(String channelId) {
        return str(BlocklistStore.isBlocked(channelId)
                ? "morphe_blocklist_flyout_unblock" : "morphe_blocklist_flyout_block");
    }

    private static void onClick(String id, String name) {
        if (BlocklistStore.isBlocked(id)) {
            BlocklistStore.setChannelEnabled(id, false);
            Utils.showToastShort(str("morphe_blocklist_flyout_unblocked_toast", name));
        } else {
            BlocklistStore.blockChannel(new BlocklistStore.Channel(id, name, "", "", true));
            Utils.showToastShort(str("morphe_blocklist_flyout_blocked_toast", name));
            // The filter only decides when a card is built, so the cards that are
            // already on screen are hidden here, once the menu has closed.
            Utils.runOnMainThreadDelayed(() -> hideShownCardsOf(name), 300);
            RelatedChannels.suggestAfterBlock(id, name);
        }
        FlyoutUtils.dismissFlyout();
    }
}
