package dev.silas.appstream.helper

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import java.net.NetworkInterface
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** App-side log shared by the screen and the notification receiver. */
object UiLog {
    private val buf = StringBuilder()
    @Volatile var listener: (() -> Unit)? = null
    @Synchronized fun text(): String = buf.toString()
    fun add(s: String) {
        android.util.Log.i("AppStreamSpike", s)
        synchronized(this) {
            buf.append(s).append('\n')
            if (buf.length > 200_000) buf.delete(0, buf.length - 150_000)
        }
        listener?.invoke()
    }
    fun error(label: String, e: Throwable) {
        add("$label: ${e.javaClass.simpleName}: ${e.message}")
        e.stackTrace.take(12).forEach { add("    at $it") }
        generateSequence(e.cause) { it.cause }.take(4)
            .forEach { add("  caused by ${it.javaClass.simpleName}: ${it.message}") }
    }
}

/**
 * Pairing without leaving the system's pairing dialog: Android discards the code when that dialog
 * loses its screen, but pulling down the shade does not close it. The code is therefore typed into
 * a notification, and the pairing port is looked up over mDNS.
 */
object Pairing {
    private const val CHANNEL = "pairing"
    private const val ID = 1
    const val KEY_CODE = "code"
    private const val SERVICE = "_adb-tls-pairing._tcp"

    fun isPaired(ctx: Context) =
        ctx.getSharedPreferences("spike", Context.MODE_PRIVATE).getBoolean("paired", false)

    fun showCodePrompt(ctx: Context, text: String = "Tap the arrow to enter the code from \"Pair device with pairing code\".") {
        // Mutable: the system has to add the typed reply to this intent.
        val pi = PendingIntent.getBroadcast(ctx, 0, Intent(ctx, PairingReceiver::class.java)
            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
        val action = Notification.Action.Builder(
            Icon.createWithResource(ctx, android.R.drawable.ic_menu_edit), "Enter code", pi)
            .addRemoteInput(RemoteInput.Builder(KEY_CODE).setLabel("6-digit pairing code").build())
            .build()
        // No tap action: opening the app would close the system dialog and invalidate the code.
        post(ctx, "AppStream pairing", text) { addAction(action).setOngoing(true) }
    }

    fun showResult(ctx: Context, title: String, text: String) = post(ctx, title, text) {
        setAutoCancel(true)
        setContentIntent(PendingIntent.getActivity(ctx, 1, Intent(ctx, SpikeActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE))
    }

    private fun post(ctx: Context, title: String, text: String, more: Notification.Builder.() -> Unit) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Pairing", NotificationManager.IMPORTANCE_HIGH))
        nm.notify(ID, Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(title).setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .apply(more).build())
    }

    /** Blocking. Returns true once this phone's adbd has accepted our key. */
    fun pair(ctx: Context, host: String, port: Int, code: String): Boolean {
        UiLog.add("pairing with $host:$port …")
        val ok = AdbManager.get(ctx).pair(host, port, code)
        UiLog.add(if (ok) "PAIR OK" else "PAIR returned false")
        if (ok) ctx.getSharedPreferences("spike", Context.MODE_PRIVATE).edit().putBoolean("paired", true).apply()
        return ok
    }

    /** Waits for the pairing service that THIS phone announces while its pairing dialog is open. */
    fun findPairingPort(ctx: Context, timeoutMs: Long): Pair<String, Int>? {
        val found = AtomicReference<Pair<String, Int>?>()
        val done = CountDownLatch(1)
        watch(ctx) { if (it != null) { found.set(it); done.countDown() } }.use { done.await(timeoutMs, TimeUnit.MILLISECONDS) }
        return found.get()
    }

    /** Reports address and port while the pairing dialog is open, null once it closes. */
    fun watch(ctx: Context, report: (Pair<String, Int>?) -> Unit): AutoCloseable {
        val nsd = ctx.getSystemService(NsdManager::class.java)
        val exec = Executors.newSingleThreadExecutor()
        val resolvers = HashMap<String, NsdManager.ServiceInfoCallback>()     // guarded by itself
        var current: String? = null                                          // only touched on exec
        val discovery = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) {
                val name = info.serviceName
                val cb = object : NsdManager.ServiceInfoCallback {
                    override fun onServiceUpdated(s: NsdServiceInfo) {
                        // Ignore other devices on the network that are also in pairing mode.
                        val mine = s.hostAddresses.firstOrNull { NetworkInterface.getByInetAddress(it) != null } ?: return
                        UiLog.add("found pairing service at ${mine.hostAddress}:${s.port}")
                        current = name; report(mine.hostAddress!! to s.port)
                    }
                    override fun onServiceInfoCallbackRegistrationFailed(e: Int) { UiLog.add("mDNS resolve failed: $e") }
                    override fun onServiceLost() { if (current == name) { current = null; report(null) } }
                    override fun onServiceInfoCallbackUnregistered() {}
                }
                synchronized(resolvers) { if (resolvers.containsKey(name)) return; resolvers[name] = cb }
                nsd.registerServiceInfoCallback(info, exec, cb)
            }
            override fun onServiceLost(i: NsdServiceInfo) {
                val cb = synchronized(resolvers) { resolvers.remove(i.serviceName) } ?: return
                try { nsd.unregisterServiceInfoCallback(cb) } catch (_: Exception) {}
                exec.execute { if (current == i.serviceName) { current = null; report(null) } }
            }
            override fun onStartDiscoveryFailed(t: String, e: Int) { UiLog.add("mDNS discovery failed: $e") }
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
        }
        nsd.discoverServices(SERVICE, NsdManager.PROTOCOL_DNS_SD, discovery)
        return AutoCloseable {
            try { nsd.stopServiceDiscovery(discovery) } catch (_: Exception) {}
            synchronized(resolvers) { resolvers.values.toList().also { resolvers.clear() } }
                .forEach { try { nsd.unregisterServiceInfoCallback(it) } catch (_: Exception) {} }
        }
    }
}

/** Receives the code typed into the notification. */
class PairingReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(Pairing.KEY_CODE)
            ?.filter { it.isDigit() }?.toString() ?: return
        if (code.length != 6) { Pairing.showCodePrompt(ctx, "The code has 6 digits. Try again."); return }
        val app = ctx.applicationContext
        val pending = goAsync()
        Thread {
            try {
                val target = Pairing.findPairingPort(app, 5_000)
                if (target == null) {
                    UiLog.add("no pairing service found: is the pairing dialog still open?")
                    Pairing.showCodePrompt(app, "Pairing dialog not found. Keep it open and enter the code it shows now.")
                } else if (Pairing.pair(app, target.first, target.second, code)) {
                    Pairing.showResult(app, "Paired", "Tap to go back to AppStream and start streaming.")
                } else Pairing.showCodePrompt(app, "Pairing was refused. Enter the code shown now.")
            } catch (e: Throwable) {
                UiLog.error("PAIR FAILED", e)
                Pairing.showCodePrompt(app, "Pairing failed: ${e.message}. Enter the code shown now.")
            } finally { pending.finish() }
        }.start()
    }
}
