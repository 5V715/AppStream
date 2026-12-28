package dev.silas.appstream.helper

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.text.InputType
import android.util.Log
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.BufferedReader
import java.io.InputStreamReader

/**
 * Path-B spike UI. Pairs with and connects to the phone's OWN adbd over wireless debugging, then
 * runs the engine (Main) as the shell uid — no PC. Pairing is one-time: once it succeeds the key
 * is stored, so later you only tap "Connect & Run".
 *
 * Wireless debugging (Developer options → Wireless debugging) must be ON.
 *  - "Pair device with pairing code" shows ip:PAIR_PORT + a 6-digit code  → Pair
 *  - the main Wireless debugging screen shows ip:CONNECT_PORT             → Connect & Run
 *
 * The whole screen scrolls, so it stays usable in split screen (needed to keep the pairing dialog
 * open while typing the code).
 */
class SpikeActivity : Activity() {
    private lateinit var logView: TextView
    private lateinit var scroll: ScrollView
    private val T = "AppStreamSpike"

    private fun log(s: String) {
        Log.i(T, s)
        runOnUiThread {
            logView.append(s + "\n")
            scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
        }
    }

    private fun logError(label: String, e: Throwable) {
        val c = (e as? java.lang.reflect.InvocationTargetException)?.targetException ?: e
        log("$label: ${c.javaClass.simpleName}: ${c.message}")
        c.stackTrace.take(12).forEach { log("    at $it") }
        c.cause?.let { log("  caused by ${it.javaClass.simpleName}: ${it.message}") }
    }

    override fun onCreate(st: Bundle?) {
        super.onCreate(st)
        val prefs = getSharedPreferences("spike", Context.MODE_PRIVATE)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 24, 24, 24) }

        fun field(hint: String, value: String, number: Boolean = false) = EditText(this).apply {
            this.hint = hint; setText(value)
            if (number) inputType = InputType.TYPE_CLASS_NUMBER
        }
        val host = field("adb host (phone IP, or 127.0.0.1)", prefs.getString("host", "127.0.0.1")!!)
        val pairPort = field("pairing port (from Pair-with-code dialog)", "", true)
        val pairCode = field("6-digit pairing code", "", true)
        val connectPort = field("connect port (optional — auto-detected)", prefs.getString("cport", "")!!, true)
        val pkg = field("package to stream (app mode)", prefs.getString("pkg", "com.duolingo")!!)
        val desktop = CheckBox(this).apply {
            text = "Full desktop (instead of a single app)"
            isChecked = prefs.getBoolean("desktop", false)
        }

        val pairBtn = Button(this).apply { text = "1 · Pair (one-time)" }
        val runBtn = Button(this).apply { text = "2 · Connect & Run engine" }
        val copyBtn = Button(this).apply { text = "Copy log" }

        logView = TextView(this).apply { setTextIsSelectable(true); textSize = 12f; setPadding(0, 16, 0, 0) }

        copyBtn.setOnClickListener {
            val cm = getSystemService(android.content.ClipboardManager::class.java)
            cm.setPrimaryClip(android.content.ClipData.newPlainText("AppStream log", logView.text))
            android.widget.Toast.makeText(this, "log copied", android.widget.Toast.LENGTH_SHORT).show()
        }

        listOf<android.view.View>(host, pairPort, pairCode, pairBtn, connectPort, pkg, desktop, runBtn, copyBtn, logView)
            .forEach { col.addView(it) }
        scroll = ScrollView(this).apply { addView(col) }
        setContentView(scroll)

        pairBtn.setOnClickListener {
            val h = host.text.toString().trim()
            val p = pairPort.text.toString().trim().toIntOrNull()
            val c = pairCode.text.toString().trim()
            if (p == null || c.length != 6) { log("need a pairing port and a 6-digit code"); return@setOnClickListener }
            prefs.edit().putString("host", h).apply()
            Thread {
                try {
                    log("pairing with $h:$p …")
                    val ok = AdbManager.get(this).pair(h, p, c)
                    log(if (ok) "PAIR OK — you won't need to pair again" else "PAIR returned false")
                } catch (e: Throwable) { logError("PAIR FAILED", e) }
            }.start()
        }

        runBtn.setOnClickListener {
            val h = host.text.toString().trim()
            val p = connectPort.text.toString().trim().toIntOrNull()   // optional
            val target = pkg.text.toString().trim()
            val isDesktop = desktop.isChecked
            prefs.edit().putString("host", h).putString("cport", (p?.toString() ?: ""))
                .putString("pkg", target).putBoolean("desktop", isDesktop).apply()
            Thread { connectAndRun(h, p, target, isDesktop) }.start()
        }
    }

    private fun connectAndRun(h: String, p: Int?, target: String, isDesktop: Boolean) {
        try {
            val mgr = AdbManager.get(this)
            // Find adbd over mDNS so no port needs typing; fall back to a manual host:port if given.
            var ok = false
            try {
                log("finding adbd via mDNS … (Wireless debugging must be ON)")
                ok = mgr.autoConnect(this, 20_000)
                log("autoConnect -> $ok")
            } catch (e: Throwable) { logError("autoConnect failed", e) }
            if (!ok && p != null) {
                log("falling back to $h:$p …")
                ok = mgr.connect(h, p)
                log("connect -> $ok")
            }
            if (!ok) { log("could not connect — enable Wireless debugging, or type the connect port and retry"); return }
            log("CONNECT OK")

            val apk = applicationInfo.sourceDir
            // Desktop = landscape, desktop-shaped canvas (not phone portrait); app = phone portrait.
            val modeArgs =
                if (isDesktop) "--mode=desktop --w=1280 --h=720 --dpi=160"
                else "--mode=app --pkg=$target --w=1080 --h=1920 --dpi=320"
            val cmd = "CLASSPATH=$apk app_process / dev.silas.appstream.helper.Main " +
                "$modeArgs --port=8080"
            log("running engine as shell:")
            log(cmd)
            val stream = mgr.openStream("shell:$cmd")
            val reader = BufferedReader(InputStreamReader(stream.openInputStream()))
            while (true) {
                val line = reader.readLine() ?: break
                log(line)
            }
            log("engine stream ended")
        } catch (e: Throwable) {
            logError("RUN FAILED", e)
        }
    }
}
