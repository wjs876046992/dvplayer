import Foundation
import Security

public enum PrivacySourceStoreError: Error, LocalizedError, Sendable {
    case readFailed

    public var errorDescription: String? {
        switch self {
        case .readFailed: return "隐私记录读取失败"
        }
    }
}

/// 隐私记录的独立本地存储：整表 `[String: PrivacySourceRecord]` 编码成一个 JSON
/// 字符串存在单一固定键（Keychain）或单个 JSON 文件（0600 原子替换）里。
///
/// 不复用 `LocalSecretStore.load`（缺键会写墓碑）与 `keychainSave`（先删后加）：
/// - Keychain 自带 upsert（先 Add，遇重复改 Update），带不可同步与解锁后可读属性；
/// - 文件分支直接读写专用 `privacy-sources.json`（无墓碑、无内存缓存残留）；
/// - 顶层 JSON 损坏或底层读取异常抛 `PrivacySourceStoreError.readFailed`，绝不返回空表
///   更绝不回写覆盖坏文件；空表写成 `"{}"`（非空字符串），不删键。
public final class PrivacySourceStore: @unchecked Sendable {
    public static let defaultFileName = "privacy-sources.json"
    public static let keychainService = "com.dvplayer.privacy"
    public static let keychainAccount = "privacy_sources_v1"

    private let lock = NSLock()
    private let loadRaw: @Sendable () throws -> String?
    private let writeRaw: @Sendable (String) -> Bool

    /// 默认存储：按 `LocalSecretStore.useFileFallback` 选文件分支或 Keychain 分支。
    public convenience init() {
        self.init(useFileFallback: LocalSecretStore.useFileFallback,
                  directory: AppSettings.directory)
    }

    public convenience init(useFileFallback: Bool, directory: URL) {
        if useFileFallback {
            self.init(fileDirectory: directory)
        } else {
            self.init(
                loadRaw: {
                    try Self.keychainRead(service: Self.keychainService,
                                          account: Self.keychainAccount)
                },
                writeRaw: {
                    Self.keychainUpsert(service: Self.keychainService,
                                        account: Self.keychainAccount, value: $0)
                }
            )
        }
    }

    /// 指定目录的文件后端（测试与生产 `useFileFallback` 分支共用同一套读写代码）。
    public init(fileDirectory: URL, fileName: String = PrivacySourceStore.defaultFileName) {
        let url = fileDirectory.appendingPathComponent(fileName)
        self.loadRaw = {
            let fm = FileManager.default
            guard fm.fileExists(atPath: url.path) else { return nil }
            let data = try Data(contentsOf: url)
            guard let text = String(data: data, encoding: .utf8) else {
                throw PrivacySourceStoreError.readFailed
            }
            return text
        }
        self.writeRaw = { value in
            Self.writeFileAtomically(value, to: url, directory: fileDirectory)
        }
    }

    /// 闭包后端（供故障注入单测与自定义存储复用）。`loadRaw` 返回 nil 表示不存在。
    public init(loadRaw: @escaping @Sendable () throws -> String?,
         writeRaw: @escaping @Sendable (String) -> Bool) {
        self.loadRaw = loadRaw
        self.writeRaw = writeRaw
    }

    /// 读取整表。文件/键不存在或空墓碑串返回空字典；顶层损坏/读异常抛错。
    /// 单条 value 非法时保留原 key 并替换为受保护损坏哨兵，绝不漏掉该源。
    public func load() throws -> [String: PrivacySourceRecord] {
        lock.lock()
        defer { lock.unlock() }
        let raw: String?
        do {
            raw = try loadRaw()
        } catch {
            throw PrivacySourceStoreError.readFailed
        }
        guard let raw, !raw.isEmpty else { return [:] }
        guard let data = raw.data(using: .utf8),
              let top = try? JSONDecoder().decode([String: PrivacyJSONValue].self, from: data) else {
            throw PrivacySourceStoreError.readFailed
        }
        let decoder = JSONDecoder()
        let encoder = JSONEncoder()
        var map: [String: PrivacySourceRecord] = [:]
        map.reserveCapacity(top.count)
        for (key, value) in top {
            guard let valueData = try? encoder.encode(value),
                  let record = try? decoder.decode(PrivacySourceRecord.self, from: valueData),
                  record.isWellFormed else {
                map[key] = .corruptedSentinel()
                continue
            }
            map[key] = record
        }
        return map
    }

    /// 整表覆盖写。空字典写 `"{}"`；底层写失败返回 false，由调用方保证不改内存快照。
    @discardableResult
    public func save(_ map: [String: PrivacySourceRecord]) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        guard let data = try? encoder.encode(map),
              let text = String(data: data, encoding: .utf8), !text.isEmpty else { return false }
        return writeRaw(text)
    }

    // MARK: - 文件原子写（0600）

    private static func writeFileAtomically(_ text: String, to url: URL,
                                           directory: URL) -> Bool {
        guard let data = text.data(using: .utf8), !data.isEmpty else { return false }
        let fm = FileManager.default
        do {
            try fm.createDirectory(at: directory, withIntermediateDirectories: true)
            let tmp = directory.appendingPathComponent(".\(url.lastPathComponent).\(UUID().uuidString).tmp")
            do {
                guard fm.createFile(atPath: tmp.path, contents: nil,
                                    attributes: [.posixPermissions: 0o600]) else {
                    throw CocoaError(.fileWriteUnknown)
                }
                try data.write(to: tmp, options: [])
                try fm.setAttributes([.posixPermissions: 0o600], ofItemAtPath: tmp.path)
                if fm.fileExists(atPath: url.path) {
                    _ = try fm.replaceItemAt(url, withItemAt: tmp)
                } else {
                    try fm.moveItem(at: tmp, to: url)
                }
                try fm.setAttributes([.posixPermissions: 0o600], ofItemAtPath: url.path)
            } catch {
                try? fm.removeItem(at: tmp)
                throw error
            }
            return true
        } catch {
            return false
        }
    }

    // MARK: - Keychain 安全 upsert

    private static func keychainBaseQuery(service: String, account: String) -> [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
            kSecAttrSynchronizable as String: false,
        ]
    }

    private static func keychainRead(service: String, account: String) throws -> String? {
        var query = keychainBaseQuery(service: service, account: account)
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &result)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess, let data = result as? Data,
              let text = String(data: data, encoding: .utf8) else {
            throw PrivacySourceStoreError.readFailed
        }
        return text
    }

    private static func keychainUpsert(service: String, account: String, value: String) -> Bool {
        guard !value.isEmpty, let data = value.data(using: .utf8) else { return false }
        let query = keychainBaseQuery(service: service, account: account)
        var addAttributes = query
        addAttributes[kSecValueData as String] = data
        addAttributes[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlock
        let addStatus = SecItemAdd(addAttributes as CFDictionary, nil)
        if addStatus == errSecSuccess { return true }
        if addStatus == errSecDuplicateItem {
            let update: [String: Any] = [kSecValueData as String: data]
            return SecItemUpdate(query as CFDictionary, update as CFDictionary) == errSecSuccess
        }
        return false
    }
}

/// 纯 Swift 的 JSON 值盒子：避免 `JSONSerialization.data` 对顶层 fragment 抛 ObjC 异常，
/// 同时能把任意单条 value 安全还原成 JSON Data 再逐条解码校验。
private enum PrivacyJSONValue: Codable {
    case object([String: PrivacyJSONValue])
    case array([PrivacyJSONValue])
    case string(String)
    case integer(Int)
    case number(Double)
    case bool(Bool)
    case null

    init(from decoder: Decoder) throws {
        let c = try decoder.singleValueContainer()
        if c.decodeNil() { self = .null; return }
        if let b = try? c.decode(Bool.self) { self = .bool(b); return }
        if let i = try? c.decode(Int.self) { self = .integer(i); return }
        if let n = try? c.decode(Double.self) { self = .number(n); return }
        if let s = try? c.decode(String.self) { self = .string(s); return }
        if let a = try? c.decode([PrivacyJSONValue].self) { self = .array(a); return }
        if let o = try? c.decode([String: PrivacyJSONValue].self) { self = .object(o); return }
        throw DecodingError.dataCorruptedError(in: c, debugDescription: "Unsupported JSON value")
    }

    func encode(to encoder: Encoder) throws {
        var c = encoder.singleValueContainer()
        switch self {
        case .object(let o): try c.encode(o)
        case .array(let a): try c.encode(a)
        case .string(let s): try c.encode(s)
        case .integer(let i): try c.encode(i)
        case .number(let n): try c.encode(n)
        case .bool(let b): try c.encode(b)
        case .null: try c.encodeNil()
        }
    }
}
