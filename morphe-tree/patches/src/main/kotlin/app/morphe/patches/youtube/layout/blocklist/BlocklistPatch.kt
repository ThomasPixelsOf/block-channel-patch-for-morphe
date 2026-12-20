package app.morphe.patches.youtube.layout.blocklist

import app.morphe.patcher.patch.patch
import app.morphe.patches.shared.misc.litho.filter.addLithoFilter
import app.morphe.patches.youtube.layout.flyout.flyoutPatch
import app.morphe.patches.youtube.misc.litho.filter.lithoFilterPatch
import app.morphe.patches.youtube.misc.settings.settingsPatch
import app.morphe.patches.youtube.shared.Constants.COMPATIBILITY_YOUTUBE
import app.morphe.patches.youtube.video.information.videoInformationPatch
import app.morphe.util.setExtensionIsPatchIncluded

private const val BLOCKLIST_FILTER =
    "Lapp/morphe/extension/youtube/patches/components/BlocklistFilter;"

private const val BLOCKLIST_FLYOUT =
    "Lapp/morphe/extension/youtube/blocklist/BlocklistFlyout;"

@Suppress("unused")
val blocklistPatch = patch(
    name = "Blocklist",
    description = "Adds a blocklist screen to hide the videos of blocked channels and videos with blocked words, " +
            "and a block channel button in the video menu."
) {
    dependsOn(
        lithoFilterPatch,
        settingsPatch,
        flyoutPatch,
        videoInformationPatch
    )

    compatibleWith(COMPATIBILITY_YOUTUBE)

    execute {
        // The blocklist screen is opened from its own entry in the app settings,
        // which is added by the settings patch.
        addLithoFilter(BLOCKLIST_FILTER)

        setExtensionIsPatchIncluded(BLOCKLIST_FLYOUT)
    }
}
