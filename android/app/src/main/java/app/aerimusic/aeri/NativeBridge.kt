package app.aerimusic.aeri

object NativeBridge {
    @JvmStatic external fun nativeUpdateInsets(top: Int, bottom: Int, left: Int, right: Int, imeBottom: Int)
    @JvmStatic external fun nativeOnBackPressed(): Boolean
    @JvmStatic external fun nativeOnWebViewResult(reqId: Long, status: Int, payload: String)
    @JvmStatic external fun nativeOnFilePickerResult(reqId: Long, packedPaths: String)
    @JvmStatic external fun nativeOnPermissionResult(reqId: Long, granted: Boolean)
    @JvmStatic external fun nativeOnMediaAction(actionCode: Int, positionMs: Long)
    @JvmStatic external fun nativeOnDeepLink(url: String)
    @JvmStatic external fun nativeSetAppInBackground(inBackground: Boolean)
    @JvmStatic external fun nativeOpenNowPlaying()
    @JvmStatic external fun nativeFlushState()
    @JvmStatic external fun nativeShutdown()
    @JvmStatic external fun nativeOnUsbDacChanged(deviceId: Int, productName: String)
    @JvmStatic external fun nativeLog(tag: String, msg: String)
}
