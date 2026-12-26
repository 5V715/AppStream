package dev.silas.appstream.helper

import android.app.Activity
import android.os.Bundle
import android.text.InputType
import android.util.Log
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.BufferedReader
import java.io.InputStreamReader

/**
 * Path-B spike UI. Pairs with and connects to the phone's OWN adbd over wireless debugging, then
 * runs the engine (Main) as the shell uid — no PC. Proves whether loopback adb self-launch works
 * on this phone before building the real app UI around it.
 *
 * Wireless debugging (Developer options → Wireless debugging) must be ON.
 *  - "Pair device with pairing code" shows ip:PAIR_PORT + a 6-digit code  → Pair
 *  - the main Wireless debugging screen shows ip:CONNECT_PORT             → Connect & Run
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

    override fun onCreate(st: Bundle?) {
        super.onCreate(st)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 24, 24, 24) }

        fun field(hint: String, value: String, number: Boolean = false) = EditText(this).apply {
            this.hint = hint; setText(value)
            if (number) inputType = InputType.TYPE_CLASS_NUMBER
        }
        val host = field("adb host (phone IP, or 127.0.0.1)", "127.0.0.1")
        val pairPort = field("pairing port", "", true)
        val pairCode = field("6-digit pairing code", "", true)
        val connectPort = field("connect port", "", true)
        val pkg = field("package to stream", "com.duolingo")

        val pairBtn = Button(this).apply { text = "1 · Pair" }
        val runBtn = Button(this).apply { text = "2 · Connect & Run engine" }

        logView = TextView(this).apply { setTextIsSelectable(true); textSize = 12f }
        scroll = ScrollView(this).apply { addView(logView) }

        listOf(host, pairPort, pairCode, pairBtn, connectPort, pkg, runBtn).forEach { root.addView(it) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, -1))
        setContentView(root)

        pairBtn.setOnClickListener {
            val h = host.text.toString().trim()
            val p = pairPort.text.toString().trim().toIntOrNull()
            val c = pairCode.text.toString().trim()
            if (p == null || c.length != 6) { log("need a pairing port and a 6-digit code"); return@setOnClickListener }
            Thread {
                try {
                    log("pairing with $h:$p …")
                    val ok = AdbManager.get(this).pair(h, p, c)
                    log(if (ok) "PAIR OK" else "PAIR returned false")
                } catch (e: Throwable) { log("PAIR FAILED: ${e.javaClass.simpleName}: ${e.message}") }
            }.start()
        }

        runBtn.setOnClickListener {
            val h = host.text.toString().trim()
            val p = connectPort.text.toString().trim().toIntOrNull()
            val target = pkg.text.toString().trim()
            if (p == null) { log("need a connect port"); return@setOnClickListener }
            Thread { connectAndRun(h, p, target) }.start()
        }
    }

    private fun connectAndRun(h: String, p: Int, target: String) {
        try {
            val mgr = AdbManager.get(this)
            log("connecting to $h:$p …")
            val ok = mgr.connect(h, p)
            log(if (ok) "CONNECT OK" else "CONNECT returned false")

            val apk = applicationInfo.sourceDir
            val cmd = "CLASSPATH=$apk app_process / dev.silas.appstream.helper.Main " +
                "--pkg=$target --w=1080 --h=1920 --dpi=320 --port=8080"
            log("running engine as shell: $cmd")
            val stream = mgr.openStream("shell:$cmd")
            val reader = BufferedReader(InputStreamReader(stream.openInputStream()))
            while (true) {
                val line = reader.readLine() ?: break
                log(line)
            }
            log("engine stream ended")
        } catch (e: Throwable) {
            log("RUN FAILED: ${e.javaClass.simpleName}: ${e.message}")
        }
    }
}
