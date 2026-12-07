package io.github.benidrissa.lectio.ai

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Process

/** What the phone can run. Read once: neither changes while the app lives. */
internal data class DeviceProfile(val is64Bit: Boolean, val totalMemoryBytes: Long) {
    /**
     * The engine's native library has no 32-bit build, and the smallest model needs about 6 GB of RAM. Phones report a little under
     * their nominal memory (a "6 GB" phone shows about 5.9 GB), hence the threshold below 6.
     */
    val localSupported: Boolean get() = is64Bit && totalMemoryBytes >= MIN_TOTAL_MEMORY_BYTES

    companion object {
        const val MIN_TOTAL_MEMORY_BYTES = 5_500_000_000L

        fun read(context: Context, processIs64Bit: () -> Boolean = { Process.is64Bit() }): DeviceProfile {
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val memory = ActivityManager.MemoryInfo()
            try {
                manager?.getMemoryInfo(memory)
            } catch (_: RuntimeException) {
                // Unknown memory counts as too little: better to say "unsupported" than to crash a load.
            }
            val has64BitAbi = Build.SUPPORTED_64_BIT_ABIS.isNotEmpty()
            // A 64-bit phone can still run this app as a 32-bit process when only 32-bit libraries were installed.
            return DeviceProfile(is64Bit = has64BitAbi && processIs64Bit(), totalMemoryBytes = memory.totalMem)
        }
    }
}

/** What the network is like right now. */
internal interface NetworkState {
    fun isOnline(): Boolean

    fun isMetered(): Boolean
}

internal class SystemNetworkState(context: Context) : NetworkState {
    private val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private fun capabilities(): NetworkCapabilities? =
        try {
            manager?.activeNetwork?.let { manager.getNetworkCapabilities(it) }
        } catch (_: RuntimeException) {
            null
        }

    override fun isOnline(): Boolean = capabilities()?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true

    // Without information, assume the costly case: the person must have agreed before a big download starts.
    override fun isMetered(): Boolean = capabilities()?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) != true
}
