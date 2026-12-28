package dev.silas.appstream.helper

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.text.InputType
import android.util.Log
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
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
 * runs the engine (Main) as the shell uid — no PC. Pairing is one-time; the connect port is found
 * over mDNS, so the normal flow is Pair once, then Connect & Run.
 *
 * Layout: the form and the log live in two SEPARATE scroll regions, so log output auto-scrolls its
 * own region and never moves the input fields.
 */
class SpikeActivity : Activity() {
    private lateinit var logView: TextView
    private lateinit var logScroll: ScrollView
    private val T = "AppStreamSpike"

    private fun log(s: String) {
        Log.i(T, s)
        runOnUiThread {
            logView.append(s + "\n")
            logScroll.post { logScroll.fullScroll(ScrollView.FOCUS_DOWN) }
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

        fun header(t: String) = TextView(this).apply {
            text = t; textSize = 12f; setPadding(0, 16, 0, 4); alpha = 0.6f
        }
        fun field(hint: String, value: String = "", number: Boolean = false) = EditText(this).apply {
            this.hint = hint; setText(value)
            if (number) inputType = InputType.TYPE_CLASS_NUMBER
        }

        val pairPort = field("pairing port (from Pair-with-code dialog)", number = true)
        val pairCode = field("6-digit pairing code", number = true)
        val pairBtn = Button(this).apply { text = "1 · Pair (one-time)" }

        val pkg = field("package to stream (app mode)", prefs.getString("pkg", "com.duolingo")!!)
        val desktop = CheckBox(this).apply {
            text = "Full desktop (instead of a single app)"
            isChecked = prefs.getBoolean("desktop", false)
        }
        val runBtn = Button(this).apply { text = "2 · Connect & Run engine" }
        val copyBtn = Button(this).apply { text = "Copy log" }

        val advanced = CheckBox(this).apply { text = "Advanced: manual host / port" }
        val host = field("adb host", prefs.getString("host", "127.0.0.1")!!).apply { visibility = View.GONE }
        val connectPort = field("connect port", prefs.getString("cport", "")!!, number = true).apply { visibility = View.GONE }
        advanced.setOnCheckedChangeListener { _, on ->
            host.visibility = if (on) View.VISIBLE else View.GONE
            connectPort.visibility = if (on) View.VISIBLE else View.GONE
        }

        // --- form region (its own scroll) ---
        val form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 8, 24, 8) }
        listOf(
            header("Pairing — only the first time"), pairPort, pairCode, pairBtn,
            header("Stream"), pkg, desktop, runBtn, copyBtn,
            advanced, host, connectPort
        ).forEach { form.addView(it) }
        val formScroll = ScrollView(this).apply { addView(form) }

        // --- log region (its own scroll) ---
        logView = TextView(this).apply { setTextIsSelectable(true); textSize = 12f; setPadding(24, 4, 24, 16) }
        logScroll = ScrollView(this).apply { addView(logView) }

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(formScroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 3f))
        root.addView(logScroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 2f))
        setContentView(root)

        copyBtn.setOnClickListener {
            val cm = getSystemService(android.content.ClipboardManager::class.java)
            cm.setPrimaryClip(android.content.ClipData.newPlainText("AppStream log", logView.text))
            android.widget.Toast.makeText(this, "log copied", android.widget.Toast.LENGTH_SHORT).show()
        }

        pairBtn.setOnClickListener {
            val h = host.text.toString().trim().ifEmpty { "127.0.0.1" }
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
            val h = host.text.toString().trim().ifEmpty { "127.0.0.1" }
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
            if (!ok) { log("could not connect — enable Wireless debugging, or tick Advanced and type the connect port"); return }
            log("CONNECT OK")

            val apk = applicationInfo.sourceDir
            val modeArgs =
                if (isDesktop) "--mode=desktop --w=1280 --h=720 --dpi=160"
                else "--mode=app --pkg=$target --w=1080 --h=1920 --dpi=320"
            val cmd = "CLASSPATH=$apk app_process / dev.silas.appstream.helper.Main $modeArgs --port=8080"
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
