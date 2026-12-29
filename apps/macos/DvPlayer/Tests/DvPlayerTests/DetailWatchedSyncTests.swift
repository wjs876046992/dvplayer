import XCTest
@testable import DvCore
@testable import DvPlayer

/// 详情页「标记已看」钮态的纯判定（DetailPage.watchedButtonActive）。
///
/// 回归口径（实报场景）：改选一集已看过的集后，动作行钮必须跟选中集显示
/// 已看态（与选集卡角标同判据：isWatched == true 或进度 ≥ 99.5%）；改选
/// 未看集回未标记态——条目级 isWatched 为 true 也不能把未看选中集的钮点亮。
/// 电影 / 单集没有选中集，钮态退回条目级 isWatched（原行为不劣化）。
final class DetailWatchedSyncTests: XCTestCase {

    private func row(isWatched: Bool?, progress: Double) -> EpisodeRow {
        var item = MediaItem(id: "e1", title: "第 1 集", kind: "episode", sourceId: "src")
        item.isWatched = isWatched
        item.progress = progress
        return EpisodeRow(item: item, number: 1)
    }

    func testWatchedEpisodeMakesButtonActive() {
        // 服务器标记已看（Emby / 飞牛 watched 透传）。
        XCTAssertTrue(
            DetailPage.watchedButtonActive(selectedEpisode: row(isWatched: true, progress: 0),
                                           itemWatched: false))
        // 本地源口径：进度顶满（≥ 99.5%）也算已看。
        XCTAssertTrue(
            DetailPage.watchedButtonActive(selectedEpisode: row(isWatched: false, progress: 0.995),
                                           itemWatched: false))
    }

    func testUnwatchedSelectedEpisodeKeepsButtonInactiveEvenIfItemWatched() {
        // 回归核心：剧容器级 isWatched 为 true 不能把未看选中集的钮点亮。
        XCTAssertFalse(
            DetailPage.watchedButtonActive(selectedEpisode: row(isWatched: false, progress: 0.3),
                                           itemWatched: true))
        XCTAssertFalse(
            DetailPage.watchedButtonActive(selectedEpisode: row(isWatched: nil, progress: 0),
                                           itemWatched: false))
    }

    func testNoSelectedEpisodeFallsBackToItemLevel() {
        // 电影 / 单集：没有选中集，钮态跟条目级 isWatched。
        XCTAssertTrue(DetailPage.watchedButtonActive(selectedEpisode: nil, itemWatched: true))
        XCTAssertFalse(DetailPage.watchedButtonActive(selectedEpisode: nil, itemWatched: false))
    }
}