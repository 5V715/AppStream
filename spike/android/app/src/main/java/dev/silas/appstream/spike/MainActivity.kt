package dev.silas.appstream.spike

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Phase 0 spike entry point. One button: request screen-capture consent, then hand the
 * grant token to CaptureService, which encodes and serves it. No OTP, no app-picker logic,
 * no AccessibilityService yet — this spike only measures the capture -> encode -> browser
 * path. (Single-app capture on Android 14+ is offered by the system consent dialog itself.)
 */
class MainActivity : ComponentActivity() {

    private lateinit var projectionManager: MediaProjectionManager
    private lateinit var status: TextView

    private val consent = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val svc = Intent(this, CaptureService::class.java).apply {
                putExtra(CaptureService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(CaptureService.EXTRA_RESULT_DATA, result.data)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(svc)
            else startService(svc)
            status.text = "Streaming. Open  http://${wifiIp()}:${CaptureService.PORT}/  in a browser on the same network."
        } else {
            status.text = "Consent denied."
        }
    }

    private val notifPerm = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* result ignored; FGS still starts, just without a visible notification pre-grant */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        projectionManager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        setContentView(R.layout.activity_main)
        status = findViewById(R.id.status)
        findViewById<Button>(R.id.start).setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            consent.launch(projectionManager.createScreenCaptureIntent())
        }
        findViewById<Button>(R.id.stop).setOnClickListener {
            stopService(Intent(this, CaptureService::class.java))
            status.text = "Stopped."
        }
        status.text = "Device IP: ${wifiIp()}  (open :${CaptureService.PORT} in a browser after Start)"
    }

    /** Best-effort LAN IPv4 of this device, for the URL hint. */
    private fun wifiIp(): String {
        // Try the Wi-Fi interface first, then fall back to any site-local IPv4.
        try {
            val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            val ip = wifi.connectionInfo.ipAddress
            if (ip != 0) return "%d.%d.%d.%d".format(ip and 0xff, ip shr 8 and 0xff, ip shr 16 and 0xff, ip shr 24 and 0xff)
        } catch (_: Exception) { }
        NetworkInterface.getNetworkInterfaces().toList().forEach { nif ->
            nif.inetAddresses.toList().forEach { addr ->
                if (!addr.isLoopbackAddress && addr is Inet4Address && addr.isSiteLocalAddress)
                    return addr.hostAddress ?: "0.0.0.0"
            }
        }
        return "0.0.0.0"
    }
}
