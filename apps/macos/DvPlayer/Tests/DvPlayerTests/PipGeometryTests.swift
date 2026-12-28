import AppKit
import XCTest
@testable import DvPlayer

/// 画中画悬浮窗的几何口径：默认尺寸（屏宽 30% 夹 280...480、高按视频比例、
/// 不超屏高 45%）、默认右下角位置、出界夹取。
final class PipGeometryTests: XCTestCase {

    /// 典型 16:10 屏的可见区（去掉菜单栏 / Dock 后的可用区域）。
    private let visible = NSRect(x: 0, y: 0, width: 1440, height: 820)

    // MARK: size

    func testSizeUsesThirtyPercentOfScreenWidth() {
        // 1440 * 0.30 = 432，在 280...480 之间，取原值。
        let size = PipGeometry.size(visible: visible, videoAspect: 16.0 / 9.0)
        XCTAssertEqual(size.width, 432, accuracy: 0.001)
        XCTAssertEqual(size.height, 432 / (16.0 / 9.0), accuracy: 0.001)
    }

    func testSizeWidthClampedToMinAndMax() {
        // 小屏：1280 * 0.30 = 384 → 没问题；600 * 0.30 = 180 → 夹到 280。
        let tiny = PipGeometry.size(visible: NSRect(x: 0, y: 0, width: 600, height: 800),
                                    videoAspect: 16.0 / 9.0)
        XCTAssertEqual(tiny.width, 280, accuracy: 0.001)
        // 大屏：3840 * 0.30 = 1152 → 夹到 480。
        let huge = PipGeometry.size(visible: NSRect(x: 0, y: 0, width: 3840, height: 2000),
                                    videoAspect: 16.0 / 9.0)
        XCTAssertEqual(huge.width, 480, accuracy: 0.001)
    }

    func testSizeHeightCappedAtFortyFivePercentOfVisibleHeight() {
        // 21:9 带鱼屏比例下高度本来不高；用竖屏视频（9:16）逼出上限：
        // 宽 432 / (9/16) = 768 > 820 * 0.45 = 369 → 夹到 369。
        let size = PipGeometry.size(visible: visible, videoAspect: 9.0 / 16.0)
        XCTAssertEqual(size.height, visible.height * 0.45, accuracy: 0.001)
    }

    func testSizeFallsBackToSixteenNineWhenAspectUnknown() {
        // 还没出画（aspect = 0）或异常值：按 16:9 起。
        let zero = PipGeometry.size(visible: visible, videoAspect: 0)
        let bogus = PipGeometry.size(visible: visible, videoAspect: -1)
        let expected = PipGeometry.size(visible: visible, videoAspect: 16.0 / 9.0)
        XCTAssertEqual(zero.width, expected.width, accuracy: 0.001)
        XCTAssertEqual(zero.height, expected.height, accuracy: 0.001)
        XCTAssertEqual(bogus.height, expected.height, accuracy: 0.001)
    }

    // MARK: origin

    func testOriginIsBottomRightWithMargin() {
        let size = NSSize(width: 432, height: 243)
        let origin = PipGeometry.origin(visible: visible, size: size)
        // 右下角：x = 可见区右缘 - 边距 - 宽；y = 可见区下缘 + 边距。
        XCTAssertEqual(origin.x, visible.maxX - PipGeometry.margin - size.width,
                       accuracy: 0.001)
        XCTAssertEqual(origin.y, visible.minY + PipGeometry.margin, accuracy: 0.001)
    }

    func testOriginFollowsVisibleFrameOffset() {
        // 副屏（可见区不在原点）：位置跟着可见区走，不是跟着全局坐标。
        let secondary = NSRect(x: 1440, y: 0, width: 1920, height: 1000)
        let size = NSSize(width: 480, height: 270)
        let origin = PipGeometry.origin(visible: secondary, size: size)
        XCTAssertEqual(origin.x, secondary.maxX - PipGeometry.margin - size.width,
                       accuracy: 0.001)
        XCTAssertEqual(origin.y, secondary.minY + PipGeometry.margin, accuracy: 0.001)
    }

    // MARK: clamp

    func testClampKeepsFrameInsideVisibleArea() {
        let frame = NSRect(x: -100, y: -50, width: 400, height: 300)
        let clamped = PipGeometry.clamp(frame: frame, visible: visible)
        XCTAssertEqual(clamped.origin.x, visible.minX, accuracy: 0.001)
        XCTAssertEqual(clamped.origin.y, visible.minY, accuracy: 0.001)
        XCTAssertEqual(clamped.size, frame.size)
    }

    func testClampDoesNotMoveFramesAlreadyInside() {
        let frame = NSRect(x: 200, y: 150, width: 400, height: 300)
        let clamped = PipGeometry.clamp(frame: frame, visible: visible)
        XCTAssertEqual(clamped, frame)
    }

    func testClampHandlesWindowBiggerThanVisibleArea() {
        // 窗口比可见区还大（异常态）：至少让左下角留在可见区内，别整窗消失。
        let frame = NSRect(x: 0, y: 0, width: 3000, height: 2000)
        let clamped = PipGeometry.clamp(frame: frame, visible: visible)
        XCTAssertEqual(clamped.origin.x, visible.minX, accuracy: 0.001)
        XCTAssertEqual(clamped.origin.y, visible.minY, accuracy: 0.001)
    }
}
