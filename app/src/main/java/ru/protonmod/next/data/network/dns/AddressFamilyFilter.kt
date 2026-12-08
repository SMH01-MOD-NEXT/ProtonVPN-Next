/*
 * Copyright (C) 2026 SMH01
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package ru.protonmod.next.data.network.dns

import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.RouteInfo
import android.os.Build
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/**
 * Drops IPv6 answers when the active network cannot route IPv6.
 *
 * OkHttp 5 enables fast fallback by default: it reorders resolved addresses so
 * that IPv6 is attempted first and races the rest, regardless of the order the
 * Dns returned. On an IPv4-only network every IPv6 attempt fails at once with
 * ENETUNREACH, and when the IPv4 attempts then fail too OkHttp reports the first
 * failure. Logs and the UI then blame an IPv6 address that could never have
 * worked, and the real IPv4 error is hidden.
 */
object AddressFamilyFilter {

    /**
     * Returns [addresses] without IPv6 entries when [ipv6Routable] is false.
     * An answer that contains only IPv6 is returned unchanged: emptying it would
     * turn a connect error into a misleading UnknownHostException.
     */
    fun filter(addresses: List<InetAddress>, ipv6Routable: Boolean): List<InetAddress> {
        if (ipv6Routable) return addresses
        val ipv4 = addresses.filter { it is Inet4Address }
        return ipv4.ifEmpty { addresses }
    }

    /** True when [linkProperties] has a usable IPv6 default route, or when it is unknown. */
    fun hasIpv6DefaultRoute(linkProperties: LinkProperties?): Boolean {
        // Unknown network state: do not filter anything.
        if (linkProperties == null) return true
        return linkProperties.routes.any { route ->
            route.isDefaultRoute &&
                route.destination.address is Inet6Address &&
                // VPNs commonly install "::/0 unreachable" to block IPv6 leaks.
                (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || route.type == RouteInfo.RTN_UNICAST)
        }
    }

    /** Checks the active network. Fails open (returns true) if it cannot be inspected. */
    fun isIpv6Routable(connectivityManager: ConnectivityManager?): Boolean {
        val cm = connectivityManager ?: return true
        return try {
            hasIpv6DefaultRoute(cm.getLinkProperties(cm.activeNetwork))
        } catch (e: RuntimeException) {
            // SecurityException on some OEM builds; never let this break DNS.
            true
        }
    }
}
