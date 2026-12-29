import XCTest
import DvCore

/// 本地隐私记录模型与整表本地存储（文件分支与可注入后端）的契约测试。
final class PrivacySourceStoreTests: XCTestCase {
    private func makeTempDirectory() -> URL {
        let dir = FileManager.default.temporaryDirectory
            .appendingPathComponent("PrivacyStoreTests.\(UUID().uuidString)", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }

    private func cleanUp(_ url: URL) {
        try? FileManager.default.removeItem(at: url)
    }

    func testRecordCodableRoundTripForPasswordAndPasswordless() throws {
        let protected = PrivacySourceRecord.make(password: "secret phrase", iterations: 1_000)
        XCTAssertNotNil(protected)
        let free = PrivacySourceRecord.passwordless()

        for record in [protected!, free] {
            let data = try JSONEncoder().encode(record)
            let decoded = try JSONDecoder().decode(PrivacySourceRecord.self, from: data)
            XCTAssertEqual(decoded, record)
            XCTAssertTrue(decoded.isWellFormed)
            XCTAssertEqual(decoded.hasPassword, record.hasPassword)
        }
        XCTAssertTrue(protected!.verify(password: "secret phrase"))
        XCTAssertFalse(protected!.verify(password: "wrong"))
        XCTAssertTrue(free.canEnterWithoutPassword)
    }

    func testFailClosedCorruptRecordFieldsNeverVerify() throws {
        let validSalt = String(repeating: "a", count: 32)
        let validHash = String(repeating: "b", count: 64)
        let jsonSamples = [
            // 缺 salt 但 hasPassword 为 true
            "{\"v\":1,\"hasPassword\":true,\"hash\":\"\(validHash)\",\"iterations\":60000}",
            // 非 hex 盐
            "{\"v\":1,\"hasPassword\":true,\"salt\":\"\(String(repeating: "z", count: 32))\",\"hash\":\"\(validHash)\",\"iterations\":60000}",
            // 过短哈希
            "{\"v\":1,\"hasPassword\":true,\"salt\":\"\(validSalt)\",\"hash\":\"abcd\",\"iterations\":60000}",
            // 迭代次数越界
            "{\"v\":1,\"hasPassword\":true,\"salt\":\"\(validSalt)\",\"hash\":\"\(validHash)\",\"iterations\":999}",
            "{\"v\":1,\"hasPassword\":true,\"salt\":\"\(validSalt)\",\"hash\":\"\(validHash)\",\"iterations\":1000001}",
            // 未知版本号：即使 hasPassword 为 false 也绝不免密放行
            "{\"v\":2,\"hasPassword\":false}",
            // 缺字段空对象：故障关闭默认受保护
            "{}",
        ]
        for text in jsonSamples {
            let record = try JSONDecoder().decode(
                PrivacySourceRecord.self, from: Data(text.utf8))
            XCTAssertFalse(record.isWellFormed, text)
            XCTAssertFalse(record.canEnterWithoutPassword, text)
            XCTAssertFalse(record.verify(password: ""), text)
            XCTAssertFalse(record.verify(password: "password"), text)
        }
    }

    func testStoreSaveLoadRemoveAndEmptyMapSemantics() throws {
        let dir = makeTempDirectory()
        defer { cleanUp(dir) }
        let store = PrivacySourceStore(fileDirectory: dir)
        let protected = PrivacySourceRecord.make(password: "pw123", iterations: 1_000)!
        let free = PrivacySourceRecord.passwordless()
        let initial: [String: PrivacySourceRecord] = ["pw-source": protected, "free-source": free]

        XCTAssertTrue(store.save(initial))
        let fileURL = dir.appendingPathComponent("privacy-sources.json")
        XCTAssertTrue(FileManager.default.fileExists(atPath: fileURL.path))
        let attrs = try FileManager.default.attributesOfItem(atPath: fileURL.path)
        XCTAssertEqual((attrs[.posixPermissions] as? NSNumber)?.intValue, 0o600)

        // 新实例从磁盘读回，两条记录完整还原。
        let reloaded = try PrivacySourceStore(fileDirectory: dir).load()
        XCTAssertEqual(reloaded.count, 2)
        XCTAssertEqual(reloaded["pw-source"]?.hasPassword, true)
        XCTAssertEqual(reloaded["free-source"]?.hasPassword, false)
        XCTAssertTrue(reloaded["pw-source"]?.verify(password: "pw123") == true)

        // 移除有密码那条后只剩免密记录。
        XCTAssertTrue(store.save(["free-source": free]))
        let remaining = try store.load()
        XCTAssertEqual(Set(remaining.keys), Set(["free-source"]))

        // 清空为空字典：写非空 "{}" 字符串，文件仍存在，不写墓碑。
        XCTAssertTrue(store.save([:]))
        let rawData = try Data(contentsOf: fileURL)
        XCTAssertEqual(String(data: rawData, encoding: .utf8), "{}")
        XCTAssertEqual(try store.load(), [:])
        let afterAttrs = try FileManager.default.attributesOfItem(atPath: fileURL.path)
        XCTAssertEqual((afterAttrs[.posixPermissions] as? NSNumber)?.intValue, 0o600)
    }

    func testStoreFileNeverTouchesSettingsJsonAndFileBranchMatchesInjectedBackend() throws {
        let dir = makeTempDirectory()
        defer { cleanUp(dir) }
        let settingsFile = dir.appendingPathComponent("settings.json")
        let sentinel = Data("{\"sources\":[]}".utf8)
        try sentinel.write(to: settingsFile)

        // 生产 useFileFallback 分支与显式目录初始化共用同一个文件后端。
        let fallbackStore = PrivacySourceStore(useFileFallback: true, directory: dir)
        XCTAssertTrue(fallbackStore.save(["s1": .passwordless()]))
        XCTAssertEqual(try fallbackStore.load(), ["s1": .passwordless()])
        XCTAssertEqual(try Data(contentsOf: settingsFile), sentinel)
        let entries = try FileManager.default.contentsOfDirectory(atPath: dir.path)
        XCTAssertTrue(entries.contains("privacy-sources.json"))
        XCTAssertFalse(entries.contains("local-secrets.json"))
    }

    func testSingleEntryCorruptionBecomesProtectedSentinelAndKeepsKey() throws {
        let store = PrivacySourceStore(
            loadRaw: {
                #"{"ok":"invalid-but-json","weird":{"v":1,"hasPassword":"yes"},"bad":{"v":1,"hasPassword":true,"salt":null,"hash":"zz","iterations":60000},"free":{"v":1,"hasPassword":false}}"#
            },
            writeRaw: { _ in true }
        )
        let map = try store.load()
        XCTAssertEqual(map.count, 4)
        XCTAssertTrue(map["free"]?.canEnterWithoutPassword == true)
        for key in ["ok", "weird", "bad"] {
            let record = try XCTUnwrap(map[key])
            XCTAssertTrue(record.hasPassword)
            XCTAssertFalse(record.isWellFormed)
            XCTAssertFalse(record.canEnterWithoutPassword)
            XCTAssertFalse(record.verify(password: "anything"))
        }
    }

    func testTopLevelCorruptionThrowsReadFailureAndNeverOverwritesBytes() throws {
        let dir = makeTempDirectory()
        defer { cleanUp(dir) }
        let fileURL = dir.appendingPathComponent("privacy-sources.json")
        for corrupt in ["{broken", "[1,2,3]", "\"just a string\"", ""] {
            let bytes = Data(corrupt.utf8)
            // 空字符串等价于已删除墓碑语义返回空表；非空损坏内容必须抛错且不覆盖。
            try bytes.write(to: fileURL)
            let store = PrivacySourceStore(fileDirectory: dir)
            if corrupt.isEmpty {
                XCTAssertEqual(try store.load(), [:])
            } else {
                XCTAssertThrowsError(try store.load()) { error in
                    XCTAssertEqual(error as? PrivacySourceStoreError, .readFailed)
                }
            }
            XCTAssertEqual(try Data(contentsOf: fileURL), bytes)
        }

        // 底层读取抛错同样映射为 store 级读取失败，且不调用写闭包。
        let writeCounter = WriteCounter()
        let failingRead = PrivacySourceStore(
            loadRaw: { throw CocoaError(.fileReadNoSuchFile) },
            writeRaw: { _ in
                writeCounter.increment()
                return true
            })
        XCTAssertThrowsError(try failingRead.load())
        XCTAssertEqual(writeCounter.count, 0)
    }

    func testFailedWriteDoesNotChangeBackingDataOrCallerState() {
        final class BackendBox: @unchecked Sendable {
            var stored: String?
            var failWrites = false
            func write(_ value: String) -> Bool {
                if failWrites { return false }
                stored = value
                return true
            }
        }
        let box = BackendBox()
        let store = PrivacySourceStore(
            loadRaw: { box.stored },
            writeRaw: { value in box.write(value) }
        )
        XCTAssertTrue(store.save(["a": .passwordless()]))
        let goodSnapshot = try! store.load()

        let beforeFailedWrite = box.stored
        box.failWrites = true
        XCTAssertFalse(store.save(["b": .passwordless()]))
        // 底层未变，重新读取仍是旧表。
        XCTAssertEqual(try? store.load(), goodSnapshot)
        XCTAssertEqual(box.stored, beforeFailedWrite)
        XCTAssertNil((try? store.load())?["b"])
    }
}

private final class WriteCounter: @unchecked Sendable {
    private let lock = NSLock()
    private var value = 0
    var count: Int { lock.lock(); defer { lock.unlock() }; return value }
    func increment() { lock.lock(); value += 1; lock.unlock() }
}
