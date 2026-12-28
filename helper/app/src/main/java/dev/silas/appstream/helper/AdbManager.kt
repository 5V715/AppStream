package dev.silas.appstream.helper

import android.content.Context
import android.os.Build
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import java.security.PrivateKey
import java.security.cert.Certificate

/**
 * libadb-android connection manager backed by our persisted key/cert. One instance per process.
 */
class AdbManager private constructor(ctx: Context) : AbsAdbConnectionManager() {
    private val key = AdbKey(ctx.applicationContext)

    init {
        api = Build.VERSION.SDK_INT
    }

    override fun getPrivateKey(): PrivateKey = key.privateKey
    override fun getCertificate(): Certificate = key.certificate
    override fun getDeviceName(): String = "AppStream"

    companion object {
        /**
         * A new connection manager, dropping the old one. Android cuts this app's network while the
         * screen is dark, which can leave the old connection hanging with its locks held.
         */
        fun fresh(ctx: Context): AdbManager = synchronized(this) {
            instance?.let { old -> Thread { try { old.close() } catch (_: Exception) {} }.apply { isDaemon = true }.start() }
            AdbManager(ctx).also { instance = it }
        }

        @Volatile private var instance: AdbManager? = null
        fun get(ctx: Context): AdbManager =
            instance ?: synchronized(this) { instance ?: AdbManager(ctx).also { instance = it } }
    }
}
