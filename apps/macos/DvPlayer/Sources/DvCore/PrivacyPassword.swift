import Foundation
import CryptoKit
import Security

/// 本地隐私密码的多轮加盐 SHA-256 与常量时间比较。
///
/// 算法约定：`digest = SHA256(saltBytes + passwordUTF8)`，随后再做
/// `iterations - 1` 次 `digest = SHA256(digest)`，共执行 `iterations` 轮哈希。
/// 密码按原字符串 UTF-8 编码参与计算（不去首尾空格）；密码本身绝不落盘或写日志。
public enum PrivacyPassword {
    public static let defaultIterations = 60_000
    public static let minIterations = 1_000
    public static let maxIterations = 1_000_000
    public static let saltByteCount = 16
    public static let hashByteCount = 32
    public static let maxPasswordLength = 256

    /// 16 字节随机盐的小写 hex（32 个 hex 字符）。
    public static func makeSalt() -> String {
        var bytes = [UInt8](repeating: 0, count: saltByteCount)
        let status = SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes)
        if status != errSecSuccess {
            // 系统随机源不可用时退回 UUID 随机字节（同样 16 字节）。
            var uuid = UUID().uuid
            withUnsafeBytes(of: &uuid) { raw in
                for i in 0..<saltByteCount { bytes[i] = raw[i] }
            }
        }
        return hexString(bytes)
    }

    /// 计算多轮加盐哈希并返回 64 字符小写 hex；盐非法或轮数非正时返回 nil。
    /// `iterations` 由调用方约束业务区间，纯函数允许测试传小轮数。
    public static func hash(password: String, saltHex: String, iterations: Int) -> String? {
        guard iterations > 0, password.count <= maxPasswordLength,
              let saltBytes = hexBytes(saltHex), !saltBytes.isEmpty else { return nil }
        var input = Data(saltBytes)
        input.append(Data(password.utf8))
        var digest = Array(SHA256.hash(data: input))
        if iterations > 1 {
            for _ in 1..<iterations {
                digest = Array(SHA256.hash(data: Data(digest)))
            }
        }
        return hexString(digest)
    }

    /// 固定 32 字节逐字节比较：循环走完整个摘要长度，不提前退出。
    public static func constantTimeEquals(_ lhs: [UInt8], _ rhs: [UInt8]) -> Bool {
        guard lhs.count == rhs.count else { return false }
        var diff: UInt8 = 0
        for i in lhs.indices {
            diff |= lhs[i] ^ rhs[i]
        }
        return diff == 0
    }

    /// 校验密码：迭代次数必须在合法区间内，且摘要严格匹配。
    public static func verify(password: String, saltHex: String,
                              iterations: Int, expectedHashHex: String) -> Bool {
        guard iterations >= minIterations, iterations <= maxIterations,
              let expectedBytes = hexBytes(expectedHashHex),
              expectedBytes.count == hashByteCount,
              let actualHex = hash(password: password, saltHex: saltHex, iterations: iterations),
              let actualBytes = hexBytes(actualHex) else { return false }
        return constantTimeEquals(actualBytes, expectedBytes)
    }

    public static func hexString(_ bytes: [UInt8]) -> String {
        let digits = Array("0123456789abcdef".utf8)
        var out = [UInt8]()
        out.reserveCapacity(bytes.count * 2)
        for byte in bytes {
            out.append(digits[Int(byte >> 4)])
            out.append(digits[Int(byte & 0x0f)])
        }
        return String(decoding: out, as: UTF8.self)
    }

    public static func hexString(_ data: Data) -> String {
        hexString(Array(data))
    }

    /// 严格 hex 解码：只接受偶数长度的 0-9/a-f/A-F 字符，不接受空格或 `0x` 前缀。
    public static func hexBytes(_ hex: String) -> [UInt8]? {
        let chars = Array(hex.utf8)
        guard chars.count % 2 == 0, !chars.isEmpty else { return nil }
        func nibble(_ byte: UInt8) -> UInt8? {
            switch byte {
            case 48...57: return byte - 48
            case 97...102: return byte - 87
            case 65...70: return byte - 55
            default: return nil
            }
        }
        var out = [UInt8]()
        out.reserveCapacity(chars.count / 2)
        var i = 0
        while i < chars.count {
            guard let high = nibble(chars[i]), let low = nibble(chars[i + 1]) else { return nil }
            out.append((high << 4) | low)
            i += 2
        }
        return out
    }
}
