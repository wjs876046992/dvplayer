using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace DvPlayer.Services;

/// <summary>本机保存的隐私源记录：只存盐哈希与参数，绝不存明文隐私密码。</summary>
public sealed record PrivacySourceRecord
{
    // 缺字段时必须故障关闭：默认版本无效且按「有密码」处理，避免 {} 被误判成免密。
    [JsonPropertyName("v")]
    public int V { get; init; }

    [JsonPropertyName("hasPassword")]
    public bool HasPassword { get; init; } = true;

    [JsonPropertyName("salt")]
    public string? Salt { get; init; }

    [JsonPropertyName("iterations")]
    public int Iterations { get; init; }

    [JsonPropertyName("hash")]
    public string? Hash { get; init; }
}

/// <summary>
/// 隐私记录映射的容错 JSON 转换器：单条记录字段类型不对或不是对象时转成受保护哨兵，
/// 不让一条坏记录拖垮整份配置，也绝不解码成免密。
/// </summary>
public sealed class PrivacySourcesJsonConverter : JsonConverter<Dictionary<string, PrivacySourceRecord>>
{
    public override Dictionary<string, PrivacySourceRecord> Read(
        ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options)
    {
        var map = new Dictionary<string, PrivacySourceRecord>(StringComparer.Ordinal);
        if (reader.TokenType == JsonTokenType.Null)
        {
            return map;
        }

        if (reader.TokenType != JsonTokenType.StartObject)
        {
            if (reader.TokenType == JsonTokenType.StartArray)
            {
                reader.Skip();
            }
            return map;
        }

        while (reader.Read())
        {
            if (reader.TokenType == JsonTokenType.EndObject)
            {
                break;
            }
            if (reader.TokenType != JsonTokenType.PropertyName)
            {
                continue;
            }

            var key = reader.GetString();
            if (!reader.Read())
            {
                break;
            }

            using var document = JsonDocument.ParseValue(ref reader);
            PrivacySourceRecord? record = null;
            try
            {
                if (document.RootElement.ValueKind == JsonValueKind.Object)
                {
                    record = document.RootElement.Deserialize<PrivacySourceRecord>(options);
                }
            }
            catch (JsonException)
            {
                record = null;
            }

            if (key is not null)
            {
                map[key] = PrivacyPasswordHasher.Normalize(record);
            }
        }

        return map;
    }

    public override void Write(
        Utf8JsonWriter writer, Dictionary<string, PrivacySourceRecord> value, JsonSerializerOptions options)
    {
        writer.WriteStartObject();
        if (value is not null)
        {
            foreach (var (key, record) in value)
            {
                writer.WritePropertyName(key);
                if (record is null)
                {
                    writer.WriteNullValue();
                }
                else
                {
                    JsonSerializer.Serialize(writer, record, options);
                }
            }
        }
        writer.WriteEndObject();
    }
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

    /// <summary>受保护损坏哨兵：保留隐私隐藏效果，但任何密码校验都失败。</summary>
    public static PrivacySourceRecord ProtectedSentinel() => new()
    {
        V = 1,
        HasPassword = true,
        Salt = "",
        Iterations = 0,
        Hash = "",
    };

    /// <summary>逐条归一：只保留显式合法的免密或受保护记录，其余都换成受保护哨兵。</summary>
    public static PrivacySourceRecord Normalize(PrivacySourceRecord? record)
    {
        if (record is null) return ProtectedSentinel();
        if (IsPasswordless(record)) return record;
        if (HasProtectedShape(record)) return record;
        return ProtectedSentinel();
    }

    public static Dictionary<string, PrivacySourceRecord> NormalizeMap(
        IReadOnlyDictionary<string, PrivacySourceRecord>? map)
    {
        var result = new Dictionary<string, PrivacySourceRecord>(StringComparer.Ordinal);
        if (map is null) return result;
        foreach (var (key, value) in map)
        {
            if (key is null) continue;
            result[key] = Normalize(value);
        }
        return result;
    }

    public static PrivacySourceRecord Create(string password, int iterations = DefaultIterations)
    {
        if (password is null || password.Length is < 1 or > MaxPasswordLength)
            throw new ArgumentOutOfRangeException(nameof(password), "密码长度须为 1 到 256 个字符");
        if (iterations is < MinIterations or > MaxIterations)
            throw new ArgumentOutOfRangeException(nameof(iterations));

        var salt = RandomNumberGenerator.GetBytes(SaltByteLength);
        var saltHex = System.Convert.ToHexString(salt).ToLowerInvariant();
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
        return System.Convert.ToHexString(derived).ToLowerInvariant();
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

    private static bool IsHexOfLength(string? value, int length) =>
        value is not null && value.Length == length && value.All(Uri.IsHexDigit);
}

/// <summary>启动自动连接是否可以跳过全量重连的纯决策。</summary>
public static class ConnectSavedPolicy
{
    /// <summary>
    /// 只有 hub 有效，且没有常规源（纯隐私场景）或所有常规源都已连接成功时才跳过重连；
    /// 仅隐私源挂在 hub 里不能让常规源看起来已连接。
    /// </summary>
    public static bool CanShortCircuit(
        bool hasValidCore,
        IReadOnlyCollection<string> normalSourceIds,
        IReadOnlyCollection<string> connectedOkSourceIds)
    {
        if (!hasValidCore) return false;
        if (normalSourceIds.Count == 0) return true;
        var connected = new HashSet<string>(connectedOkSourceIds, StringComparer.Ordinal);
        return normalSourceIds.All(connected.Contains);
    }
}
