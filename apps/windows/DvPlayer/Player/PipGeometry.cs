namespace DvPlayer.Player;

/// <summary>
/// 画中画悬浮窗的几何口径。纯函数（不碰 WPF 类型，单测在 DvPlayer.PipTests
/// 直接链源文件），坐标单位是 DIP。
///
/// 默认形态：屏幕工作区（去掉任务栏）**右下角**，宽 = 工作区宽 30%
/// （夹在 280...480），高按视频宽高比推，且不超过工作区高的 45%
/// （超高时 mpv 在窗内加黑边，窗口全黑所以看不出来）。
///
/// 和 macOS 的 PipGeometry 同一套数；注意坐标方向：这里跟 WPF 一致，
/// 原点左上、y 向下，右下角 = 底边减边距减高。
/// </summary>
public static class PipGeometry
{
    /// <summary>悬浮窗与屏幕工作区边缘的间距。</summary>
    public const double Margin = 24;

    /// <summary>视频宽高比的有效范围：窗外（没出画 / 异常值）按未知处理，回退 16:9。</summary>
    public static double? ValidAspect(double aspect) =>
        aspect > 0.05 && aspect <= 20 ? aspect : null;

    /// <summary>默认尺寸：宽 = 工作区宽 30% 夹 280...480；高 = 宽 / 比例，封顶工作区高 45%。</summary>
    public static (double Width, double Height) Size(
        double visibleWidth, double visibleHeight, double videoAspect)
    {
        var width = Math.Min(Math.Max(visibleWidth * 0.30, 280), 480);
        var aspect = ValidAspect(videoAspect) ?? 16.0 / 9.0;
        var height = Math.Min(width / aspect, visibleHeight * 0.45);
        return (width, height);
    }

    /// <summary>默认位置：工作区右下角。返回 (x, y)。</summary>
    public static (double X, double Y) OriginBottomRight(
        double visibleLeft, double visibleTop,
        double visibleRight, double visibleBottom,
        double width, double height) =>
        (visibleRight - Margin - width, visibleBottom - Margin - height);

    /// <summary>
    /// 把 frame 夹回工作区：拖动出界 / 换屏之后不至于整窗看不见。
    /// frame 比工作区还大时至少让左上角留在工作区内。返回 (x, y, w, h)。
    /// </summary>
    public static (double X, double Y, double Width, double Height) Clamp(
        double x, double y, double width, double height,
        double visibleLeft, double visibleTop,
        double visibleRight, double visibleBottom)
    {
        var maxX = Math.Max(visibleLeft, visibleRight - width);
        var maxY = Math.Max(visibleTop, visibleBottom - height);
        return (
            Math.Min(Math.Max(x, visibleLeft), maxX),
            Math.Min(Math.Max(y, visibleTop), maxY),
            width,
            height);
    }
}
