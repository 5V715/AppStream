package dev.silas.appstream.helper

import android.app.Activity
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.InputEvent
import android.view.MotionEvent
import android.view.Surface

/**
 * Grant test for the "pure installed app" path (A). Runs as THIS app's own uid (not shell) and
 * checks whether, after `adb pm grant`, a normal app can do the two privileged things the engine
 * needs: create a trusted / own-group / always-unlocked virtual display, and inject input.
 *
 *   adb install -r app-debug.apk
 *   adb shell pm grant dev.silas.appstream.helper android.permission.ADD_TRUSTED_DISPLAY
 *   adb shell pm grant dev.silas.appstream.helper android.permission.ADD_ALWAYS_UNLOCKED_DISPLAY
 *   adb shell pm grant dev.silas.appstream.helper android.permission.INJECT_EVENTS
 *   adb shell am start -n dev.silas.appstream.helper/.ProbeActivity
 *   adb logcat -s AppStreamProbe:*
 *
 * A `pm grant` that prints "not a changeable permission type" already means that permission
 * can't be given to a normal app → path A is out for it.
 */
class ProbeActivity : Activity() {
    private val T = "AppStreamProbe"
    private fun pass(m: String) = Log.i(T, "PASS $m")
    private fun fail(m: String, t: Throwable) {
        val c = (t as? java.lang.reflect.InvocationTargetException)?.targetException ?: t
        Log.e(T, "FAIL $m: ${c.javaClass.simpleName}: ${c.message}")
    }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        Log.i(T, "probe build ${BuildConfig.BUILD_TAG}  uid=${Process.myUid()} (shell=2000)")

        val FLAG_PUBLIC = 1; val FLAG_OWN_CONTENT_ONLY = 1 shl 3; val FLAG_TRUSTED = 1 shl 10
        val FLAG_OWN_DISPLAY_GROUP = 1 shl 11; val FLAG_ALWAYS_UNLOCKED = 1 shl 12; val FLAG_OWN_FOCUS = 1 shl 14
        val dm = getSystemService(DisplayManager::class.java)

        // Plain public display first — isolates whether the trusted flags are the blocker.
        try {
            val vd = dm.createVirtualDisplay("probe-plain", 640, 480, 160, dummySurface(640, 480),
                FLAG_PUBLIC or FLAG_OWN_CONTENT_ONLY)
            pass("createVirtualDisplay(plain public) -> display ${vd?.display?.displayId}")
        } catch (t: Throwable) { fail("createVirtualDisplay(plain public)", t) }

        // The one the engine actually needs: trusted + own group + always unlocked.
        try {
            val flags = FLAG_PUBLIC or FLAG_OWN_CONTENT_ONLY or FLAG_TRUSTED or
                FLAG_OWN_DISPLAY_GROUP or FLAG_ALWAYS_UNLOCKED or FLAG_OWN_FOCUS
            val vd = dm.createVirtualDisplay("probe-trusted", 1080, 1920, 320, dummySurface(1080, 1920), flags)
            pass("createVirtualDisplay(trusted|own-group|always-unlocked) -> display ${vd?.display?.displayId}")
        } catch (t: Throwable) { fail("createVirtualDisplay(trusted|own-group|always-unlocked)", t) }

        // Input injection as our own uid (needs INJECT_EVENTS). SecurityException => not granted.
        try {
            val im = getSystemService(Class.forName("android.hardware.input.InputManager"))
            val now = SystemClock.uptimeMillis()
            val ev = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 100f, 100f, 0)
            val res = im.javaClass
                .getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
                .invoke(im, ev, 0 /* ASYNC */)
            ev.recycle()
            pass("injectInputEvent -> $res")
        } catch (t: Throwable) { fail("injectInputEvent", t) }

        Log.i(T, "probe done — see PASS/FAIL above")
        finish()
    }

    private fun dummySurface(w: Int, h: Int): Surface {
        val st = SurfaceTexture(false); st.setDefaultBufferSize(w, h); return Surface(st)
    }
}
