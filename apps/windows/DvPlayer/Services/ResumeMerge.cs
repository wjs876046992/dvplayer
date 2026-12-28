namespace DvPlayer.Services;

/// <summary>
/// 跨源 / Trakt 续播合并裁决（纯函数，不碰 WPF / 核心，可单测；
/// 与 macOS DetailPage.applyMergedResume 同语义）：
/// 同一部片在其它源 / Trakt 上看得更多时，取较长的那条续播；
/// 只在另一条明显更大（&gt;1%）时覆盖，≥99.5% 视为看完、从头播。
/// 换到别的源播放时片长可能略有出入，用当前源的时长换算秒数。
/// </summary>
public static class ResumeMerge
{
    /// <summary>进度 ≥ 这个值视为已看完：不拿它覆盖续播点，从头播
    /// （别让 mpv 一加载就 EOF）。</summary>
    public const double FinishedProgress = 0.995;

    /// <summary>另一条要比当前源大出这个比例才覆盖：差不足 1% 当作同一
    /// 位置，用当前源自己的续播点。</summary>
    public const double OverrideThreshold = 0.01;

    /// <summary>
    /// 裁决续播点。
    /// </summary>
    /// <param name="ownSeconds">当前资源自己的续播位置（秒）。</param>
    /// <param name="duration">当前源的片长（秒）；≤0 表示未知，不合并、
    /// 直接用当前源自己的续播点。</param>
    /// <param name="best">其它源 / Trakt 上同一部片的最大进度（0–1）；
    /// 没有就是 0。</param>
    /// <returns>（起播覆盖，续播秒数）：起播覆盖为 null 表示用当前资源
    /// 自己的续播点；0 表示从头播。</returns>
    public static (long? MergedStart, long ResumeSeconds) Resolve(
        long ownSeconds, long duration, double best)
    {
        if (duration <= 0)
        {
            return (null, ownSeconds);
        }

        var own = (double)ownSeconds / duration;
        if (best >= FinishedProgress)
        {
            return (0, 0);
        }

        if (best > own + OverrideThreshold)
        {
            var seconds = Math.Min(duration,
                (long)Math.Round(duration * best, MidpointRounding.AwayFromZero));
            return (seconds, seconds);
        }

        return (null, ownSeconds);
    }
}