package dev.silas.appstream.helper

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.NetworkInterface
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * One-time login codes. The app and the engine are separate processes that can't talk while the
 * screen is dark, so both derive the code from a secret shared at start and the current minute.
 */
object LoginCode {
    const val PERIOD_MS = 60_000L
    fun random(bytes: Int): String =
        ByteArray(bytes).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    fun counter(now: Long) = now / PERIOD_MS
    fun at(secret: String, counter: Long): String {
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(secret.toByteArray(), "HmacSHA256")) }
        val v = ByteBuffer.wrap(mac.doFinal(ByteBuffer.allocate(8).putLong(counter).array())).long
        return "%06d".format(java.util.Locale.ROOT, java.lang.Long.remainderUnsigned(v, 1_000_000L))
    }
}

/** Each code logs in once; a new login ends the previous session; repeated misses cost time. */
class LoginGate(private val secret: String) {
    sealed class Result {
        class Ok(val session: String) : Result()
        object Wrong : Result()
        class Wait(val seconds: Long) : Result()
    }
    private var session: String? = null
    private var lastUsed = Long.MIN_VALUE
    private var misses = 0
    private var blockedUntil = 0L

    @Synchronized fun login(code: String, now: Long = System.currentTimeMillis()): Result {
        if (now < blockedUntil) return Result.Wait((blockedUntil - now) / 1000 + 1)
        val c = LoginCode.counter(now)
        // The previous minute is accepted too: a code may roll over while it is being typed.
        val hit = listOf(c, c - 1).firstOrNull { it > lastUsed && same(LoginCode.at(secret, it), code) }
        if (hit == null) {
            misses++
            if (misses >= 5) blockedUntil = now + 30_000L * (1L shl minOf(misses - 5, 3))   // 30 s … 4 min
            return Result.Wrong
        }
        misses = 0; lastUsed = hit
        return Result.Ok(LoginCode.random(32).also { session = it })
    }
    @Synchronized fun valid(cookie: String?): Boolean = session?.let { cookie != null && same(it, cookie) } ?: false
    private fun same(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())
}

object Lan {
    /** Addresses a browser on the same network can open. */
    fun hosts(): List<String> {
        val v4 = ArrayList<String>(); val v6 = ArrayList<String>()
        try {
            for (nif in NetworkInterface.getNetworkInterfaces()) {
                if (!nif.isUp || nif.isLoopback || nif.isPointToPoint) continue
                if (Regex("rmnet|ccmni|dummy|v4-|clat|pdp").containsMatchIn(nif.name)) continue
                for (a in nif.inetAddresses) when {
                    a.isLinkLocalAddress || a.isLoopbackAddress -> {}
                    // 192.0.0.x is the phone's internal IPv4-over-IPv6 address, unreachable from outside.
                    a is Inet4Address -> if (!a.hostAddress!!.startsWith("192.0.0.")) v4.add(a.hostAddress!!)
                    a is Inet6Address -> v6.add("[" + a.hostAddress!!.substringBefore('%') + "]")
                }
            }
        } catch (_: Exception) {}
        return v4.ifEmpty { v6.take(2) }
    }
}
