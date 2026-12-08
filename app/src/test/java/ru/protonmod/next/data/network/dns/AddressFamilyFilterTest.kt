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

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AddressFamilyFilterTest {

    private val v4a = InetAddress.getByName("104.21.66.243")
    private val v4b = InetAddress.getByName("172.67.210.2")
    private val v6a = InetAddress.getByName("2606:4700:3033::ac43:d202")
    private val v6b = InetAddress.getByName("2606:4700:3031::6815:42f3")

    @Test
    fun `drops IPv6 on an IPv4-only network and keeps IPv4 order`() {
        val result = AddressFamilyFilter.filter(listOf(v6a, v4a, v6b, v4b), ipv6Routable = false)
        assertEquals(listOf(v4a, v4b), result)
    }

    @Test
    fun `keeps every address when IPv6 is routable`() {
        val input = listOf(v4a, v4b, v6a, v6b)
        assertSame(input, AddressFamilyFilter.filter(input, ipv6Routable = true))
    }

    @Test
    fun `keeps an IPv6-only answer instead of returning nothing`() {
        val input = listOf(v6a, v6b)
        assertEquals(input, AddressFamilyFilter.filter(input, ipv6Routable = false))
    }

    @Test
    fun `empty answer stays empty`() {
        assertTrue(AddressFamilyFilter.filter(emptyList(), ipv6Routable = false).isEmpty())
    }

    @Test
    fun `unknown network state does not filter`() {
        assertTrue(AddressFamilyFilter.hasIpv6DefaultRoute(null))
        assertTrue(AddressFamilyFilter.isIpv6Routable(null))
    }
}
