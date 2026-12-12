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

/** Lists that downloaded and validated, plus the reason each failed category was skipped. */
internal data class NetShieldFetchOutcome(
    val lists: Map<NetShieldCategory, Set<String>>,
    val failures: Map<NetShieldCategory, String>,
)

internal object NetShieldListFetcher {
    /**
     * Downloads and validates every source independently. A provider that fails (for example one
     * that now answers HTTP 410) only keeps its own previous list, so the other categories are
     * still refreshed.
     *
     * @param sources download URL per category.
     * @param previous currently stored lists, used when a counterpart list could not be refreshed.
     * @param download fetches the raw list body or throws.
     * @param isFiltered drops entries that must never be blocked for the given category.
     */
    fun fetch(
        sources: Map<NetShieldCategory, String>,
        previous: Map<NetShieldCategory, Set<String>>,
        download: (String) -> String,
        isFiltered: (NetShieldCategory, String) -> Boolean = { _, _ -> false },
    ): NetShieldFetchOutcome {
        val lists = mutableMapOf<NetShieldCategory, Set<String>>()
        val failures = mutableMapOf<NetShieldCategory, String>()
        sources.forEach { (category, url) ->
            runCatching {
                val parsed = NetShieldDomainParser.parse(download(url))
                    .filterNot { domain -> isFiltered(category, domain) }
                    .toSet()
                check(parsed.isNotEmpty()) { "empty rule list" }
                parsed
            }.onSuccess { lists[category] = it }
                .onFailure { failures[category] = it.message ?: it.javaClass.simpleName }
        }

        // Ad lists often include a small number of analytics entries. Keep category counters
        // deterministic by assigning overlaps to ads and only the remainder to trackers.
        lists[NetShieldCategory.TRACKERS]?.let { trackers ->
            val ads = lists[NetShieldCategory.ADS] ?: previous[NetShieldCategory.ADS].orEmpty()
            lists[NetShieldCategory.TRACKERS] = trackers - ads
        }
        return NetShieldFetchOutcome(lists, failures)
    }
}
