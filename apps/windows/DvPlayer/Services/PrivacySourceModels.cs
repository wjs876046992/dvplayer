using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace DvPlayer.Services;

/// <summary>本机保存的隐私源记录：只存盐哈希与参数，绝不存明文隐私密码。</summary>
public sealed record PrivacySourceRecord
{
    [JsonPropertyName("v")]
    public int V { get; init; } = 1;

    [JsonPropertyName("hasPassword")]
    public bool HasPassword { get; init; }

    [JsonPropertyName("salt")]
    public string? Salt { get; init; }

    [JsonPropertyName("iterations")]
    public int Iterations { get; init; }

    [JsonPropertyName("hash")]
    public string? Hash { get; init; }
}

/// <summary>隐私密码的 PBKDF2-HMAC-SHA256 哈希与故障关闭校验。纯逻辑，不引用界面类型。</summary>
public static class PrivacyPasswordHasher
{
    public const int DefaultIterations = 100_000;
    public const int MinIterations = 1_000;
    public const int MaxIterations = 1_000_000;
    public const int MaxPasswordLength = 256;
    public const int SaltByteLength = 16;
    public const int HashByteLength = 32;

    private static readonly JsonSerializerOptions Json = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        PropertyNameCaseInsensitive = true,
    };

    public static PrivacySourceRecord Passwordless() => new() { V = 1, HasPassword = false };

    public static PrivacySourceRecord Create(string password, int iterations = DefaultIterations)
    {
        if (password is null || password.Length is < 1 or > MaxPasswordLength)
            throw new ArgumentOutOfRangeException(nameof(password), "密码长度须为 1 到 256 个字符");
        if (iterations is < MinIterations or > MaxIterations)
            throw new ArgumentOutOfRangeException(nameof(iterations));

        var salt = RandomNumberGenerator.GetBytes(SaltByteLength);
        var saltHex = ToHex(salt);
        return new PrivacySourceRecord
        {
            V = 1,
            HasPassword = true,
            Salt = saltHex,
            Iterations = iterations,
            Hash = DeriveHashHex(password, saltHex, iterations),
        };
    }

    public static string DeriveHashHex(string password, string saltHex, int iterations)
    {
        if (!IsHexOfLength(saltHex, SaltByteLength * 2))
            throw new ArgumentException("盐格式不正确", nameof(saltHex));
        var derived = Rfc2898DeriveBytes.Pbkdf2(
            Encoding.UTF8.GetBytes(password), Convert.FromHexString(saltHex),
            iterations, HashAlgorithmName.SHA256, HashByteLength);
        return ToHex(derived);
    }

    public static bool IsPasswordless(PrivacySourceRecord? record) =>
        record is { V: 1, HasPassword: false };

    public static bool HasProtectedShape(PrivacySourceRecord? record) =>
        record is { V: 1, HasPassword: true } &&
        IsHexOfLength(record.Salt, SaltByteLength * 2) &&
        IsHexOfLength(record.Hash, HashByteLength * 2) &&
        record.Iterations is >= MinIterations and <= MaxIterations;

    public static bool Verify(PrivacySourceRecord? record, string? password)
    {
        if (record is not { V: 1 } || password is null || password.Length > MaxPasswordLength)
            return false;
        if (!record.HasPassword)
            return true;
        if (!HasProtectedShape(record))
            return false;

        var salt = Convert.FromHexString(record.Salt!);
        var expected = Convert.FromHexString(record.Hash!);
        var derived = Rfc2898DeriveBytes.Pbkdf2(
            Encoding.UTF8.GetBytes(password), salt, record.Iterations,
            HashAlgorithmName.SHA256, HashByteLength);
        return CryptographicOperations.FixedTimeEquals(derived, expected);
    }

    public static string SerializeMap(IReadOnlyDictionary<string, PrivacySourceRecord?> map) =>
        JsonSerializer.Serialize(map, Json);

    public static bool TryDeserializeMap(string? json, out Dictionary<string, PrivacySourceRecord?> map)
    {
        map = new Dictionary<string, PrivacySourceRecord?>(StringComparer.Ordinal);
        if (string.IsNullOrWhiteSpace(json)) return false;
        try
        {
            var decoded = JsonSerializer.Deserialize<Dictionary<string, PrivacySourceRecord?>>(json, Json);
            if (decoded is null) return false;
            map = new Dictionary<string, PrivacySourceRecord?>(decoded, StringComparer.Ordinal);
            return true;
        }
        catch (JsonException)
        {
            return false;
        }
    }

    private static string ToHex(byte[] bytes)
    {
        var chars = new char[bytes.Length * 2];
        const string digits = "0123456789abcdef";
        for (var i = 0; i < bytes.Length; i++)
        {
            chars[i * 2] = digits[bytes[i] >> 4];
            chars[i * 2 + 1] = digits[bytes[i] & 0xF];
        }
        return new string(chars);
    }

    private static bool IsHexOfLength(string? value, int length) =>
        value is not null && value.Length == length && value.All(Uri.IsHexDigit);
}
