using DvPlayer.Services;
using Xunit;
using static DvPlayer.PrivacyTests.PrivacyFilterAndScopeTests;

namespace DvPlayer.PrivacyTests;

public class PrivacySessionAndSavePlanTests
{
    private static Dictionary<string, PrivacySourceRecord> MapOf(params string[] ids) =>
        ids.ToDictionary(id => id, _ => PrivacyPasswordHasher.Passwordless(), StringComparer.Ordinal);

    [Fact]
    public void BackStackTrimCount_IsCurrentMinusBaseline_ClampedAtZero()
    {
        Assert.Equal(0, PrivacySourceRules.BackStackEntriesToRemove(1, 1));
        Assert.Equal(2, PrivacySourceRules.BackStackEntriesToRemove(3, 1));
        Assert.Equal(0, PrivacySourceRules.BackStackEntriesToRemove(0, 1));
        Assert.Equal(0, PrivacySourceRules.BackStackEntriesToRemove(2, 2));
    }

    [Fact]
    public void ResolveLibrariesScope_OnlyUsesPrivateScopeWhenLiveSessionMatches()
    {
        // Live session matches page override -> private scope active.
        Assert.Equal(("h", true), PrivacySourceRules.ResolveLibrariesScope("h", "h", "all"));
        // Session ended (MainWindow.privateScopeId null): KeepAlive page falls back to normal LastSourceId.
        Assert.Equal(("n1", false), PrivacySourceRules.ResolveLibrariesScope("h", null, "n1"));
        Assert.Equal(("all", false), PrivacySourceRules.ResolveLibrariesScope("h", "other", "all"));
        // Normal page (no override): never private session even if MainWindow has one (defensive).
        Assert.Equal(("n1", false), PrivacySourceRules.ResolveLibrariesScope(null, "h", "n1"));
    }

    [Fact]
    public void CanEnterMountedSource_RequiresOkOrOfflineIndexWithLibraries()
    {
        Assert.True(PrivacySourceRules.CanEnterMountedSource(true, false, false));
        Assert.True(PrivacySourceRules.CanEnterMountedSource(true, true, false));
        Assert.True(PrivacySourceRules.CanEnterMountedSource(false, true, true));
        Assert.False(PrivacySourceRules.CanEnterMountedSource(false, true, false));
        Assert.False(PrivacySourceRules.CanEnterMountedSource(false, false, true));
    }

    [Fact]
    public void PrivateSessionTransitions_NormalEntryClears_OrRejectsPrivateTarget_DetailKeeps()
    {
        // Normal OpenSource(N) while private session H active: clear session and trim journal on landing.
        var openNormal = PrivacySourceRules.OnNormalOpenSource(targetIsPrivate: false);
        Assert.False(openNormal.Reject);
        Assert.True(openNormal.ClearSession);
        Assert.True(openNormal.TrimJournal);

        // Normal OpenSource(H) for a private id: reject, do not navigate, do not fake auth.
        var openHidden = PrivacySourceRules.OnNormalOpenSource(targetIsPrivate: true);
        Assert.True(openHidden.Reject);

        // Ordinary sidebar/top navigation: exit session with journal trim.
        var nav = PrivacySourceRules.OnNormalNavigation();
        Assert.True(nav.ClearSession);
        Assert.True(nav.TrimJournal);

        // Opening a detail/person page inside the private library keeps session alive.
        var detail = PrivacySourceRules.OnDetailNavigation();
        Assert.False(detail.Reject);
        Assert.False(detail.ClearSession);
        Assert.False(detail.TrimJournal);
    }

    [Fact]
    public void FormSave_NormalCollidingWithHiddenAddress_IsBlockedWithoutTouchingHiddenState()
    {
        var hidden = Source("h", baseUri: "http://same:8005", user: "alice");
        var normal = Source("n", baseUri: "http://other:8005", user: "bob");
        var sources = new List<SourceConfig> { normal, hidden };
        var privacy = MapOf("h");

        var candidate = Source("n", baseUri: "http://same:8005", user: "alice");
        var plan = PrivacySourceRules.BuildFormSavePlan(
            candidate, sources, privacy, isPrivate: false, privacyPassword: null,
            currentLastSourceId: "n", currentlyMountedSourceIds: new[] { "n", "h" }, checkAddressDuplicate: true);

        Assert.True(plan.Blocked);
        Assert.Equal("该地址与账号组合已存在", plan.Error);
        Assert.DoesNotContain("h", plan.Error); // generic copy must not leak hidden source name or id
        Assert.Equal(2, plan.NextSources.Count);
        Assert.True(plan.NextPrivacy.ContainsKey("h"));
        Assert.Contains(plan.NextSources, s => s.Id == "h");
        Assert.Empty(plan.DedupedRemovedIds);

        // Saving hidden source itself does not get blocked by normal duplicate rule.
        var saveHidden = PrivacySourceRules.BuildFormSavePlan(
            hidden, sources, privacy, isPrivate: true, privacyPassword: "  exact  ",
            currentLastSourceId: "n", currentlyMountedSourceIds: new[] { "n", "h" }, checkAddressDuplicate: true);
        Assert.False(saveHidden.Blocked);
        Assert.True(saveHidden.NextPrivacy["h"].HasPassword);
        Assert.True(PrivacyPasswordHasher.Verify(saveHidden.NextPrivacy["h"], "  exact  "));
    }

    [Fact]
    public void FormSave_DedupedRemoval_ExcludesPrivateSources_AndSameIdUpsertKeepsPrivacy()
    {
        var hiddenTwin = Source("h", baseUri: "http://dup:8005", user: "u");
        var oldNormalTwin = Source("oldNormal", baseUri: "http://dup:8005", user: "u");
        var sources = new List<SourceConfig> { hiddenTwin, oldNormalTwin };
        var privacy = MapOf("h");

        // Saving a private source with the same address cleans only non-private duplicates (private h excluded).
        var candidate = Source("newPriv", baseUri: "http://dup:8005", user: "u");
        var plan = PrivacySourceRules.BuildFormSavePlan(
            candidate, sources, privacy, isPrivate: true, privacyPassword: "p",
            currentLastSourceId: null, currentlyMountedSourceIds: Array.Empty<string>(), checkAddressDuplicate: true);

        Assert.False(plan.Blocked);
        Assert.Equal(new[] { "oldNormal" }, plan.DedupedRemovedIds);
        Assert.DoesNotContain(plan.DedupedRemovedIds, id => id == "h");
        Assert.Contains(plan.NextSources, s => s.Id == "h");
        Assert.DoesNotContain(plan.NextSources, s => s.Id == "oldNormal");
        Assert.True(plan.NextPrivacy.ContainsKey("h"));

        // Edit same-id upsert with switch off leaves other privacy records intact and removes own record.
        var ownPrivacy = new Dictionary<string, PrivacySourceRecord>(privacy)
        {
            ["self"] = PrivacyPasswordHasher.Passwordless(),
        };
        var selfEdit = Source("self", baseUri: "http://self:1", user: "u");
        var selfPlan = PrivacySourceRules.BuildFormSavePlan(
            selfEdit, sources.Concat(new[] { selfEdit }).ToList(), ownPrivacy,
            isPrivate: false, privacyPassword: null, currentLastSourceId: "self",
            currentlyMountedSourceIds: new[] { "self" }, checkAddressDuplicate: false);
        Assert.False(selfPlan.NextPrivacy.ContainsKey("self"));
        Assert.True(selfPlan.NextPrivacy.ContainsKey("h"));
    }

    [Fact]
    public void FormSave_NewlyHidden_SkipsLastSourcePointerAndReconnect_AndTracksMountedForRebuild()
    {
        var existing = Source("a", baseUri: "http://a:1");
        var h = Source("h", baseUri: "http://h:2");
        var sources = new List<SourceConfig> { existing, h };

        // Existing LastSourceId already pointed at h -> reset to "all".
        var resetPlan = PrivacySourceRules.BuildFormSavePlan(
            h, sources, MapOf(), isPrivate: true, privacyPassword: "",
            currentLastSourceId: "h", currentlyMountedSourceIds: new[] { "a", "h" }, checkAddressDuplicate: true);
        Assert.False(resetPlan.Blocked);
        Assert.True(resetPlan.WriteLastSourceId);
        Assert.Equal("all", resetPlan.NextLastSourceId);
        Assert.False(resetPlan.NextPrivacy["h"].HasPassword); // empty password -> passwordless
        Assert.True(resetPlan.SkipReconnect);
        Assert.False(resetPlan.OpenAfterSave);
        Assert.True(resetPlan.AddToUnlockedPrivateIds); // already mounted -> survive later full rebuilds

        // Different LastSourceId -> pointer left untouched (no write of H).
        var untouched = PrivacySourceRules.BuildFormSavePlan(
            h, sources, MapOf(), isPrivate: true, privacyPassword: null,
            currentLastSourceId: "a", currentlyMountedSourceIds: new[] { "a" }, checkAddressDuplicate: true);
        Assert.False(untouched.WriteLastSourceId);
        Assert.Equal("a", untouched.NextLastSourceId);
        Assert.False(untouched.AddToUnlockedPrivateIds); // never mounted -> do not pre-mount on rebuild until unlocked

        // Normal visible save still sets LastSourceId and keeps normal reconnect/open behavior.
        var normalPlan = PrivacySourceRules.BuildFormSavePlan(
            existing, sources, MapOf("h"), isPrivate: false, privacyPassword: "ignored",
            currentLastSourceId: "h", currentlyMountedSourceIds: new[] { "a" }, checkAddressDuplicate: true);
        Assert.False(normalPlan.Blocked);
        Assert.True(normalPlan.WriteLastSourceId);
        Assert.Equal("a", normalPlan.NextLastSourceId);
        Assert.False(normalPlan.SkipReconnect);
        Assert.True(normalPlan.OpenAfterSave);
    }

    [Fact]
    public void FormSave_WhitespaceOnlyPasswordIsNotEmpty_OverlongIsRejected()
    {
        var h = Source("h");
        var spacePlan = PrivacySourceRules.BuildFormSavePlan(
            h, new[] { h }, MapOf(), isPrivate: true, privacyPassword: "   ",
            currentLastSourceId: null, currentlyMountedSourceIds: Array.Empty<string>(), checkAddressDuplicate: true);
        Assert.False(spacePlan.Blocked);
        Assert.True(spacePlan.NextPrivacy["h"].HasPassword);
        Assert.True(PrivacyPasswordHasher.Verify(spacePlan.NextPrivacy["h"], "   "));
        Assert.False(PrivacyPasswordHasher.Verify(spacePlan.NextPrivacy["h"], ""));

        var tooLong = PrivacySourceRules.BuildFormSavePlan(
            h, new[] { h }, MapOf(), isPrivate: true, privacyPassword: new string('x', 257),
            currentLastSourceId: null, currentlyMountedSourceIds: Array.Empty<string>(), checkAddressDuplicate: true);
        Assert.True(tooLong.Blocked);
    }

    [Fact]
    public void FormSave_CustomKindNeverWritesPrivacyRecord()
    {
        var custom = Source("c", "custom", baseUri: "https://script");
        var plan = PrivacySourceRules.BuildFormSavePlan(
            custom, new[] { custom }, MapOf(), isPrivate: true, privacyPassword: "pw",
            currentLastSourceId: null, currentlyMountedSourceIds: Array.Empty<string>(), checkAddressDuplicate: false);
        Assert.False(plan.NextPrivacy.ContainsKey("c"));
    }
}
