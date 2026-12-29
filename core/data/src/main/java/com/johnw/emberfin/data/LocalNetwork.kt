package com.johnw.emberfin.data

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import java.net.ConnectException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/**
 * Android 17's local network permission: without it, connections to the home network fail (TCP
 * times out, UDP is refused), while servers on the internet still work. Nothing in the failure says
 * why, so the app has to check the permission itself.
 */
object LocalNetwork {
    /** `Manifest.permission.ACCESS_LOCAL_NETWORK`, which older SDK levels don't have. */
    const val PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"
    private const val FIRST_SDK = 37

    /** True when this Android version wants the permission and the user hasn't granted it. */
    fun isMissing(context: Context): Boolean = isMissing(Build.VERSION.SDK_INT) {
        ContextCompat.checkSelfPermission(context, PERMISSION) == PackageManager.PERMISSION_GRANTED
    }

    internal fun isMissing(sdk: Int, granted: () -> Boolean): Boolean = sdk >= FIRST_SDK && !granted()

    /** Whether [host] is on the home network. Looks names up, so call it off the main thread. */
    fun isLocal(host: String, resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() }): Boolean {
        val h = host.trim('[', ']').trimEnd('.').lowercase()
        if (h == "localhost" || h.isEmpty()) return false
        val isName = ':' !in h
        if (isName && ('.' !in h || LOCAL_SUFFIXES.any { h.endsWith(it) })) return true
        return runCatching { resolve(h) }.getOrDefault(emptyList()).any(::isLocal)
    }

    fun isLocal(address: InetAddress): Boolean {
        if (address.isLoopbackAddress) return false
        if (address.isSiteLocalAddress || address.isLinkLocalAddress) return true
        val b = address.address
        return when (address) {
            is Inet4Address -> b[0] == 100.toByte() && (b[1].toInt() and 0xC0) == 64 // 100.64.0.0/10
            is Inet6Address -> (b[0].toInt() and 0xFE) == 0xFC // fc00::/7
            else -> false
        }
    }

    private val LOCAL_SUFFIXES = listOf(".local", ".lan", ".home", ".home.arpa", ".internal", ".localdomain")
}

/** A connection to the home network failed while the app isn't allowed to use it. A ConnectException, so it still counts as unreachable. */
class LocalNetworkNotAllowedException(cause: Throwable) : ConnectException("Local network access isn't allowed") {
    init { initCause(cause) }
}
