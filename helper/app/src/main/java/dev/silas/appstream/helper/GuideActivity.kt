package dev.silas.appstream.helper

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Walks through pairing and moves on by itself: it watches the phone's settings and listens for the
 * pairing dialog over mDNS. Made to sit in split screen next to Settings, so each step fits half a
 * screen, and the code is typed on a built-in keypad because a keyboard would cover the dialog.
 */
class GuideActivity : Activity() {
    private enum class Step { DEVELOPER, WIFI, OPEN, CODE, DONE }

    private lateinit var box: LinearLayout
    private lateinit var head: TextView
    private val ui = Handler(Looper.getMainLooper())
    private var step: Step? = null
    private var watch: AutoCloseable? = null
    @Volatile private var found: Pair<String, Int>? = null
    private var typed = ""
    private var busy = false
    private var message = ""
    private var manualPort = false
    private var developerConfirmed = false
    private var wifiConfirmed = false
    private var codeView: TextView? = null
    private var messageView: TextView? = null
    private val poll = object : Runnable { override fun run() { update(); ui.postDelayed(this, 700) } }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(st: Bundle?) {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        super.onCreate(st)
        // Start over even if the app was paired before: whoever opens the guide wants to pair.
        head = text("", 13f).apply { alpha = .7f; setPadding(0, dp(6), 0, 0) }
        box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(16), 0, dp(16), dp(12))
            addView(head); addView(box, MATCH_PARENT, WRAP_CONTENT)
        }
        setContentView(ScrollView(this).apply {
            addView(page)
            setOnApplyWindowInsetsListener { v, insets ->
                val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                v.setPadding(i.left, i.top, i.right, i.bottom); WindowInsets.CONSUMED
            }
        })
        val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        window.insetsController?.setSystemBarsAppearance(if (night) 0 else APPEARANCE_LIGHT_STATUS_BARS, APPEARANCE_LIGHT_STATUS_BARS)
    }

    override fun onStart() {
        super.onStart()
        watch = Pairing.watch(applicationContext) { found = it; ui.post { update() } }
        ui.post(poll)
    }
    override fun onStop() { ui.removeCallbacks(poll); watch?.close(); watch = null; found = null; super.onStop() }

    // Split screen changes the window size; rebuild the step for the new height, keep the state.
    override fun onConfigurationChanged(c: Configuration) { super.onConfigurationChanged(c); draw() }
    override fun onMultiWindowModeChanged(on: Boolean, c: Configuration) { super.onMultiWindowModeChanged(on, c); draw() }

    private fun update() {
        val now = when {
            step == Step.DONE -> Step.DONE
            found != null || busy || manualPort -> Step.CODE      // a pairing dialog is open: the rest must be fine
            // Android 17 tells every app this is off, so 0 only means "unknown" there: the person can confirm it.
            !developerConfirmed && Settings.Global.getInt(contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 0 -> Step.DEVELOPER
            !wifiConfirmed && !onWifi() -> Step.WIFI
            else -> Step.OPEN
        }
        if (now != step) {
            if (now == Step.CODE) typed = ""
            if (step == Step.CODE && now == Step.OPEN && message.isEmpty()) message = "The pairing dialog was closed. Open it again to get a new code."
            else if (now == Step.CODE) message = ""
            step = now; draw()
        }
    }

    private fun onWifi(): Boolean {
        val cm = getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        return cm.allNetworks.any { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
    }

    // ---- the steps ----

    private fun draw() {
        val s = step ?: return
        box.removeAllViews(); codeView = null; messageView = null
        head.text = if (s == Step.DONE) "AppStream setup" else "AppStream setup  ·  step ${s.ordinal + 1} of 4"
        when (s) {
            Step.DEVELOPER -> {
                title("Turn on Developer options")
                if (Build.VERSION.SDK_INT >= 37) body("Android doesn't let apps check this any more, so please tell me.")
                button("They're already on, continue") { developerConfirmed = true; update() }
                body("If they're off: open “About phone” and tap ${name("build_number", "Build number")} seven times. Android may ask for your PIN. Then come back here and continue.")
                picture("About phone", listOf(Row(name("build_number", "Build number"), "tap 7 times", badge = "1")))
                button("Open About phone") { open(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)) }
            }
            Step.WIFI -> {
                title("Connect to Wi-Fi")
                body("Wireless debugging only works on Wi-Fi. Your phone and the computer with the browser need to be on the same network.")
                button("Open Wi-Fi settings") { open(Intent(Settings.ACTION_WIFI_SETTINGS)) }
                link("I'm on Wi-Fi, continue") { wifiConfirmed = true; update() }
            }
            Step.OPEN -> {
                title("Show the pairing code")
                if (!isInMultiWindowMode) button("Open ${name("adb_wireless_settings", "Wireless debugging")} next to this app") { openWirelessDebugging() }
                note()
                body("In Settings: 1 turn the switch on, 2 scroll down and tap “${name("adb_pair_method_code_title", "Pair device with pairing code")}” (not the QR code). I'll notice when the code appears.")
                picture(name("adb_wireless_settings", "Wireless debugging"), listOf(
                    Row(name("adb_wireless_settings", "Wireless debugging"), null, badge = "1", switch = true),
                    Row(name("adb_wireless_ip_addr_preference_title", "IP address & Port"), "192.168.1.20:", port = "37215", portNote = "connect port: found automatically"),
                    Row(name("adb_pair_method_code_title", "Pair device with pairing code"), null, badge = "2")))
                if (isInMultiWindowMode) button("Open it again") { openWirelessDebugging() }
                else {
                    heading("No split screen?")
                    body("Open Settings yourself, then the Recents screen. Tap the AppStream icon above its preview, choose “Split screen”, and pick Settings for the other half. The pairing dialog must stay visible: Android throws the code away when you leave it.")
                    button("Use a notification instead") { startNotification() }
                }
                link("Type the port myself") { manualPort = true; update() }
                if (developerConfirmed) link("Developer options are off after all") { developerConfirmed = false; message = ""; update() }
            }
            Step.CODE -> code()
            Step.DONE -> {
                title("Paired")
                body("That's done for good, unless you uninstall AppStream or remove it from the paired devices. Leave Wireless debugging on while you stream.")
                button("Continue") { startActivity(Intent(this, SpikeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)); finish() }
            }
        }
    }

    private fun code() {
        title("Type the 6-digit code")
        val roomy = !isInMultiWindowMode
        var port: EditText? = null
        if (found == null && manualPort) {
            body("The pairing port is the number after the colon in the pairing dialog, not the one on the page behind it.")
            port = EditText(this).apply { hint = "Pairing port"; inputType = InputType.TYPE_CLASS_NUMBER; isSingleLine = true }
            box.addView(port, MATCH_PARENT, WRAP_CONTENT)
        }
        codeView = text("", 30f).apply { typeface = Typeface.MONOSPACE; gravity = Gravity.CENTER; setPadding(0, dp(2), 0, dp(2)) }
        box.addView(codeView, MATCH_PARENT, WRAP_CONTENT)
        note()
        fun press(k: String) {
            if (busy) return
            when (k) { "⌫" -> typed = typed.dropLast(1); "" -> return; else -> if (typed.length < 6) typed += k }
            showTyped()
            if (typed.length == 6) {
                val target = found ?: port?.text?.toString()?.toIntOrNull()?.let { "127.0.0.1" to it }
                if (target == null) say("Enter the pairing port first.") else pair(target, typed)
            }
        }
        for (keys in listOf("123", "456", "789", " 0⌫")) box.addView(LinearLayout(this).apply {
            for (c in keys) {
                val k = c.toString().trim()
                addView(Button(context).apply {
                    text = k; textSize = 20f; minHeight = 0; minimumHeight = 0
                    if (k == "⌫") contentDescription = "Delete"
                    if (k.isEmpty()) visibility = View.INVISIBLE
                    setOnClickListener { press(k) }
                }, LinearLayout.LayoutParams(0, dp(if (roomy) 56 else 46), 1f))
            }
        }, MATCH_PARENT, WRAP_CONTENT)
        showTyped()
        picture(name("adb_pairing_device_dialog_title", "Pair with device"), listOf(
            Row(name("adb_pairing_device_dialog_pairing_code_label", "Wi‑Fi pairing code"), null, big = "123456", badge = "3"),
            Row(name("adb_wireless_ip_addr_preference_title", "IP address & Port"), "192.168.1.20:", port = "41873",
                portNote = if (found != null) "pairing port: found automatically" else "pairing port: type this one")))
    }

    private fun showTyped() { codeView?.text = typed.padEnd(6, '·').let { it.take(3) + " " + it.drop(3) }; codeView?.contentDescription = "Code: $typed" }

    private fun pair(target: Pair<String, Int>, code: String) {
        busy = true; say("Pairing …")
        Thread {
            var problem = "That code wasn't accepted. Check it and type it again."
            val ok = try { Pairing.pair(applicationContext, target.first, target.second, code) }
                catch (e: Throwable) { UiLog.error("PAIR FAILED", e); problem = "Pairing failed. Tap “${name("adb_pair_method_code_title", "Pair device with pairing code")}” again for a new code."; false }
            ui.post {
                busy = false; typed = ""
                if (ok) { message = ""; manualPort = false; step = Step.DONE; draw() }
                else { showTyped(); say(problem) }
            }
        }.start()
    }

    // ---- opening Settings ----

    private fun openWirelessDebugging() {
        message = ""
        // What a long press on the "Wireless debugging" quick tile opens: straight to that page. The
        // tile was renamed in Android 17.
        val tile = listOf("AdbWirelessDebuggingDevelopmentTile", "DevelopmentTiles\$WirelessDebugging")
            .map { ComponentName("com.android.settings", "com.android.settings.development.qstile.$it") }
            .firstOrNull { try { packageManager.getServiceInfo(it, PackageManager.MATCH_DISABLED_COMPONENTS); true } catch (_: PackageManager.NameNotFoundException) { false } }
        val key = "toggle_adb_wireless"   // otherwise: Developer options, scrolled to the entry
        val list = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).putExtra(":settings:fragment_args_key", key)
            .putExtra(":settings:show_fragment_args", Bundle().apply { putString(":settings:fragment_args_key", key) })
        val direct = tile?.let { Intent("android.service.quicksettings.action.QS_TILE_PREFERENCES").setPackage("com.android.settings").putExtra(Intent.EXTRA_COMPONENT_NAME, it) }
        if ((direct == null || !tryOpen(direct)) && !tryOpen(list)) say("I couldn't open the settings. Open Developer options yourself.")
    }

    private fun tryOpen(i: Intent): Boolean = try {
        startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)); true
    } catch (e: Exception) { UiLog.add("could not open ${i.action}: ${e.message}"); false }

    private fun open(i: Intent) { try { startActivity(i) } catch (e: Exception) { say("I couldn't open that page: ${e.message}") } }

    private fun startNotification() {
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        else { Pairing.showCodePrompt(this); openWirelessDebugging() }
    }
    override fun onRequestPermissionsResult(rc: Int, p: Array<out String>, r: IntArray) {
        if (r.firstOrNull() == PackageManager.PERMISSION_GRANTED) startNotification() else say("Notifications are blocked for AppStream.")
    }

    /** The label as this phone's own Settings app shows it, in its language. */
    private fun name(res: String, fallback: String): String = try {
        val r = createPackageContext("com.android.settings", 0).resources
        val id = r.getIdentifier(res, "string", "com.android.settings")
        if (id == 0) fallback else r.getText(id).toString().trim().ifEmpty { fallback }
    } catch (_: Exception) { fallback }

    // ---- views ----

    private val strong by lazy { obtainStyledAttributes(intArrayOf(android.R.attr.textColorPrimary)).run { getColorStateList(0).also { recycle() } } }

    private fun text(t: String, size: Float) = TextView(this).apply { text = t; textSize = size; setTextColor(strong) }
    private fun title(t: String) { box.addView(text(t, 20f).apply { typeface = Typeface.DEFAULT_BOLD; setPadding(0, 0, 0, dp(4)) }) }
    private fun heading(t: String) { box.addView(text(t, 15f).apply { typeface = Typeface.DEFAULT_BOLD; setPadding(0, dp(12), 0, 0) }) }
    private fun body(t: String) { box.addView(text(t, 14f).apply { setPadding(0, dp(2), 0, dp(4)) }) }
    private fun button(t: String, click: () -> Unit) { box.addView(Button(this).apply { text = t; isAllCaps = false; setOnClickListener { click() } }, MATCH_PARENT, WRAP_CONTENT) }
    private fun link(t: String, click: () -> Unit) {
        box.addView(Button(this, null, android.R.attr.borderlessButtonStyle).apply { text = t; isAllCaps = false; setOnClickListener { click() } }, WRAP_CONTENT, WRAP_CONTENT)
    }
    private fun note() {
        messageView = text(message, 14f).apply { setTextColor(ACCENT); typeface = Typeface.DEFAULT_BOLD; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        messageView!!.visibility = if (message.isEmpty()) View.GONE else View.VISIBLE
        box.addView(messageView, MATCH_PARENT, WRAP_CONTENT)
    }
    private fun say(t: String) { message = t; messageView?.text = t; messageView?.visibility = View.VISIBLE }

    private class Row(val title: String, val sub: String?, val badge: String? = null, val switch: Boolean = false,
                      val port: String? = null, val portNote: String = "", val big: String? = null)

    /** A small drawing of the Settings page, with the things to tap or read marked. */
    private fun picture(heading: String, rows: List<Row>) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(10), dp(6), dp(10), dp(8))
            background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(0x18808080); setStroke(dp(1), 0x60808080) }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS   // the text above says it all
        }
        card.addView(text("Example: $heading", 12f).apply { alpha = .7f })
        for (r in rows) {
            val mark = GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setStroke(dp(2), ACCENT); setColor(0x22F97316) }
            val line = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(4), dp(8), dp(4)); if (r.badge != null) background = mark }
            val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(text(r.title, 14f)) }
            r.big?.let { texts.addView(text(it, 24f).apply { typeface = Typeface.DEFAULT_BOLD }) }
            if (r.port != null) {
                texts.addView(LinearLayout(this).apply {
                    addView(text(r.sub.orEmpty(), 13f))
                    addView(text(r.port, 13f).apply { typeface = Typeface.DEFAULT_BOLD; paint.isUnderlineText = true; setTextColor(ACCENT) })
                })
                texts.addView(text("↑ ${r.portNote}", 12f).apply { setTextColor(ACCENT) })
            } else r.sub?.let { texts.addView(text(it, 13f).apply { alpha = .7f }) }
            line.addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            if (r.switch) line.addView(View(this).apply { background = GradientDrawable().apply { cornerRadius = dp(9).toFloat(); setColor(0xFF22C55E.toInt()) } }, LinearLayout.LayoutParams(dp(34), dp(18)).apply { marginEnd = dp(8) })
            r.badge?.let {
                line.addView(text(it, 13f).apply {
                    gravity = Gravity.CENTER; setTextColor(Color.BLACK); typeface = Typeface.DEFAULT_BOLD
                    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(ACCENT) }
                }, LinearLayout.LayoutParams(dp(24), dp(24)))
            }
            card.addView(line, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4) })
        }
        box.addView(card, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6); bottomMargin = dp(6) })
    }

    private companion object { const val ACCENT = 0xFFF97316.toInt() }
}
