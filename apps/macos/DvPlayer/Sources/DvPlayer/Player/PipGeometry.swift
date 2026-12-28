import AppKit

/// 画中画悬浮窗的几何口径。纯函数，单测见 `PipGeometryTests`。
///
/// 默认形态：屏幕可见区**右下角**，宽 = 屏宽 30%（夹在 280...480），
/// 高按视频宽高比推，且不超过屏可见区高的 45%（超高时 mpv 在窗内加黑边，
/// 窗口全黑所以看不出来）。
enum PipGeometry {
    /// 悬浮窗与屏幕可见区边缘的间距。
    static let margin: CGFloat = 24

    /// 视频宽高比的有效范围：窗外（没出画 / 异常值）按未知处理，回退 16:9。
    static func validAspect(_ aspect: Double) -> Double? {
        aspect > 0.05 && aspect <= 20 ? aspect : nil
    }

    /// 默认尺寸。
    static func size(visible: NSRect, videoAspect: Double) -> NSSize {
        let width = min(max(visible.width * 0.30, 280), 480)
        let aspect = validAspect(videoAspect) ?? 16.0 / 9.0
        let height = min(width / aspect, visible.height * 0.45)
        return NSSize(width: width, height: height)
    }

    /// 默认位置：屏幕可见区右下角（AppKit 坐标 y 从屏幕底部算起）。
    static func origin(visible: NSRect, size: NSSize) -> NSPoint {
        NSPoint(x: visible.maxX - margin - size.width,
                y: visible.minY + margin)
    }

    /// 把 frame 夹回屏幕可见区：拖动出界 / 换屏之后不至于整窗看不见。
    static func clamp(frame: NSRect, visible: NSRect) -> NSRect {
        var f = frame
        let maxX = max(visible.minX, visible.maxX - f.width)
        let maxY = max(visible.minY, visible.maxY - f.height)
        f.origin.x = min(max(f.origin.x, visible.minX), maxX)
        f.origin.y = min(max(f.origin.y, visible.minY), maxY)
        return f
    }
}
