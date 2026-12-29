using System.Text.Json;
using DvPlayer.Services;
using Xunit;

namespace DvPlayer.PrivacyTests;

public class PrivacyRecordAndHasherTests
{
    private const string FixedSalt = "00112233445566778899aabbccddeeff";

    [Fact]
    public void DeriveHashHex_Produces32ByteLowerHex_AndIsDeterministic()
    {
        var hash = PrivacyPasswordHasher.DeriveHashHex("secret", FixedSalt, 1000);
        Assert.Equal(64, hash.Length);
        Assert.Matches("^[0-9a-f]{64}$", hash);
        Assert.Equal(hash, PrivacyPasswordHasher.DeriveHashHex("secret", FixedSalt, 1000));
        Assert.NotEqual(hash, PrivacyPasswordHasher.DeriveHashHex("secret ", FixedSalt, 1000));
    }

    [Fact]
    public void Create_ProducesRandom16ByteSaltAnd32ByteHash()
    {
        var a = PrivacyPasswordHasher.Create("pw");
        var b = PrivacyPasswordHasher.Create("pw");
        Assert.Equal(1, a.V);
        Assert.True(a.HasPassword);
        Assert.NotNull(a.Salt);
        Assert.NotNull(a.Hash);
        Assert.Equal(32, a.Salt!.Length);
        Assert.Equal(64, a.Hash!.Length);
        Assert.NotEqual(a.Salt, b.Salt);
        Assert.True(PrivacyPasswordHasher.HasProtectedShape(a));
        Assert.Equal(PrivacyPasswordHasher.DefaultIterations, a.Iterations);
    }

    [Fact]
    public void Verify_MatchesExactString_NoTrimming()
    {
        var record = PrivacyPasswordHasher.Create("  p w  ", iterations: 1000);
        Assert.True(PrivacyPasswordHasher.Verify(record, "  p w  "));
        Assert.False(PrivacyPasswordHasher.Verify(record, "p w"));
        Assert.False(PrivacyPasswordHasher.Verify(record, "  p w "));
        Assert.False(PrivacyPasswordHasher.Verify(record, "wrong"));
        Assert.False(PrivacyPasswordHasher.Verify(record, null));
    }

    [Fact]
    public void Verify_RejectsOverlongPasswordInput()
    {
        var record = PrivacyPasswordHasher.Create("short", iterations: 1000);
        Assert.False(PrivacyPasswordHasher.Verify(record, new string('a', 257)));
    }

    [Fact]
    public void Passwordless_RequiresVersionOneAndHasPasswordFalse()
    {
        var free = PrivacyPasswordHasher.Passwordless();
        Assert.True(PrivacyPasswordHasher.IsPasswordless(free));
        Assert.True(PrivacyPasswordHasher.Verify(free, ""));
        Assert.False(PrivacyPasswordHasher.IsPasswordless(free with { V = 2 }));
        Assert.False(PrivacyPasswordHasher.Verify(free with { V = 2 }, ""));
    }

    public static IEnumerable<object?[]> CorruptProtectedRecords()
    {
        var good = PrivacyPasswordHasher.Create("pw", iterations: 10000);
        yield return new object?[] { good with { Salt = null } };
        yield return new object?[] { good with { Salt = "" } };
        yield return new object?[] { good with { Salt = "abcd" } };
        yield return new object?[] { good with { Salt = new string('z', 32) } };
        yield return new object?[] { good with { Hash = null } };
        yield return new object?[] { good with { Hash = "" } };
        yield return new object?[] { good with { Hash = good.Hash![..62] } };
        yield return new object?[] { good with { Hash = new string('g', 64) } };
        yield return new object?[] { good with { Iterations = 999 } };
        yield return new object?[] { good with { Iterations = 1_000_001 } };
        yield return new object?[] { good with { V = 2 } };
    }

    [Theory]
    [MemberData(nameof(CorruptProtectedRecords))]
    public void CorruptProtectedRecord_NeverPassesAndNeverFallsBackToPasswordless(PrivacySourceRecord record)
    {
        Assert.False(PrivacyPasswordHasher.IsPasswordless(record));
        Assert.False(PrivacyPasswordHasher.Verify(record, "pw"));
        Assert.False(PrivacyPasswordHasher.Verify(record, ""));
    }

    [Fact]
    public void MapSerialization_RoundTripsAndOmitsPlaintextPassword()
    {
        var record = PrivacyPasswordHasher.Create("my-secret-pw", iterations: 1000);
        var map = new Dictionary<string, PrivacySourceRecord?> { ["src-h"] = record };
        var json = PrivacyPasswordHasher.SerializeMap(map);
        Assert.DoesNotContain("my-secret-pw", json);
        Assert.Contains("hasPassword", json);

        Assert.True(PrivacyPasswordHasher.TryDeserializeMap(json, out var decoded));
        Assert.True(decoded.TryGetValue("src-h", out var back));
        Assert.True(PrivacyPasswordHasher.Verify(back, "my-secret-pw"));

        Assert.False(PrivacyPasswordHasher.TryDeserializeMap("{ broken", out _));
        Assert.False(PrivacyPasswordHasher.TryDeserializeMap("null", out _));
    }

    private static readonly JsonSerializerOptions RecordJson = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        PropertyNameCaseInsensitive = true,
    };

    public static IEnumerable<object?[]> CorruptRecordJson()
    {
        yield return new object?[] { "{}" };
        yield return new object?[] { "{\"v\":1}" };
        yield return new object?[] { "{\"hasPassword\":false}" };
        yield return new object?[] { "{\"v\":1,\"hasPassword\":true}" };
        yield return new object?[]
        {
            "{\"v\":1,\"hasPassword\":true,\"salt\":\"00112233445566778899aabbccddeeff\",\"hash\":\""
            + new string('a', 64) + "\"}",
        };
        yield return new object?[] { "{\"v\":2,\"hasPassword\":false}" };
        yield return new object?[] { "null" };
    }

    [Theory]
    [MemberData(nameof(CorruptRecordJson))]
    public void CorruptOrPartialRecordJson_FailsClosed(string raw)
    {
        var record = JsonSerializer.Deserialize<PrivacySourceRecord>(raw, RecordJson);
        Assert.False(PrivacyPasswordHasher.IsPasswordless(record));
        Assert.False(PrivacyPasswordHasher.Verify(record, ""));
        Assert.False(PrivacyPasswordHasher.Verify(record, "pw"));
    }

    [Fact]
    public void DefaultConstructedRecord_FailsClosed()
    {
        var record = new PrivacySourceRecord();
        Assert.Equal(0, record.V);
        Assert.True(record.HasPassword);
        Assert.False(PrivacyPasswordHasher.IsPasswordless(record));
        Assert.False(PrivacyPasswordHasher.Verify(record, ""));
        Assert.False(PrivacyPasswordHasher.Verify(record, "pw"));
    }

    [Fact]
    public void ExplicitPasswordlessJson_StaysPasswordless_AndProtectedJsonVerifies()
    {
        var free = JsonSerializer.Deserialize<PrivacySourceRecord>(
            "{\"v\":1,\"hasPassword\":false}", RecordJson);
        Assert.True(PrivacyPasswordHasher.IsPasswordless(free));
        Assert.True(PrivacyPasswordHasher.Verify(free, ""));
        Assert.True(PrivacyPasswordHasher.Verify(free, "anything"));

        var created = PrivacyPasswordHasher.Create("pw", iterations: 1000);
        var json = JsonSerializer.Serialize(created, RecordJson);
        var back = JsonSerializer.Deserialize<PrivacySourceRecord>(json, RecordJson);
        Assert.False(PrivacyPasswordHasher.IsPasswordless(back));
        Assert.True(PrivacyPasswordHasher.Verify(back, "pw"));
        Assert.False(PrivacyPasswordHasher.Verify(back, "wrong"));
    }

    private static string TempSettingsPath()
    {
        var dir = Path.Combine(Path.GetTempPath(), "dvplayer-privacy-tests-" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(dir);
        return Path.Combine(dir, "settings.json");
    }

    private static void CleanupTempSettings(string path)
    {
        var dir = Path.GetDirectoryName(path);
        if (dir is not null && Directory.Exists(dir))
        {
            Directory.Delete(dir, recursive: true);
        }
    }

    [Fact]
    public void AppSettings_LegacyJsonWithoutPrivacySources_LoadsEmptyMap()
    {
        var path = TempSettingsPath();
        try
        {
            File.WriteAllText(path, "{\"sources\":[],\"lastSourceId\":\"a\"}");
            var loaded = AppSettings.LoadFrom(path);
            Assert.NotNull(loaded.PrivacySources);
            Assert.Empty(loaded.PrivacySources);
        }
        finally
        {
            CleanupTempSettings(path);
        }
    }

    [Fact]
    public void AppSettings_ExplicitNullPrivacySources_NormalizedToEmptyMap()
    {
        var path = TempSettingsPath();
        try
        {
            File.WriteAllText(path, "{\"sources\":[],\"privacySources\":null}");
            var loaded = AppSettings.LoadFrom(path);
            Assert.NotNull(loaded.PrivacySources);
            Assert.Empty(loaded.PrivacySources);
        }
        finally
        {
            CleanupTempSettings(path);
        }
    }

    [Fact]
    public void AppSettings_TypeMismatchedPrivacySourcesContainer_DoesNotFailWholeLoad()
    {
        var path = TempSettingsPath();
        try
        {
            File.WriteAllText(path, "{\"sources\":[],\"lastSourceId\":\"keep\",\"privacySources\":[]}");
            var loaded = AppSettings.LoadFrom(path);
            Assert.Equal("keep", loaded.LastSourceId);
            Assert.NotNull(loaded.PrivacySources);
            Assert.Empty(loaded.PrivacySources);
        }
        finally
        {
            CleanupTempSettings(path);
        }
    }

    [Fact]
    public void AppSettings_Serialization_EmitsPrivacySourcesKeyWithExpectedShape()
    {
        var settings = new AppSettings();
        settings.PrivacySources["h"] = PrivacyPasswordHasher.Passwordless();

        var json = JsonSerializer.Serialize(settings, new JsonSerializerOptions
        {
            WriteIndented = true,
            PropertyNameCaseInsensitive = true,
            PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        });
        Assert.Contains("\"privacySources\"", json);
        using var document = JsonDocument.Parse(json);
        var entry = document.RootElement.GetProperty("privacySources").GetProperty("h");
        Assert.Equal(1, entry.GetProperty("v").GetInt32());
        Assert.False(entry.GetProperty("hasPassword").GetBoolean());
    }

    [Fact]
    public void AppSettings_LoadFrom_NormalizesCorruptPrivacyRecordsFailClosed()
    {
        var path = TempSettingsPath();
        try
        {
            var protectedRecord = PrivacyPasswordHasher.Create("pw", iterations: 1000);
            var json = $$"""
            {
              "sources": [],
              "privacySources": {
                "good-free": { "v": 1, "hasPassword": false },
                "good-protected": { "v": {{protectedRecord.V}}, "hasPassword": true, "salt": "{{protectedRecord.Salt}}", "iterations": {{protectedRecord.Iterations}}, "hash": "{{protectedRecord.Hash}}" },
                "empty": {},
                "v1": { "v": 1 },
                "has-password-false": { "hasPassword": false },
                "v2-free": { "v": 2, "hasPassword": false },
                "missing-fields": { "v": 1, "hasPassword": true },
                "bad-salt": { "v": 1, "hasPassword": true, "salt": "zz", "iterations": 1000, "hash": "{{protectedRecord.Hash}}" },
                "null-entry": null,
                "wrong-type": "oops",
                "bad-field-type": { "v": "one", "hasPassword": false }
              }
            }
            """;
            File.WriteAllText(path, json);
            var loaded = AppSettings.LoadFrom(path);
            Assert.Equal(11, loaded.PrivacySources.Count);
            Assert.True(PrivacyPasswordHasher.IsPasswordless(loaded.PrivacySources["good-free"]));
            Assert.True(PrivacyPasswordHasher.Verify(loaded.PrivacySources["good-protected"], "pw"));
            Assert.False(PrivacyPasswordHasher.IsPasswordless(loaded.PrivacySources["good-protected"]));

            foreach (var key in new[]
                     {
                         "empty", "v1", "has-password-false", "v2-free", "missing-fields",
                         "bad-salt", "null-entry", "wrong-type", "bad-field-type",
                     })
            {
                var record = loaded.PrivacySources[key];
                Assert.NotNull(record);
                Assert.True(record.HasPassword, key);
                Assert.False(PrivacyPasswordHasher.IsPasswordless(record), key);
                Assert.False(PrivacyPasswordHasher.Verify(record, ""), key);
                Assert.False(PrivacyPasswordHasher.Verify(record, "pw"), key);
            }
        }
        finally
        {
            CleanupTempSettings(path);
        }
    }

    [Fact]
    public void ConnectSavedPolicy_OnlyShortCircuitsWhenNormalSourcesConnectedOrNone()
    {
        Assert.False(ConnectSavedPolicy.CanShortCircuit(false, new[] { "n1" }, new[] { "n1" }));
        Assert.True(ConnectSavedPolicy.CanShortCircuit(true, Array.Empty<string>(), Array.Empty<string>()));
        Assert.True(ConnectSavedPolicy.CanShortCircuit(true, new[] { "n1", "n2" }, new[] { "n1", "n2", "h" }));
        // 只有隐私源连上、常规源未连：不能跳过重连。
        Assert.False(ConnectSavedPolicy.CanShortCircuit(true, new[] { "n1" }, new[] { "h" }));
        Assert.False(ConnectSavedPolicy.CanShortCircuit(true, new[] { "n1", "n2" }, new[] { "n1", "h" }));
    }
}
