package dev.silas.appstream.helper

import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.os.Process

/**
 * The system context from ActivityThread reports package "android" (uid 1000), but we run as
 * the shell uid (2000). DisplayManagerService rejects createVirtualDisplay when the caller's
 * package doesn't belong to its uid ("packageName must match the owner uid"). So we present
 * "com.android.shell", which IS owned by uid 2000. Same trick scrcpy uses.
 */
class FakeContext(base: Context) : ContextWrapper(base) {
    override fun getPackageName(): String = SHELL_PACKAGE
    override fun getOpPackageName(): String = SHELL_PACKAGE

    // VirtualDeviceInternal does `context.getApplicationContext().getAttributionSource()`.
    // Return ourselves so that resolves to the shell package, not the base "android" context.
    override fun getApplicationContext(): Context = this

    override fun getAttributionSource(): AttributionSource {
        // API 31+: some framework calls read the package from here instead of getOpPackageName.
        return AttributionSource.Builder(Process.myUid())
            .setPackageName(SHELL_PACKAGE)
            .build()
    }

    companion object {
        const val SHELL_PACKAGE = "com.android.shell"
        init { require(Build.VERSION.SDK_INT >= 31) }
    }
}
