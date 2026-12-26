package dev.silas.appstream.helper

/** Logs to both stdout (visible in the adb run) and logcat (tag AppStreamHelper). */
object Log {
    private const val TAG = "AppStreamHelper"
    fun i(msg: String) { println(msg); android.util.Log.i(TAG, msg) }
    fun e(msg: String) { System.err.println(msg); android.util.Log.e(TAG, msg) }
}
