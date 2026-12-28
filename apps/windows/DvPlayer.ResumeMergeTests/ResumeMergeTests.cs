using DvPlayer.Services;
using Xunit;

namespace DvPlayer.ResumeMergeTests;

/// <summary>
/// 跨源 / Trakt 续播合并裁决（<see cref="ResumeMerge.Resolve"/>），
/// 与 macOS DetailPage.applyMergedResume 同一套语义，钉住四类判定：
/// 1. 片长未知：不合并，用当前资源自己的续播点；
/// 2. 其它源 / Trakt 看得更多（大出 1% 以上）：按较长者起播；
/// 3. 当前资源不落下风（差不足 1%）：用当前资源自己的续播点；
/// 4. 另一条 ≥99.5% 视为看完：从头播（别让 mpv 一加载就 EOF）。
/// </summary>
public class ResumeMergeTests
{
    // —— 片长未知：不合并 ——

    [Fact]
    public void UnknownDurationKeepsOwn()
    {
        // 飞牛等源播放源与条目都不给片长：没有换算依据，照旧用自己的。
        var (merged, seconds) = ResumeMerge.Resolve(702, 0, 0.9);
        Assert.Null(merged);
        Assert.Equal(702, seconds);
    }

    // —— 其它源 / Trakt 看得更多：取较长 ——

    [Fact]
    public void LongerElsewhereMerges()
    {
        // 本源 10%（100s / 1000s），Trakt 上 50%：从 500s 起播。
        var (merged, seconds) = ResumeMerge.Resolve(100, 1000, 0.5);
        Assert.Equal(500, merged);
        Assert.Equal(500, seconds);
    }

    [Fact]
    public void MergedStartFollowsCurrentDuration()
    {
        // 换到别的源播放时片长可能略有出入：按当前源片长换算秒数。
        // 90 分钟的片子 Trakt 上 50%：45 分钟。
        var (merged, _) = ResumeMerge.Resolve(0, 5400, 0.5);
        Assert.Equal(2700, merged);
    }

    [Fact]
    public void MergedStartRoundsToNearestSecond()
    {
        // 1000s × 12.34% = 123.4s：四舍五入到 123s。
        var (merged, _) = ResumeMerge.Resolve(0, 1000, 0.1234);
        Assert.Equal(123, merged);
    }

    [Fact]
    public void MergedStartClampedToDuration()
    {
        // 另一条接近看完（99.4%）：换算结果不超过片长。
        var (merged, seconds) = ResumeMerge.Resolve(0, 1000, 0.994);
        Assert.Equal(994, merged);
        Assert.Equal(994, seconds);
    }

    // —— 当前资源不落下风：用本源自己的 ——

    [Fact]
    public void OwnLongerKeepsOwn()
    {
        // 本源 70%，其它源 30%：没有覆盖的依据。
        var (merged, seconds) = ResumeMerge.Resolve(700, 1000, 0.3);
        Assert.Null(merged);
        Assert.Equal(700, seconds);
    }

    [Fact]
    public void DifferenceUnderThresholdKeepsOwn()
    {
        // 本源 49.5%、其它源 50%：差不足 1%，当作同一位置，用本源自己的。
        var (merged, seconds) = ResumeMerge.Resolve(495, 1000, 0.50);
        Assert.Null(merged);
        Assert.Equal(495, seconds);
    }

    [Fact]
    public void JustOverThresholdMerges()
    {
        // 本源 48%、其它源 50%：大出 2%（>1%），按较长者起播。
        var (merged, seconds) = ResumeMerge.Resolve(480, 1000, 0.50);
        Assert.Equal(500, merged);
        Assert.Equal(500, seconds);
    }

    [Fact]
    public void NoExternalProgressKeepsOwn()
    {
        // 没有跨源 / Trakt 进度（best=0）：永远用本源自己的。
        var (merged, seconds) = ResumeMerge.Resolve(702, 1000, 0);
        Assert.Null(merged);
        Assert.Equal(702, seconds);

        var (none, zero) = ResumeMerge.Resolve(0, 1000, 0);
        Assert.Null(none);
        Assert.Equal(0, zero);
    }

    // —— 另一条已看完：从头播 ——

    [Fact]
    public void FinishedElsewhereRestarts()
    {
        // 其它源 / Trakt ≥99.5% 视为看完：从头播，别从片尾起播一加载就 EOF。
        var (mergedA, secondsA) = ResumeMerge.Resolve(100, 1000, 0.995);
        Assert.Equal(0, mergedA);
        Assert.Equal(0, secondsA);

        var (mergedB, secondsB) = ResumeMerge.Resolve(100, 1000, 1.0);
        Assert.Equal(0, mergedB);
        Assert.Equal(0, secondsB);
    }

    [Fact]
    public void FinishedElsewhereWinsOverOwnProgress()
    {
        // 本源还停在 10%，另一条已看完：以看完为准从头播。
        var (merged, seconds) = ResumeMerge.Resolve(100, 1000, 0.996);
        Assert.Equal(0, merged);
        Assert.Equal(0, seconds);
    }
}