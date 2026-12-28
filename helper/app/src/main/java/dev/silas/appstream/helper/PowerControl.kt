package dev.silas.appstream.helper


/** Switches the phone's own panel; the virtual display is never touched. */
object PowerControl {

    /** Android 15+: switches only the panel; power state and keyguard are untouched. */
    fun panelPower(on: Boolean): Boolean {
        val dmg = Class.forName("android.hardware.display.DisplayManagerGlobal")
        val m = dmg.methods.first { it.name == "requestDisplayPower" && it.parameterTypes.size == 2 }
        // The second parameter was a boolean first and a Display.STATE_* int later.
        val state: Any = if (m.parameterTypes[1] == Boolean::class.javaPrimitiveType) on else if (on) 2 else 1
        return m.invoke(dmg.getMethod("getInstance").invoke(null), 0, state) as? Boolean ?: true
    }

    /** Is the phone itself awake? The global flag can stay true because of our virtual display. */
    fun phoneAwake(pm: android.os.PowerManager): Boolean = try {
        pm.javaClass.getMethod("isInteractive", Int::class.javaPrimitiveType).invoke(pm, 0) as Boolean
    } catch (_: ReflectiveOperationException) {
        try {   // Android 15 has it only on the service interface
            val f = android.os.PowerManager::class.java.getDeclaredField("mService").apply { isAccessible = true }
            val svc = f.get(pm)!!
            svc.javaClass.getMethod("isDisplayInteractive", Int::class.javaPrimitiveType).invoke(svc, 0) as Boolean
        } catch (_: ReflectiveOperationException) { pm.isInteractive }
    }

    /** Someone locked and then woke the phone: they want to see it, so give the panel back. */
    fun restorePanelOnWake(pm: android.os.PowerManager) = Thread {
        var slept = false
        while (true) {
            Thread.sleep(300)
            try {
                if (!phoneAwake(pm)) slept = true
                else if (slept) { panelPower(true); Log.i("  phone was woken: panel back on"); return@Thread }
            } catch (t: Throwable) { Log.e("  wake watch failed: $t"); return@Thread }
        }
    }.apply { isDaemon = true }.start()
}

/** Run on its own after the engine ends (however it ended), so the phone is never left dark. */
object PanelOn {
    @JvmStatic fun main(args: Array<String>) {
        SystemContext.ensureMainLooper()
        try {
            // If the phone was put to sleep meanwhile, its screen is off for that reason: leave it.
            val pm = SystemContext.get().getSystemService(android.os.PowerManager::class.java)
            if (PowerControl.phoneAwake(pm)) PowerControl.panelPower(true)
        } catch (t: Throwable) { Log.e("panel on failed: $t") }
    }
}
