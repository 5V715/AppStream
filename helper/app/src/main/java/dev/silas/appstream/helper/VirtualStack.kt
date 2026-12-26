package dev.silas.appstream.helper

import android.app.PendingIntent
import android.companion.CompanionDeviceManager
import android.companion.virtual.VirtualDeviceManager
import android.companion.virtual.VirtualDeviceParams
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.display.VirtualDisplayConfig
import android.hardware.input.VirtualTouchEvent
import android.hardware.input.VirtualTouchscreen
import android.hardware.input.VirtualTouchscreenConfig
import android.view.Surface
import java.util.concurrent.Executors
import java.util.function.IntConsumer

/**
 * The phone-side chain, the same recipe decompiled from com.google.ambient.streaming:
 * association -> VirtualDevice (always-unlocked) -> trusted display (backed by the encoder
 * Surface) -> virtual touchscreen -> launch the target app -> activity listeners.
 *
 * Every public API here is API 34+. The gate is the CREATE_VIRTUAL_DEVICE permission, held
 * by the shell uid we run as. Each method throws on failure so Main can report the step.
 */
const val APP_STREAMING_PROFILE = "android.app.role.COMPANION_DEVICE_APP_STREAMING"

class VirtualStack(private val ctx: Context) {

    private val executor = Executors.newSingleThreadExecutor()

    private var device: VirtualDeviceManager.VirtualDevice? = null
    private var display: VirtualDisplay? = null
    private var touchscreen: VirtualTouchscreen? = null
    var displayId: Int = -1; private set
    private var dispW = 0
    private var dispH = 0

    /** Returns the id of an app-streaming association owned by our (shell) package, or -1. */
    fun findAssociation(): Int {
        val cdm = ctx.getSystemService(CompanionDeviceManager::class.java)
            ?: error("no CompanionDeviceManager")
        // getMyAssociations() returns associations owned by the calling package (com.android.shell).
        val assocs = cdm.myAssociations
        for (a in assocs) {
            if (a.deviceProfile == APP_STREAMING_PROFILE) return a.id
        }
        return -1
    }

    fun createDevice(associationId: Int) {
        val vdm = ctx.getSystemService(VirtualDeviceManager::class.java)
            ?: error("no VirtualDeviceManager (API < 34 or service unavailable)")
        val params = VirtualDeviceParams.Builder()
            .setName("AppStream")
            .setLockState(VirtualDeviceParams.LOCK_STATE_ALWAYS_UNLOCKED)
            // Keep the streamed app out of the phone's own recents.
            .setDevicePolicy(VirtualDeviceParams.POLICY_TYPE_RECENTS, VirtualDeviceParams.DEVICE_POLICY_CUSTOM)
            .build()
        device = vdm.createVirtualDevice(associationId, params)
    }

    fun createDisplay(surface: Surface, width: Int, height: Int, dpi: Int) {
        val dev = device ?: error("device not created")
        dispW = width; dispH = height
        // A VirtualDevice display is trusted and in the device's own display group by
        // construction, so we only need PUBLIC here; trust/own-group are implied.
        val config = VirtualDisplayConfig.Builder("AppStreamDisplay", width, height, dpi)
            .setSurface(surface)
            .setFlags(DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC)
            .build()
        display = dev.createVirtualDisplay(config, executor, object : VirtualDisplay.Callback() {
            override fun onStopped(d: VirtualDisplay) {}
            override fun onPaused(d: VirtualDisplay) {}
            override fun onResumed(d: VirtualDisplay) {}
        }) ?: error("createVirtualDisplay returned null")
        displayId = display!!.display.displayId
    }

    fun createTouchscreen() {
        val dev = device ?: error("device not created")
        val config = VirtualTouchscreenConfig.Builder(dispW, dispH)
            .setInputDeviceName("appstream-touch")
            .setAssociatedDisplayId(displayId)
            .build()
        touchscreen = dev.createVirtualTouchscreen(config)
    }

    fun launch(pkg: String) {
        val intent = ctx.packageManager.getLaunchIntentForPackage(pkg)
            ?: error("no launch intent for $pkg (installed?)")
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(
            ctx, 0, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val dev = device ?: error("device not created")
        dev.launchPendingIntent(displayId, pi, executor, IntConsumer { /* launch result code */ })
    }

    /** action: 0 down, 1 up, 2 move. x/y are already in display pixels. */
    fun injectTouch(action: Int, x: Float, y: Float) {
        val ts = touchscreen ?: return
        val vAction = when (action) {
            0 -> VirtualTouchEvent.ACTION_DOWN
            1 -> VirtualTouchEvent.ACTION_UP
            else -> VirtualTouchEvent.ACTION_MOVE
        }
        val ev = VirtualTouchEvent.Builder()
            .setToolType(VirtualTouchEvent.TOOL_TYPE_FINGER)
            .setPointerId(0)
            .setAction(vAction)
            .setX(x.coerceIn(0f, (dispW - 1).toFloat()))
            .setY(y.coerceIn(0f, (dispH - 1).toFloat()))
            .setPressure(if (vAction == VirtualTouchEvent.ACTION_UP) 0f else 1f)
            .build()
        ts.sendTouchEvent(ev)
    }

    fun addListeners(onTop: (ComponentName?) -> Unit, onEmpty: () -> Unit) {
        val dev = device ?: return
        dev.addActivityListener(executor, object : VirtualDeviceManager.ActivityListener {
            override fun onTopActivityChanged(displayId: Int, topActivity: ComponentName) = onTop(topActivity)
            override fun onDisplayEmpty(displayId: Int) = onEmpty()
        })
    }

    fun close() {
        try { display?.release() } catch (_: Throwable) {}
        try { device?.close() } catch (_: Throwable) {}
    }
}
