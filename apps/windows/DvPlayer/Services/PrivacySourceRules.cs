namespace DvPlayer.Services;

/// <summary>隐私源过滤、搜索范围计划、排序槽位合并、表单保存与会话规则。纯逻辑，不引用界面类型。</summary>
public static class PrivacySourceRules
{
    public const string AllScope = "all";
    public const string DuplicateAddressMessage = "该地址与账号组合已存在";

    public static bool IsPrivate(IReadOnlyDictionary<string, PrivacySourceRecord>? privacy, string? sourceId) =>
        privacy is not null && sourceId is not null && privacy.ContainsKey(sourceId);

    public static List<SourceConfig> NormalSources(IEnumerable<SourceConfig> configs,
        IReadOnlyDictionary<string, PrivacySourceRecord>? privacy) =>
        configs.Where(c => !IsPrivate(privacy, c.Id)).ToList();

    public static List<T> FilterByNormalSource<T>(IEnumerable<T> items, Func<T, string?> sourceIdOf,
        IReadOnlyDictionary<string, PrivacySourceRecord>? privacy) =>
        items.Where(item => !IsPrivate(privacy, sourceIdOf(item))).ToList();

    public static List<SourceConfig> LiveHiddenConfigs(IReadOnlyList<SourceConfig> configs,
        IReadOnlyDictionary<string, PrivacySourceRecord>? privacy) =>
        configs.Where(c => IsPrivate(privacy, c.Id)).ToList();

    public static List<PlayRecordDto> FilterRecords(IEnumerable<PlayRecordDto> records,
        IReadOnlyDictionary<string, PrivacySourceRecord>? privacy) =>
        FilterByNormalSource(records, r => r.SourceId, privacy);

    public static List<MediaLibraryDto> FilterLibraries(IEnumerable<MediaLibraryDto> libraries,
        IReadOnlyDictionary<string, PrivacySourceRecord>? privacy) =>
        FilterByNormalSource(libraries, l => l.SourceId, privacy);

    public static string? SourceIdOfItem(string? itemId)
    {
        var colon = (itemId ?? "").IndexOf(':');
        return colon > 0 ? itemId![..colon] : null;
    }

    public static List<ItemSourceDto> FilterVersions(IEnumerable<ItemSourceDto> rows, string? itemId,
        IReadOnlyDictionary<string, PrivacySourceRecord>? privacy, string? allowedPrivateSessionSourceId = null)
    {
        var itemOwner = SourceIdOfItem(itemId);
        var sessionAllowsOwn = allowedPrivateSessionSourceId is { Length: > 0 } &&
                               itemOwner == allowedPrivateSessionSourceId;
        return rows.Where(row =>
        {
            if (!IsPrivate(privacy, row.SourceId)) return true;
            return sessionAllowsOwn &&
                   string.Equals(row.SourceId, allowedPrivateSessionSourceId, StringComparison.Ordinal);
        }).ToList();
    }

    public sealed record NormalDiscoverPlan(bool LocalEmpty, string[] Sources, string[] Libraries);

    public static NormalDiscoverPlan BuildNormalDiscoverPlan(
        bool isGlobalAllScope,
        IReadOnlyList<string> scopeSources,
        IReadOnlyList<string> scopeLibraries,
        IReadOnlyCollection<string> mountedHubSourceIds,
        IEnumerable<SourceConfig> allConfigs,
        IReadOnlyList<MediaLibraryDto> hubLibraries,
        IReadOnlyDictionary<string, PrivacySourceRecord>? privacy)
    {
        var configs = allConfigs.ToList();
        var normalIds = new HashSet<string>(
            configs.Where(c => !IsPrivate(privacy, c.Id)).Select(c => c.Id), StringComparer.Ordinal);
        var privateIds = new HashSet<string>(
            configs.Where(c => IsPrivate(privacy, c.Id)).Select(c => c.Id), StringComparer.Ordinal);
        var mounted = new HashSet<string>(mountedHubSourceIds, StringComparer.Ordinal);

        string[] sources;
        string[] libraries;
        if (isGlobalAllScope)
        {
            sources = configs
                .Where(c => normalIds.Contains(c.Id) && mounted.Contains(c.Id))
                .Select(c => c.Id)
                .Distinct(StringComparer.Ordinal)
                .ToArray();
            // 非隐私库一并放进 libraries（含网盘 catalog: 伪库）：sources 与 libraries 取并集，
            // 既不会变成双空触发全库，也不会漏掉只靠库 scope 可见的网盘媒体库。
            libraries = FilterLibraries(hubLibraries, privacy)
                .Select(l => l.Id)
                .Distinct(StringComparer.Ordinal)
                .ToArray();
        }
        else
        {
            sources = scopeSources
                .Where(id => normalIds.Contains(id) && mounted.Contains(id))
                .Distinct(StringComparer.Ordinal)
                .ToArray();
            var ownerByLibrary = new Dictionary<string, string>(StringComparer.Ordinal);
            foreach (var lib in hubLibraries)
            {
                if (!ownerByLibrary.ContainsKey(lib.Id)) ownerByLibrary[lib.Id] = lib.SourceId;
            }

            libraries = scopeLibraries
                .Where(id =>
                {
                    if (ownerByLibrary.TryGetValue(id, out var owner))
                        return !IsPrivate(privacy, owner);
                    // 库快照里暂时没有该库时，按 id 前缀兜底排除已知隐私源的库。
                    var prefixOwner = SourceIdOfItem(id);
                    return prefixOwner is null || !privateIds.Contains(prefixOwner);
                })
                .Distinct(StringComparer.Ordinal)
                .ToArray();
        }

        if (sources.Length == 0 && libraries.Length == 0)
            return new NormalDiscoverPlan(true, Array.Empty<string>(), Array.Empty<string>());
        return new NormalDiscoverPlan(false, sources, libraries);
    }

    public static List<SourceConfig> MergeVisibleOrder(
        IReadOnlyList<SourceConfig> allSources,
        IReadOnlyList<string> orderedVisibleIds,
        IReadOnlyDictionary<string, PrivacySourceRecord>? privacy)
    {
        var result = new SourceConfig[allSources.Count];
        var byId = new Dictionary<string, SourceConfig>(StringComparer.Ordinal);
        var normalSlots = new List<int>();
        for (var i = 0; i < allSources.Count; i++)
        {
            var item = allSources[i];
            if (IsPrivate(privacy, item.Id))
            {
                result[i] = item;
            }
            else
            {
                normalSlots.Add(i);
                if (!byId.ContainsKey(item.Id)) byId[item.Id] = item;
            }
        }

        var ordered = new List<SourceConfig>(normalSlots.Count);
        var used = new HashSet<string>(StringComparer.Ordinal);
        foreach (var id in orderedVisibleIds)
        {
            if (byId.TryGetValue(id, out var found) && used.Add(found.Id)) ordered.Add(found);
        }
        foreach (var item in allSources)
        {
            if (!IsPrivate(privacy, item.Id) && used.Add(item.Id)) ordered.Add(item);
        }

        for (var i = 0; i < normalSlots.Count; i++)
        {
            result[normalSlots[i]] = ordered[i];
        }
        return result.ToList();
    }

    public static List<string> RemovedSourceIds(IEnumerable<string> oldIds, IEnumerable<string> nextIds)
    {
        var next = new HashSet<string>(nextIds, StringComparer.Ordinal);
        return oldIds.Where(id => !next.Contains(id)).Distinct(StringComparer.Ordinal).ToList();
    }

    public static Dictionary<string, PrivacySourceRecord> RemovePrivacyKeys(
        IReadOnlyDictionary<string, PrivacySourceRecord> current,
        IEnumerable<string> removedIds)
    {
        var copy = new Dictionary<string, PrivacySourceRecord>(current, StringComparer.Ordinal);
        foreach (var id in removedIds) copy.Remove(id);
        return copy;
    }

    public static int BackStackEntriesToRemove(int currentBackStackCount, int baselineCount) =>
        Math.Max(0, currentBackStackCount - Math.Max(0, baselineCount));

    public static (string? EffectiveSourceId, bool IsPrivateSession) ResolveLibrariesScope(
        string? scopeOverride, string? livePrivateScopeId, string? lastSourceId)
    {
        if (scopeOverride is { Length: > 0 } && scopeOverride != AllScope &&
            string.Equals(scopeOverride, livePrivateScopeId, StringComparison.Ordinal))
        {
            return (scopeOverride, true);
        }
        return (lastSourceId, false);
    }

    public static bool CanEnterMountedSource(bool connOk, bool offlineIndex, bool hasLibraries) =>
        connOk || (offlineIndex && hasLibraries);

    public sealed record PrivateSessionDecision(bool Reject, bool ClearSession, bool TrimJournal);

    public static PrivateSessionDecision OnNormalOpenSource(bool targetIsPrivate) =>
        targetIsPrivate ? new(true, false, false) : new(false, true, true);

    public static PrivateSessionDecision OnNormalNavigation() =>
        new(false, true, true);

    public static PrivateSessionDecision OnDetailNavigation() =>
        new(false, false, false);

    public sealed record FormSavePlan(
        bool Blocked,
        string? Error,
        List<SourceConfig> NextSources,
        Dictionary<string, PrivacySourceRecord> NextPrivacy,
        string? NextLastSourceId,
        bool WriteLastSourceId,
        List<string> DedupedRemovedIds,
        bool AddToUnlockedPrivateIds,
        bool SkipReconnect,
        bool OpenAfterSave);

    public static FormSavePlan BuildFormSavePlan(
        SourceConfig config,
        IReadOnlyList<SourceConfig> currentSources,
        IReadOnlyDictionary<string, PrivacySourceRecord> currentPrivacy,
        bool isPrivate,
        string? privacyPassword,
        string? currentLastSourceId,
        IReadOnlyCollection<string> currentlyMountedSourceIds,
        bool checkAddressDuplicate)
    {
        isPrivate = isPrivate && config.Kind != "custom";
        var privacyCopy = new Dictionary<string, PrivacySourceRecord>(currentPrivacy, StringComparer.Ordinal);

        FormSavePlan Blocked(string message) => new(
            true, message, currentSources.ToList(), privacyCopy,
            currentLastSourceId, false, new List<string>(), false, false, false);

        if (isPrivate && (privacyPassword?.Length ?? 0) > PrivacyPasswordHasher.MaxPasswordLength)
            return Blocked("隐私密码最长 256 个字符");

        if (!isPrivate && checkAddressDuplicate &&
            currentSources.Any(s => s.Id != config.Id &&
                                    IsPrivate(currentPrivacy, s.Id) &&
                                    s.Base == config.Base && s.Username == config.Username))
        {
            return Blocked(DuplicateAddressMessage);
        }

        var dedupedIds = checkAddressDuplicate
            ? currentSources
                .Where(s => s.Id != config.Id &&
                            !IsPrivate(currentPrivacy, s.Id) &&
                            s.Base == config.Base && s.Username == config.Username)
                .Select(s => s.Id)
                .Distinct(StringComparer.Ordinal)
                .ToList()
            : new List<string>();
        var dedupedSet = new HashSet<string>(dedupedIds, StringComparer.Ordinal);

        var nextSources = currentSources
            .Where(s => s.Id != config.Id && !dedupedSet.Contains(s.Id))
            .ToList();
        nextSources.Add(config);

        if (isPrivate)
        {
            var password = privacyPassword ?? string.Empty;
            privacyCopy[config.Id] = password.Length == 0
                ? PrivacyPasswordHasher.Passwordless()
                : PrivacyPasswordHasher.Create(password);
        }
        else
        {
            privacyCopy.Remove(config.Id);
        }

        string? nextLast;
        bool writeLast;
        if (!isPrivate)
        {
            nextLast = config.Id;
            writeLast = true;
        }
        else if (currentLastSourceId == config.Id)
        {
            nextLast = AllScope;
            writeLast = true;
        }
        else
        {
            nextLast = currentLastSourceId;
            writeLast = false;
        }

        var mountedSet = new HashSet<string>(currentlyMountedSourceIds, StringComparer.Ordinal);
        return new FormSavePlan(
            false, null, nextSources, privacyCopy, nextLast, writeLast, dedupedIds,
            AddToUnlockedPrivateIds: isPrivate && mountedSet.Contains(config.Id),
            SkipReconnect: isPrivate,
            OpenAfterSave: !isPrivate);
    }
}
