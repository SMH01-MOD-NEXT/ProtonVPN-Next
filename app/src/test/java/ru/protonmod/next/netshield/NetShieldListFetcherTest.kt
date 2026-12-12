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

package ru.protonmod.next.netshield

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetShieldListFetcherTest {
    private val sources = mapOf(
        NetShieldCategory.MALWARE to "https://lists.test/malware",
        NetShieldCategory.ADS to "https://lists.test/ads",
        NetShieldCategory.TRACKERS to "https://lists.test/trackers",
        NetShieldCategory.ADULT to "https://lists.test/adult",
    )

    private val bodies = mapOf(
        "https://lists.test/malware" to "0.0.0.0 evil.example",
        "https://lists.test/ads" to "0.0.0.0 ads.example\n0.0.0.0 shared.example",
        "https://lists.test/trackers" to "||track.example^\n||shared.example^",
        "https://lists.test/adult" to "adult.example",
    )

    @Test
    fun `a gone source does not block the other categories`() {
        val outcome = NetShieldListFetcher.fetch(sources, previous = emptyMap(), download = { url ->
            check(url != "https://lists.test/malware") { "HTTP 410" }
            bodies.getValue(url)
        })

        assertEquals(mapOf(NetShieldCategory.MALWARE to "HTTP 410"), outcome.failures)
        assertFalse(NetShieldCategory.MALWARE in outcome.lists)
        assertEquals(setOf("ads.example", "shared.example"), outcome.lists[NetShieldCategory.ADS])
        assertEquals(setOf("track.example"), outcome.lists[NetShieldCategory.TRACKERS])
        assertEquals(setOf("adult.example"), outcome.lists[NetShieldCategory.ADULT])
    }

    @Test
    fun `an empty list is rejected for its category only`() {
        val outcome = NetShieldListFetcher.fetch(sources, previous = emptyMap(), download = { url ->
            if (url == "https://lists.test/adult") "<html>gone</html>" else bodies.getValue(url)
        })

        assertEquals(setOf(NetShieldCategory.ADULT), outcome.failures.keys)
        assertEquals(3, outcome.lists.size)
    }

    @Test
    fun `trackers overlap is removed against the stored ads list when ads fail`() {
        val previous = mapOf(NetShieldCategory.ADS to setOf("shared.example"))
        val outcome = NetShieldListFetcher.fetch(sources, previous, download = { url ->
            check(url != "https://lists.test/ads") { "HTTP 503" }
            bodies.getValue(url)
        })

        assertEquals(setOf("track.example"), outcome.lists[NetShieldCategory.TRACKERS])
        assertTrue(NetShieldCategory.ADS in outcome.failures)
    }

    @Test
    fun `filtered domains are dropped before validation`() {
        val outcome = NetShieldListFetcher.fetch(
            mapOf(NetShieldCategory.ADS to "https://lists.test/ads"),
            previous = emptyMap(),
            download = { "0.0.0.0 googleapis.com" },
            isFiltered = { _, domain -> LocalNetShield.blocksProtectedDomain(domain) },
        )

        assertTrue(outcome.lists.isEmpty())
        assertEquals(setOf(NetShieldCategory.ADS), outcome.failures.keys)
    }
}
