// Host-only stub: the real VentoyAssets lives in usb/ventoy/VentoyAssets.kt and loads
// assets through android.content.res.AssetManager. Only the pinned release name is needed
// by the headless UI check.
package usb.ventoy

object VentoyAssets {
    const val PINNED_RELEASE = "1.1.18"
}
