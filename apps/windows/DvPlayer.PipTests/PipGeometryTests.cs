using DvPlayer.Player;
using Xunit;

namespace DvPlayer.PipTests;

/// <summary>
/// 画中画悬浮窗的几何口径：默认尺寸（工作区宽 30% 夹 280...480、高按视频
/// 比例推、封顶工作区高 45%）、默认右下角位置、出界夹取。
/// 和 macOS 的 PipGeometryTests 同一套数；坐标跟 WPF：原点左上、y 向下。
/// </summary>
public class PipGeometryTests
{
    // 典型 16:10 屏的工作区（DIP，原点左上）。
    private const double VisibleLeft = 0;
    private const double VisibleTop = 0;
    private const double VisibleRight = 1440;
    private const double VisibleBottom = 820;

    [Fact]
    public void SizeUsesThirtyPercentOfWorkAreaWidth()
    {
        // 1440 * 0.30 = 432，在 280...480 之间，取原值。
        var (width, height) = PipGeometry.Size(VisibleRight, VisibleBottom, 16.0 / 9.0);
        Assert.Equal(432, width, 3);
        Assert.Equal(432 / (16.0 / 9.0), height, 3);
    }

    [Fact]
    public void SizeWidthClampedToMinAndMax()
    {
        // 小屏：600 * 0.30 = 180 → 夹到 280。
        var (tinyWidth, _) = PipGeometry.Size(600, 800, 16.0 / 9.0);
        Assert.Equal(280, tinyWidth, 3);
        // 大屏：3840 * 0.30 = 1152 → 夹到 480。
        var (hugeWidth, _) = PipGeometry.Size(3840, 2000, 16.0 / 9.0);
        Assert.Equal(480, hugeWidth, 3);
    }

    [Fact]
    public void SizeHeightCappedAtFortyFivePercentOfWorkAreaHeight()
    {
        // 竖屏视频（9:16）逼出上限：宽 432 / (9/16) = 768 > 820 * 0.45 = 369
        // → 夹到 369（mpv 在窗内加黑边，窗口全黑所以看不出来）。
        var (_, height) = PipGeometry.Size(VisibleRight, VisibleBottom, 9.0 / 16.0);
        Assert.Equal(VisibleBottom * 0.45, height, 3);
    }

    [Fact]
    public void SizeFallsBackToSixteenNineWhenAspectUnknown()
    {
        // 还没出画（aspect = 0）或异常值：按 16:9 起。
        var (width0, height0) = PipGeometry.Size(VisibleRight, VisibleBottom, 0);
        var (widthB, heightB) = PipGeometry.Size(VisibleRight, VisibleBottom, -1);
        var (widthE, heightE) = PipGeometry.Size(VisibleRight, VisibleBottom, 16.0 / 9.0);
        Assert.Equal(widthE, width0, 3);
        Assert.Equal(heightE, height0, 3);
        Assert.Equal(heightE, heightB, 3);
    }

    [Fact]
    public void OriginIsBottomRightWithMargin()
    {
        var (x, y) = PipGeometry.OriginBottomRight(
            VisibleLeft, VisibleTop, VisibleRight, VisibleBottom, 432, 243);
        // WPF 坐标 y 向下：右下角 = 底边 - 边距 - 高。
        Assert.Equal(VisibleRight - PipGeometry.Margin - 432, x, 3);
        Assert.Equal(VisibleBottom - PipGeometry.Margin - 243, y, 3);
    }

    [Fact]
    public void OriginFollowsWorkAreaOffset()
    {
        // 副屏（工作区不在原点）：位置跟着工作区走，不是跟着全局坐标。
        var (x, y) = PipGeometry.OriginBottomRight(1440, 0, 3360, 1000, 480, 270);
        Assert.Equal(3360 - PipGeometry.Margin - 480, x, 3);
        Assert.Equal(1000 - PipGeometry.Margin - 270, y, 3);
    }

    [Fact]
    public void ClampKeepsFrameInsideWorkArea()
    {
        var (x, y, width, height) = PipGeometry.Clamp(
            -100, -50, 400, 300, VisibleLeft, VisibleTop, VisibleRight, VisibleBottom);
        Assert.Equal(VisibleLeft, x, 3);
        Assert.Equal(VisibleTop, y, 3);
        Assert.Equal(400, width, 3);
        Assert.Equal(300, height, 3);
    }

    [Fact]
    public void ClampDoesNotMoveFramesAlreadyInside()
    {
        var (x, y, _, _) = PipGeometry.Clamp(
            200, 150, 400, 300, VisibleLeft, VisibleTop, VisibleRight, VisibleBottom);
        Assert.Equal(200, x, 3);
        Assert.Equal(150, y, 3);
    }

    [Fact]
    public void ClampHandlesFrameBiggerThanWorkArea()
    {
        // 窗比工作区还大（异常态）：至少让左上角留在工作区内，别整窗消失。
        var (x, y, _, _) = PipGeometry.Clamp(
            0, 0, 3000, 2000, VisibleLeft, VisibleTop, VisibleRight, VisibleBottom);
        Assert.Equal(VisibleLeft, x, 3);
        Assert.Equal(VisibleTop, y, 3);
    }
}
