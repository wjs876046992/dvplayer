package com.dvplayer.data.privacy

import com.dvplayer.core.ItemSource
import com.dvplayer.core.MediaItem
import com.dvplayer.core.PlayRecord
import com.dvplayer.core.SourceConfig
import com.dvplayer.data.SearchAggregate
import com.dvplayer.data.SearchScopeKinds
import com.dvplayer.data.SearchScopeMember
import com.dvplayer.data.SearchScopePlan
import com.dvplayer.data.SearchScopeSelection
import com.dvplayer.data.SearchScopes
import com.dvplayer.data.VersionMode
import com.dvplayer.data.VersionPrefsStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class PrivacyRulesTest {

    private fun cfg(id: String, kind: String = "emby") =
        SourceConfig(id = id, name = id.uppercase(), kind = kind, base = "http://127.0.0.1:8096")

    @Test
    fun normalAndLiveHiddenConfigsFollowSourceOrderAndIntersection() {
        val configs = listOf(cfg("A"), cfg("B"), cfg("C"), cfg("D"), cfg("S", kind = "custom"))
        val privateIds = setOf("A", "C", "D", "orphan", "S")
        assertEquals(listOf("B"), PrivacyRules.normalConfigs(configs, privateIds).map { it.id })
        assertEquals(listOf("A", "C", "D", "S"), PrivacyRules.liveHiddenConfigs(configs, privateIds).map { it.id })
        assertTrue(PrivacyRules.supportsPrivacyKind("custom"))
        assertTrue(PrivacyRules.supportsPrivacyKind("emby"))
    }

    @Test
    fun normalMountedAndRecordFavoriteFiltersExcludePrivate() {
        assertEquals(
            listOf("N1", "N2"),
            PrivacyRules.normalMountedSourceIds(listOf("N1", "H", "N2", "N1"), setOf("H")),
        )
        val records = listOf(
            PlayRecord(itemId = "N:1", title = "N", sourceId = "N"),
            PlayRecord(itemId = "H:1", title = "H", sourceId = "H"),
        )
        assertEquals(listOf("N:1"), PrivacyRules.filterRecords(records, setOf("H")).map { it.itemId })
        val items = listOf(
            MediaItem(id = "N:1", title = "N", kind = "movie", sourceId = "N"),
            MediaItem(id = "H:1", title = "H", kind = "movie", sourceId = "H"),
        )
        assertEquals(listOf("N:1"), PrivacyRules.filterFavorites(items, setOf("H")).map { it.id })
        assertEquals(listOf("N:1"), PrivacyRules.filterMediaItems(items, setOf("H")).map { it.id })
    }

    @Test
    fun versionFilteringAllowsOnlyMatchingPrivateSessionSource() {
        val rows = listOf(
            ItemSource(itemId = "H:1", sourceId = "H", sourceName = "H"),
            ItemSource(itemId = "N:1", sourceId = "N", sourceName = "N"),
            ItemSource(itemId = "P:1", sourceId = "P", sourceName = "P"),
        )
        val privateIds = setOf("H", "P")

        assertEquals(listOf("N:1"), PrivacyRules.filterItemSources(rows, privateIds).map { it.itemId })
        assertEquals(
            listOf("H:1", "N:1"),
            PrivacyRules.filterItemSources(
                rows,
                privateIds,
                itemId = "H:42",
                privateSessionSourceId = "H",
            ).map { it.itemId },
        )
        // Session is H but the detail belongs to another source: H must not leak.
        assertEquals(
            listOf("N:1"),
            PrivacyRules.filterItemSources(
                rows,
                privateIds,
                itemId = "N:42",
                privateSessionSourceId = "H",
            ).map { it.itemId },
        )
    }

    @Test
    fun preferredSourcePrefIgnoredWhenPrivate() {
        assertNull(PrivacyRules.effectivePreferredSourceId("H", setOf("H")))
        assertEquals("N", PrivacyRules.effectivePreferredSourceId("N", setOf("H")))
        assertNull(PrivacyRules.effectivePreferredSourceId(null, setOf("H")))

        val dir: File = Files.createTempDirectory("vprefs-test").toFile()
        try {
            val prefs = VersionPrefsStore(File(dir, "version-prefs.json"))
            prefs.mode = VersionMode.PreferSource
            prefs.preferredSourceId = "H"
            val rows = listOf(
                ItemSource(itemId = "H:1", sourceId = "H", sourceName = "H"),
                ItemSource(itemId = "N:1", sourceId = "N", sourceName = "N"),
            )
            val pick = prefs.resolve(
                rows = rows,
                scope = "s",
                currentItemId = null,
                resumeItemId = null,
                privateSourceIds = setOf("H"),
            )
            assertEquals("N:1", pick.row.itemId)
            assertTrue(pick.reason != com.dvplayer.data.VersionReason.Preferred)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun mergeVisibleOrderKeepsHiddenSlotsFixed() {
        val configs = listOf(cfg("A"), cfg("B"), cfg("C"), cfg("D"))
        val merged = PrivacyRules.mergeVisibleOrder(configs, setOf("A", "C"), listOf("D", "B"))
        assertEquals(listOf("A", "D", "C", "B"), merged.map { it.id })
    }

    @Test
    fun hubMountConfigsIncludeNormalPlusUnlockedStillPrivate() {
        val configs = listOf(cfg("A"), cfg("B"), cfg("C"), cfg("D"))
        // B and C are unlocked in memory, A is locked private, D is normal.
        val mounted = PrivacyRules.hubMountConfigs(
            configs = configs,
            privateIds = setOf("A", "B", "C"),
            unlockedPrivateIds = setOf("B", "C"),
        )
        assertEquals(listOf("B", "C", "D"), mounted.map { it.id })
    }

    @Test
    fun buildNormalDiscoverPlanBranches() {
        // 1. Global All: only non-private mounted hub ids, excluding private H and unmounted N3.
        val allPlan = PrivacyRules.buildNormalDiscoverPlan(
            scope = SearchScopePlan(title = "所有媒体库", crossSource = true),
            privateIds = setOf("H"),
            mountedSourceIds = listOf("N1", "H", "N2"),
            libraryOwners = emptyMap(),
        )
        assertFalse(allPlan.localEmpty)
        assertEquals(listOf("N1", "N2"), allPlan.sources)
        assertTrue(allPlan.libraries.isEmpty())

        // 2. Global All with no non-private mounted sources: local empty (never hub call).
        val allEmpty = PrivacyRules.buildNormalDiscoverPlan(
            scope = SearchScopePlan(crossSource = true),
            privateIds = setOf("H"),
            mountedSourceIds = listOf("H"),
        )
        assertTrue(allEmpty.localEmpty)
        assertTrue(allEmpty.sources.isEmpty())
        assertTrue(allEmpty.libraries.isEmpty())

        // 3. Narrow scope pointing to hidden source collapses to local empty.
        val narrowHidden = PrivacyRules.buildNormalDiscoverPlan(
            scope = SearchScopePlan(sources = listOf("H"), crossSource = false),
            privateIds = setOf("H"),
            mountedSourceIds = listOf("N1", "H"),
        )
        assertTrue(narrowHidden.localEmpty)
        assertTrue(narrowHidden.sources.isEmpty() && narrowHidden.libraries.isEmpty())

        // 4. Aggregate mixing normal source and private-source library: only private library stripped.
        val mixedAgg = PrivacyRules.buildNormalDiscoverPlan(
            scope = SearchScopePlan(
                sources = listOf("N1"),
                libraries = listOf("libN", "libH"),
                crossSource = true,
            ),
            privateIds = setOf("H"),
            mountedSourceIds = listOf("N1"),
            libraryOwners = mapOf("libN" to "N1", "libH" to "H"),
        )
        assertFalse(mixedAgg.localEmpty)
        assertEquals(listOf("N1"), mixedAgg.sources)
        assertEquals(listOf("libN"), mixedAgg.libraries)

        // 5. Narrow unmounted normal source must not be passed to hub (avoids false "not connected").
        val narrowUnmounted = PrivacyRules.buildNormalDiscoverPlan(
            scope = SearchScopePlan(sources = listOf("unmountedN"), crossSource = false),
            privateIds = setOf("H"),
            mountedSourceIds = listOf("N1"),
        )
        assertTrue(narrowUnmounted.localEmpty)
    }

    @Test
    fun searchScopesIgnorePrivateConfiguredAndFallbackAndAggregateMembers() {
        val selection = SearchScopeSelection(kind = SearchScopeKinds.Aggregate, aggregateId = "agg1")
        val aggregates = listOf(
            SearchAggregate(
                id = "agg1",
                name = "Mix",
                members = listOf(
                    SearchScopeMember(sourceId = "H"),
                    SearchScopeMember(sourceId = "N", libraryId = "libN"),
                    SearchScopeMember(sourceId = "H", libraryId = "libH"),
                ),
            ),
        )
        val plan = SearchScopes.resolve(
            selection = selection,
            aggregates = aggregates,
            configuredSourceIds = setOf("H", "N"),
            sourceNames = mapOf("H" to "Hidden", "N" to "Normal"),
            disableCrossSource = false,
            lastSourceId = "H",
            privateSourceIds = setOf("H"),
        )
        assertEquals(listOf("libN"), plan.libraries)
        assertTrue(plan.sources.isEmpty())

        val narrowFallback = SearchScopes.resolve(
            selection = SearchScopeSelection(),
            aggregates = emptyList(),
            configuredSourceIds = setOf("H", "N"),
            sourceNames = mapOf("H" to "Hidden", "N" to "Normal"),
            disableCrossSource = true,
            lastSourceId = "H",
            privateSourceIds = setOf("H"),
        )
        assertEquals(listOf("N"), narrowFallback.sources)
        assertEquals("Normal", narrowFallback.title)
    }
}
