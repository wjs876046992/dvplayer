using System.Text.Json;
using System.Text.Json.Serialization;
using DvPlayer.Services;
using Xunit;

namespace DvPlayer.HomeLibraryTests;

/// <summary>
/// 带失败清单的库列表口径（dv_hub_libraries_detailed）的反序列化：钉住核心与
/// 外壳的 JSON 契约。核心侧按 camelCase 序列化（libraries / errors /
/// sourceId / sourceName / error），外壳 MediaCore.Json 大小写不敏感匹配；
/// 任一侧改字段名都会在这里先炸，而不是到界面上静默缺源。
/// 测试只碰数据类，不调原生入口（与 HomeLibraryConfigTests 同一套路）。
/// </summary>
public class LibrariesDetailedDtoTests
{
    // 与 MediaCore.Json 同一套选项：大小写不敏感 + camelCase。
    private static readonly JsonSerializerOptions Json = new()
    {
        PropertyNameCaseInsensitive = true,
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull,
    };

    [Fact]
    public void DeserializesLibrariesAndFailures()
    {
        const string data = """
            {"libraries":[{"id":"a:lib-0","title":"电影","sourceId":"a",
              "posterPath":null,"category":"movie","itemCount":3}],
             "errors":[{"sourceId":"bad","sourceName":"坏源",
              "error":"api error 403: TELEGRAM_NOT_BOUND"}]}
            """;

        var detailed = JsonSerializer.Deserialize<LibrariesDetailedDto>(data, Json);

        Assert.NotNull(detailed);
        Assert.Single(detailed!.Libraries);
        Assert.Equal("a:lib-0", detailed.Libraries[0].Id);
        Assert.Equal("a", detailed.Libraries[0].SourceId);
        var failure = Assert.Single(detailed.Errors!);
        Assert.Equal("bad", failure.SourceId);
        Assert.Equal("坏源", failure.SourceName);
        Assert.Contains("TELEGRAM_NOT_BOUND", failure.Error);
    }

    [Fact]
    public void MissingErrorsKeyDecodesAsNull()
    {
        // errors 缺失（旧核心没有这个口径时）按空处理：调用方 ?? new() 兜底，
        // 不能因为缺键整个反序列化失败。
        var detailed = JsonSerializer.Deserialize<LibrariesDetailedDto>(
            """{"libraries":[]}""", Json);

        Assert.NotNull(detailed);
        Assert.Empty(detailed!.Libraries);
        Assert.Null(detailed.Errors);
    }

    [Fact]
    public void EmptyFailuresListDecodes()
    {
        // 全部源成功：errors 是空数组，不是缺失。
        var detailed = JsonSerializer.Deserialize<LibrariesDetailedDto>(
            """{"libraries":[],"errors":[]}""", Json);

        Assert.NotNull(detailed);
        Assert.NotNull(detailed!.Errors);
        Assert.Empty(detailed.Errors!);
    }
}
