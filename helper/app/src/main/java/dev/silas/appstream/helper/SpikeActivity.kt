package dev.silas.appstream.helper

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.BufferedReader
import java.io.InputStreamReader

/**
 * Pairs with this phone's own adbd (once), then starts the engine through it as the shell uid.
 *
 * targetSdk 35 draws edge-to-edge, so the root view pads itself by the system bar and keyboard
 * insets. There is no ActionBar: the content would be laid out underneath it.
 */
class SpikeActivity : Activity() {
    private lateinit var logView: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var pairStatus: TextView
    private val prefs by lazy { getSharedPreferences("spike", Context.MODE_PRIVATE) }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(st: Bundle?) {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        super.onCreate(st)

        fun label(t: String, size: Float, top: Int = 12) = TextView(this).apply { text = t; textSize = size; setPadding(0, dp(top), 0, dp(4)) }
        fun field(hint: String, value: String = "", number: Boolean = false) = EditText(this).apply {
            this.hint = hint; setText(value); isSingleLine = true
            if (number) inputType = InputType.TYPE_CLASS_NUMBER
        }
        fun button(t: String, click: () -> Unit) = Button(this).apply { text = t; isAllCaps = false; setOnClickListener { click() } }

        val form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), 0, dp(16), dp(8)) }
        fun add(vararg v: View) = v.forEach { form.addView(it, MATCH_PARENT, WRAP_CONTENT) }

        // 1. Pair
        val port = field("Pairing port", number = true)
        val code = field("Pairing code", number = true)
        pairStatus = label("", 14f, 0)
        add(label("AppStream", 22f), label("1. Pair (only once)", 16f), pairStatus,
            button("Pair using a notification") { startNotificationPairing() },
            label("Or type both yourself (split screen):", 13f))
        add(LinearLayout(this).apply {
            addView(port, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(code, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(button("Pair") {
                val p = port.text.toString().toIntOrNull()
                val c = code.text.toString()
                if (p == null || c.length != 6) UiLog.add("enter the pairing port and the 6-digit code")
                else background("PAIR FAILED") { Pairing.pair(applicationContext, "127.0.0.1", p, c); runOnUiThread { refresh() } }
            }, WRAP_CONTENT, WRAP_CONTENT)
        })

        // 2. Stream
        val pkg = field("App package", prefs.getString("pkg", "com.duolingo")!!)
        val desktop = CheckBox(this).apply { text = "Full desktop instead of one app"; isChecked = prefs.getBoolean("desktop", false) }
        val connectPort = field("Connect port (only if it isn't found automatically)", number = true)
        add(label("2. Stream", 16f), pkg, desktop, connectPort,
            button("Start streaming") {
                val target = pkg.text.toString().trim()
                val full = desktop.isChecked
                if (!full && !target.matches(Regex("[A-Za-z0-9_.]+"))) UiLog.add("that isn't a valid package name")
                else {
                    prefs.edit().putString("pkg", target).putBoolean("desktop", full).apply()
                    val p = connectPort.text.toString().toIntOrNull()
                    background("RUN FAILED") { connectAndRun(p, target, full) }
                }
            },
            button("Stop streaming") { background("STOP FAILED") { if (connect(null)) stopEngine(); UiLog.add("stopped") } },
            button("Copy log") {
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("AppStream log", UiLog.text()))
                Toast.makeText(this, "Log copied", Toast.LENGTH_SHORT).show()
            })

        logView = TextView(this).apply { setTextIsSelectable(true); textSize = 12f; setPadding(dp(16), dp(8), dp(16), dp(8)) }
        logScroll = ScrollView(this).apply { addView(logView) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(ScrollView(context).apply { addView(form) }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 3f))
            addView(logScroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            setOnApplyWindowInsetsListener { v, insets ->
                val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                v.setPadding(i.left, i.top, i.right, i.bottom)
                // Give the whole remaining height to the fields while typing.
                logScroll.visibility = if (insets.isVisible(WindowInsets.Type.ime())) View.GONE else View.VISIBLE
                WindowInsets.CONSUMED
            }
        }
        setContentView(root)
        val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        window.insetsController?.setSystemBarsAppearance(if (night) 0 else APPEARANCE_LIGHT_STATUS_BARS, APPEARANCE_LIGHT_STATUS_BARS)
    }

    override fun onStart() { super.onStart(); UiLog.listener = { runOnUiThread { refresh() } }; refresh() }
    override fun onStop() { UiLog.listener = null; super.onStop() }

    private fun refresh() {
        pairStatus.text = if (Pairing.isPaired(this)) "Paired. You can go straight to step 2." else "Not paired yet."
        logView.text = UiLog.text()
        logScroll.post { logScroll.scrollTo(0, logView.height) }
    }

    private fun background(label: String, body: () -> Unit) {
        Thread { try { body() } catch (e: Throwable) { UiLog.error(label, e) } }.start()
    }

    // ---- pairing through the notification ----

    private fun startNotificationPairing() {
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        else promptAndOpenSettings()
    }

    override fun onRequestPermissionsResult(rc: Int, p: Array<out String>, r: IntArray) {
        if (r.firstOrNull() == PackageManager.PERMISSION_GRANTED) promptAndOpenSettings()
        else UiLog.add("notifications are blocked: allow them for AppStream, or type port and code yourself")
    }

    private fun promptAndOpenSettings() {
        Pairing.showCodePrompt(this)
        val key = "toggle_adb_wireless"   // scrolls Developer options to "Wireless debugging"
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                .putExtra(":settings:fragment_args_key", key)
                .putExtra(":settings:show_fragment_args", Bundle().apply { putString(":settings:fragment_args_key", key) }))
        } catch (e: Exception) { UiLog.error("could not open Developer options", e) }
    }

    // ---- streaming ----

    private fun connect(port: Int?): Boolean {
        val mgr = AdbManager.get(applicationContext)
        var ok = mgr.isConnected
        if (!ok && port != null) { UiLog.add("connecting to 127.0.0.1:$port …"); ok = mgr.connect("127.0.0.1", port) }
        if (!ok) { UiLog.add("looking for wireless debugging on this phone …"); ok = mgr.autoConnect(applicationContext, 20_000) }
        UiLog.add(if (ok) "CONNECT OK" else "could not connect: is Wireless debugging on, and is this app paired?")
        return ok
    }

    /** Runs a shell command, blocking until it ends. libadb signals the end as "Stream closed", not EOF. */
    private fun shell(cmd: String, line: (String) -> Unit) {
        val reader = BufferedReader(InputStreamReader(AdbManager.get(applicationContext).openStream("shell:$cmd").openInputStream()))
        try { reader.forEachLine(line) }
        catch (e: java.io.IOException) { if (e.message?.startsWith("Stream closed") != true) throw e }
    }

    private fun stopEngine() = shell("$KILL_OLD; pkill -f '^$OLD_TAIL'") { UiLog.add(it) }

    private fun connectAndRun(port: Int?, target: String, full: Boolean) {
        if (!connect(port)) return
        val mode = if (full) "--mode=desktop --w=1280 --h=720 --dpi=160" else "--mode=app --pkg=$target --w=1080 --h=1920 --dpi=320"
        // One command, because libadb can reject a stream opened right after another closed:
        // end an earlier engine (it holds the port), start the new one, show its log.
        // The engine writes to a file and ignores the hang-up: with the screen dark Android cuts this
        // app's network, and an engine writing to the app directly would block and freeze the stream.
        // \$C keeps pkill from matching this shell. PanelOn runs however the engine ends.
        val java = "CLASSPATH=${applicationInfo.sourceDir} app_process / dev.silas.appstream.helper."
        val cmd = "C=Main; L=$ENGINE_LOG; pkill -f '^$OLD_TAIL'; $KILL_OLD && sleep 1; : > \$L; " +
            "(trap '' HUP; $java\$C $mode --port=8080; ${java}PanelOn) < /dev/null >> \$L 2>&1 & " +
            "tail -n +1 -f \$L"
        UiLog.add(cmd)
        shell(cmd) { UiLog.add(it) }
        UiLog.add("engine stopped")
    }

    private companion object {
        const val ENGINE_LOG = "/data/local/tmp/appstream.log"
        // The [brackets] keep each pattern from matching the shell that runs it.
        const val OLD_TAIL = "tail.*appstrea[m].log"
        const val KILL_OLD = "pkill -f 'appstream.helper.[M]ain'"
    }
}
