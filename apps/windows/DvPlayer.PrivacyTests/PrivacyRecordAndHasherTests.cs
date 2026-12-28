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

    private sealed class SettingsEnvelope
    {
        public List<string> Sources { get; set; } = new();
        public Dictionary<string, PrivacySourceRecord?> PrivacySources { get; set; } = new();
    }

    private static readonly JsonSerializerOptions AppJson = new()
    {
        WriteIndented = true,
        PropertyNameCaseInsensitive = true,
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
    };

    [Fact]
    public void LegacySettingsJson_WithoutPrivacySourcesKey_GetsEmptyMap()
    {
        var loaded = JsonSerializer.Deserialize<SettingsEnvelope>(
            "{\"sources\":[\"a\"],\"lastSourceId\":\"a\"}", AppJson);
        Assert.NotNull(loaded);
        Assert.NotNull(loaded.PrivacySources);
        Assert.Empty(loaded.PrivacySources);

        var roundTrip = JsonSerializer.Serialize(new SettingsEnvelope
        {
            Sources = new List<string> { "a" },
            PrivacySources = new() { ["h"] = PrivacyPasswordHasher.Passwordless() },
        }, AppJson);
        Assert.Contains("\"privacySources\"", roundTrip);
        Assert.Contains("\"hasPassword\"", roundTrip);
    }
}
