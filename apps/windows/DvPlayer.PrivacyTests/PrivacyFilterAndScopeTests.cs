using DvPlayer.Services;
using Xunit;

namespace DvPlayer.PrivacyTests;

public class PrivacyFilterAndScopeTests
{
    internal static SourceConfig Source(string id, string kind = "emby", string baseUri = "http://h", string user = "u") =>
        new(id, "Name-" + id, kind, baseUri, user, "pass");

    internal static MediaLibraryDto Library(string id, string sourceId) =>
        new(id, "Lib-" + id, sourceId, null, "movies");

    internal static PlayRecordDto Record(string itemId, string sourceId) =>
        new(itemId, "Title-" + itemId, sourceId, null, null, null, null, null, null, null, 10, 100, 1);

    private static Dictionary<string, PrivacySourceRecord> MapOf(params string[] ids) =>
        ids.ToDictionary(id => id, _ => PrivacyPasswordHasher.Passwordless(), StringComparer.Ordinal);

    [Fact]
    public void NormalSources_And_LiveHiddenConfigs_UsePrivacyIds()
    {
        var configs = new List<SourceConfig> { Source("n1"), Source("h"), Source("n2"), Source("h2") };
        var privacy = MapOf("h", "h2", "orphan");

        var normal = PrivacySourceRules.NormalSources(configs, privacy);
        Assert.Equal(new[] { "n1", "n2" }, normal.Select(s => s.Id));

        // Intersection follows config order, ignores orphan keys.
        var hidden = PrivacySourceRules.LiveHiddenConfigs(configs, privacy);
        Assert.Equal(new[] { "h", "h2" }, hidden.Select(s => s.Id));

        Assert.Empty(PrivacySourceRules.LiveHiddenConfigs(configs, MapOf("gone")));
    }

    [Fact]
    public void CustomSource_IsFilteredByIdIfRecordExists()
    {
        var configs = new List<SourceConfig> { Source("c", "custom"), Source("n") };
        var privacy = MapOf("c");
        Assert.Equal(new[] { "n" }, PrivacySourceRules.NormalSources(configs, privacy).Select(s => s.Id));
    }

    [Fact]
    public void Libraries_Records_And_GenericItems_FilterPrivateSourceIds()
    {
        var privacy = MapOf("h");
        var libs = new[] { Library("l1", "n1"), Library("lh", "h"), Library("l2", "n2") };
        Assert.Equal(new[] { "l1", "l2" },
            PrivacySourceRules.FilterLibraries(libs, privacy).Select(l => l.Id));

        var records = new[] { Record("h:x", "h"), Record("n1:x", "n1") };
        Assert.Equal(new[] { "n1:x" },
            PrivacySourceRules.FilterRecords(records, privacy).Select(r => r.ItemId));

        var tuples = new[] { ("t1", "h"), ("t2", "n2") };
        Assert.Single(PrivacySourceRules.FilterByNormalSource(tuples, t => t.Item2, privacy));
    }

    [Fact]
    public void FilterVersions_NormalExcludesAllPrivate_PrivateSessionKeepsOnlyOwnSource()
    {
        var privacy = MapOf("h", "h2");
        var rows = new[]
        {
            new ItemSourceDto("n1:1", "n1", "N1", null, 0),
            new ItemSourceDto("h:1", "h", "H", null, 0),
            new ItemSourceDto("h2:1", "h2", "H2", null, 0),
        };

        // Ordinary detail without session id: all private versions excluded.
        Assert.Equal(new[] { "n1" },
            PrivacySourceRules.FilterVersions(rows, "n1:1", privacy).Select(r => r.SourceId));
        Assert.Equal(new[] { "n1" },
            PrivacySourceRules.FilterVersions(rows, "h:1", privacy).Select(r => r.SourceId));

        // Private session for H on H's own item: H's versions kept, H2 still excluded.
        Assert.Equal(new[] { "n1", "h" },
            PrivacySourceRules.FilterVersions(rows, "h:1", privacy, "h").Select(r => r.SourceId));

        // Session id H cannot smuggle H versions into another source's item.
        Assert.Equal(new[] { "n1" },
            PrivacySourceRules.FilterVersions(rows, "n1:1", privacy, "h").Select(r => r.SourceId));
    }

    [Fact]
    public void DiscoverPlan_GlobalAll_UsesMountedNonPrivateSourcesAndLibraries()
    {
        var configs = new[] { Source("n1"), Source("n2"), Source("h"), Source("nUnmounted") };
        var privacy = MapOf("h");
        var mounted = new[] { "n1", "h" }; // n2 configured but not mounted in hub
        var libs = new[]
        {
            Library("l1", "n1"), Library("lh", "h"), Library("l2", "n2"), Library("cloud1", "pCloud"),
        };
        var nonPrivateCloudConfig = new[] { Source("pCloud", "quark") };

        var plan = PrivacySourceRules.BuildNormalDiscoverPlan(
            isGlobalAllScope: true,
            scopeSources: Array.Empty<string>(),
            scopeLibraries: Array.Empty<string>(),
            mountedHubSourceIds: mounted.Concat(new[] { "pCloud" }).ToArray(),
            allConfigs: configs.Concat(nonPrivateCloudConfig).ToArray(),
            hubLibraries: libs,
            privacy: privacy);

        Assert.False(plan.LocalEmpty);
        Assert.Equal(new[] { "n1", "pCloud" }, plan.Sources);
        Assert.Equal(new[] { "l1", "l2", "cloud1" }, plan.Libraries);
    }

    [Fact]
    public void DiscoverPlan_NoNormalMountedOrCollapsedScope_ReturnsLocalEmptyNeverBothEmptyToHub()
    {
        var configs = new[] { Source("h"), Source("nUnmounted") };
        var privacy = MapOf("h");

        // Global All with zero non-private mounted sources (libraries also belong to H).
        var zeroNormal = PrivacySourceRules.BuildNormalDiscoverPlan(
            true, Array.Empty<string>(), Array.Empty<string>(),
            new[] { "h" }, configs, new[] { Library("lh", "h") }, privacy);
        Assert.True(zeroNormal.LocalEmpty);
        Assert.Empty(zeroNormal.Sources);
        Assert.Empty(zeroNormal.Libraries);

        // Narrow custom scope whose sources and libraries all belonged to H collapses to local empty.
        var collapsed = PrivacySourceRules.BuildNormalDiscoverPlan(
            false, new[] { "h" }, new[] { "lh" },
            new[] { "h", "nUnmounted" }, configs, new[] { Library("lh", "h") }, privacy);
        Assert.True(collapsed.LocalEmpty);

        // Narrow scope with a valid non-private library and one private library drops only H's library.
        var narrowed = PrivacySourceRules.BuildNormalDiscoverPlan(
            false, Array.Empty<string>(), new[] { "lh", "ln" },
            new[] { "h" }, configs, new[] { Library("lh", "h"), Library("ln", "nUnmounted") }, privacy);
        Assert.False(narrowed.LocalEmpty);
        Assert.Equal(new[] { "ln" }, narrowed.Libraries);

        // Narrow scope must not pass an unmounted source id into sources (avoids hub missing-source error).
        var unmountedSource = PrivacySourceRules.BuildNormalDiscoverPlan(
            false, new[] { "nUnmounted" }, Array.Empty<string>(),
            new[] { "h" }, configs, Array.Empty<MediaLibraryDto>(), privacy);
        Assert.True(unmountedSource.LocalEmpty);
    }

    [Fact]
    public void MergeVisibleOrder_KeepsPrivateSlotsFixedWithoutDroppingItems()
    {
        var all = new[] { Source("a"), Source("h"), Source("b"), Source("c") };
        var merged = PrivacySourceRules.MergeVisibleOrder(all, new[] { "c", "a", "b" }, MapOf("h"));
        Assert.Equal(new[] { "c", "h", "a", "b" }, merged.Select(s => s.Id));

        // Missing/unknown ids never duplicate or drop non-private configs.
        var partial = PrivacySourceRules.MergeVisibleOrder(all, new[] { "c", "ghost" }, MapOf("h"));
        Assert.Equal(4, partial.Count);
        Assert.Equal(1, partial.Count(s => s.Id == "h"));
    }

    [Fact]
    public void RemovedIdsDiff_OnlyCleansAuthoritativeRemovedKeys()
    {
        var current = new Dictionary<string, PrivacySourceRecord>
        {
            ["A"] = PrivacyPasswordHasher.Passwordless(),
            ["B"] = PrivacyPasswordHasher.Passwordless(),
            ["orphan"] = PrivacyPasswordHasher.Passwordless(),
        };
        // Simulate sync replacement removing A only; orphan keys untouched.
        var removed = PrivacySourceRules.RemovedSourceIds(new[] { "A", "B" }, new[] { "B", "C" });
        Assert.Equal(new[] { "A" }, removed);
        var cleaned = PrivacySourceRules.RemovePrivacyKeys(current, removed);
        Assert.False(cleaned.ContainsKey("A"));
        Assert.True(cleaned.ContainsKey("B"));
        Assert.True(cleaned.ContainsKey("orphan"));

        // Simulate reorder commit or same-id upsert RemoveAll (A stays in next ids): nothing removed.
        var reorderRemoved = PrivacySourceRules.RemovedSourceIds(new[] { "A", "B" }, new[] { "B", "A" });
        Assert.Empty(reorderRemoved);
        var afterReorder = PrivacySourceRules.RemovePrivacyKeys(current, reorderRemoved);
        Assert.Equal(3, afterReorder.Count);
    }
}
