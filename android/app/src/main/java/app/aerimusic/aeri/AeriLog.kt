package app.aerimusic.aeri

import android.util.Log

object AeriLog {
    fun i(tag: String, msg: String) {
        Log.i(tag, msg)
        runCatching { NativeBridge.nativeLog(tag, msg) }
    }

    fun w(tag: String, msg: String) {
        Log.w(tag, msg)
        runCatching { NativeBridge.nativeLog(tag, msg) }
    }
}
