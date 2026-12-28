import XCTest

@testable import DvPlayer

/// 首页主区域底部形态判定（LibrariesPage.homeEmptySlot）。
///
/// 钉住首页失败态与空态引导的分流：源首页加载失败（自定义源适配层错误，
/// 如「站点未返回首页内容」）且屏上无内容时，必须出错误态（源名 + 原因 +
/// 重试），不能出「接入第一个媒体库」空态引导——源已经在了，引导会把用户
/// 支去再添加一个服务器。屏上有内容时一律不压底部块（有内容不报错）。
final class HomeEmptySlotTests: XCTestCase {

    func testNoContentWithoutErrorsShowsGuide() {
        // 真全空且没有自定义源首页错误：空态引导卡（刚装好 / 所有源都没库）。
        XCTAssertEqual(LibrariesPage.homeEmptySlot(hasContent: false, customHomeErrorCount: 0),
                       .guide)
    }

    func testNoContentWithCustomHomeErrorShowsErrorNotGuide() {
        // 真全空 + 自定义源首页失败：错误态。这是回归钉——旧实现这里出的是
        // 空态引导卡（emptyArea 条件不看 customHomeErrors），用户看到
        // 「接入第一个媒体库 / 去添加服务器」，而源明明已经在了。
        XCTAssertEqual(LibrariesPage.homeEmptySlot(hasContent: false, customHomeErrorCount: 1),
                       .error)
        XCTAssertEqual(LibrariesPage.homeEmptySlot(hasContent: false, customHomeErrorCount: 3),
                       .error)
    }

    func testAnyContentSuppressesBottomSlot() {
        // 屏上有内容（继续观看 / hero / 库行 / 自定义栏目 / 库卡任一）：
        // 底部不压引导卡也不压错误块——有内容不报错，失败信息走红字行。
        // 即便有自定义源首页错误也一样（部分源失败、其它源有内容）。
        XCTAssertEqual(LibrariesPage.homeEmptySlot(hasContent: true, customHomeErrorCount: 0),
                       .none)
        XCTAssertEqual(LibrariesPage.homeEmptySlot(hasContent: true, customHomeErrorCount: 2),
                       .none)
    }
}