import Foundation

/// 单台服务器的本机隐私记录。键为源 id，存在独立本地存储中，不进 `SourceConfig`。
///
/// 故障关闭规则：仅 `v == 1 && hasPassword == false` 且记录结构合法时才算免密；
/// `hasPassword == true` 时必须同时有合法 16 字节盐、合法 32 字节哈希与合法迭代次数，
/// 任一缺失或越界都判为受保护损坏（永远是隐私源，且任何密码都校验不过）。
public struct PrivacySourceRecord: Codable, Sendable, Equatable {
    public var v: Int
    public var hasPassword: Bool
    public var salt: String?
    public var iterations: Int?
    public var hash: String?

    public init(v: Int = 1, hasPassword: Bool, salt: String? = nil,
                iterations: Int? = nil, hash: String? = nil) {
        self.v = v
        self.hasPassword = hasPassword
        self.salt = salt
        self.iterations = iterations
        self.hash = hash
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        v = try c.decodeIfPresent(Int.self, forKey: .v) ?? 0
        hasPassword = try c.decodeIfPresent(Bool.self, forKey: .hasPassword) ?? true
        salt = try c.decodeIfPresent(String.self, forKey: .salt)
        iterations = try c.decodeIfPresent(Int.self, forKey: .iterations)
        hash = try c.decodeIfPresent(String.self, forKey: .hash)
    }

    public static func passwordless() -> PrivacySourceRecord {
        PrivacySourceRecord(v: 1, hasPassword: false)
    }

    public static func corruptedSentinel() -> PrivacySourceRecord {
        PrivacySourceRecord(v: 1, hasPassword: true, salt: "corrupt",
                            iterations: 0, hash: "corrupt")
    }

    /// 构造密码记录；空密码返回免密记录，超长密码或参数非法返回 nil。
    public static func make(password: String,
                            iterations: Int = PrivacyPassword.defaultIterations) -> PrivacySourceRecord? {
        if password.isEmpty { return passwordless() }
        guard password.count <= PrivacyPassword.maxPasswordLength,
              iterations >= PrivacyPassword.minIterations,
              iterations <= PrivacyPassword.maxIterations else { return nil }
        let salt = PrivacyPassword.makeSalt()
        guard let hash = PrivacyPassword.hash(password: password, saltHex: salt,
                                              iterations: iterations) else { return nil }
        return PrivacySourceRecord(v: 1, hasPassword: true,
                                   salt: salt, iterations: iterations, hash: hash)
    }

    /// 盐 / 哈希 / 迭代次数的格式与区间是否全部合法。
    public var isWellFormed: Bool {
        guard v == 1 else { return false }
        if !hasPassword { return true }
        guard let salt, salt.count == PrivacyPassword.saltByteCount * 2,
              PrivacyPassword.hexBytes(salt)?.count == PrivacyPassword.saltByteCount else {
            return false
        }
        guard let hash, hash.count == PrivacyPassword.hashByteCount * 2,
              PrivacyPassword.hexBytes(hash)?.count == PrivacyPassword.hashByteCount else {
            return false
        }
        guard let iterations,
              iterations >= PrivacyPassword.minIterations,
              iterations <= PrivacyPassword.maxIterations else { return false }
        return true
    }

    /// 免密直进只允许版本与结构都合法的免密记录。
    public var canEnterWithoutPassword: Bool {
        isWellFormed && v == 1 && !hasPassword
    }

    /// 故障关闭校验：损坏记录恒不通过；只在后台线程调用（60,000 轮哈希有 CPU 开销）。
    public func verify(password: String) -> Bool {
        guard hasPassword, isWellFormed,
              let salt, let hash, let iterations else { return false }
        return PrivacyPassword.verify(password: password, saltHex: salt,
                                      iterations: iterations, expectedHashHex: hash)
    }
}
