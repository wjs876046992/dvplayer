import XCTest
import DvCore

/// 本地隐私密码的多轮加盐 SHA-256、固定向量与常量时间比较。
final class PrivacyPasswordTests: XCTestCase {
    private let saltHex = "000102030405060708090a0b0c0d0e0f"

    func testSaltGenerationProduces16ByteHexAndUniqueValues() {
        let a = PrivacyPassword.makeSalt()
        let b = PrivacyPassword.makeSalt()
        XCTAssertEqual(a.count, 32)
        XCTAssertEqual(PrivacyPassword.hexBytes(a)?.count, 16)
        XCTAssertNotEqual(a, b)
        XCTAssertNotNil(PrivacyPassword.hexBytes(a))
    }

    func testFixedSaltAndRoundCountMatchesFixedVector() {
        // 向量由标准 SHA-256 独立计算：SHA256(salt + utf8(password)) 起，再哈希 99 次。
        let hash100 = PrivacyPassword.hash(password: "abcd", saltHex: saltHex, iterations: 100)
        XCTAssertEqual(hash100,
                       "5c94f52a6a6034557a08de1e2d5c430d6398c2f4e5051de1be95c936a79425c0")

        let hash1 = PrivacyPassword.hash(password: "abcd", saltHex: saltHex, iterations: 1)
        XCTAssertEqual(hash1,
                       "972e0a7c5d0879d4051dcd2d4d9dd4348f977b14190bc90bb7ec7628832d8ce6")
    }

    func testDifferentPasswordsAndSaltsProduceDifferentHashes() {
        let h1 = PrivacyPassword.hash(password: "abcd", saltHex: saltHex, iterations: 100)
        let h2 = PrivacyPassword.hash(password: "abcf", saltHex: saltHex, iterations: 100)
        let h3 = PrivacyPassword.hash(
            password: "abcd", saltHex: "ffffffffffffffffffffffffffffffff", iterations: 100)
        XCTAssertNotNil(h1)
        XCTAssertNotEqual(h1, h2)
        XCTAssertNotEqual(h1, h3)
    }

    func testVerifyIsExactStringNoTrimAndCaseSensitive() {
        let iterations = PrivacyPassword.minIterations
        guard let hash = PrivacyPassword.hash(password: "abcd", saltHex: saltHex,
                                              iterations: iterations) else {
            return XCTFail("hash should succeed")
        }
        XCTAssertTrue(PrivacyPassword.verify(password: "abcd", saltHex: saltHex,
                                             iterations: iterations, expectedHashHex: hash))
        XCTAssertFalse(PrivacyPassword.verify(password: "abcd ", saltHex: saltHex,
                                              iterations: iterations, expectedHashHex: hash))
        XCTAssertFalse(PrivacyPassword.verify(password: " abcd", saltHex: saltHex,
                                              iterations: iterations, expectedHashHex: hash))
        XCTAssertFalse(PrivacyPassword.verify(password: "Abcd", saltHex: saltHex,
                                              iterations: iterations, expectedHashHex: hash))
        XCTAssertFalse(PrivacyPassword.verify(password: "", saltHex: saltHex,
                                              iterations: iterations, expectedHashHex: hash))
    }

    func testConstantTimeEqualsByteComparison() {
        let a: [UInt8] = Array(repeating: 7, count: 32)
        var b = a
        XCTAssertTrue(PrivacyPassword.constantTimeEquals(a, b))
        b[31] ^= 0x01
        XCTAssertFalse(PrivacyPassword.constantTimeEquals(a, b))
        b = a
        b[0] ^= 0x80
        XCTAssertFalse(PrivacyPassword.constantTimeEquals(a, b))
        XCTAssertFalse(PrivacyPassword.constantTimeEquals(a, [1, 2]))
    }

    func testCorruptHashInputsFailClosed() {
        let goodHash = PrivacyPassword.hash(
            password: "abcd", saltHex: saltHex, iterations: PrivacyPassword.minIterations)!
        // 非法盐 hex / 奇数长度盐 / 空盐 / 错误哈希长度 / 轮数越界一律失败。
        XCTAssertFalse(PrivacyPassword.verify(password: "abcd", saltHex: "zzzz",
                                              iterations: 1000, expectedHashHex: goodHash))
        XCTAssertFalse(PrivacyPassword.verify(password: "abcd", saltHex: "abc",
                                              iterations: 1000, expectedHashHex: goodHash))
        XCTAssertFalse(PrivacyPassword.verify(password: "abcd", saltHex: "",
                                              iterations: 1000, expectedHashHex: goodHash))
        XCTAssertFalse(PrivacyPassword.verify(password: "abcd", saltHex: saltHex,
                                              iterations: 0, expectedHashHex: goodHash))
        XCTAssertFalse(PrivacyPassword.verify(password: "abcd", saltHex: saltHex,
                                              iterations: 999, expectedHashHex: goodHash))
        XCTAssertFalse(PrivacyPassword.verify(password: "abcd", saltHex: saltHex,
                                              iterations: 1_000_001, expectedHashHex: goodHash))
        XCTAssertFalse(PrivacyPassword.verify(password: "abcd", saltHex: saltHex,
                                              iterations: 1000, expectedHashHex: "abcd"))
    }

    func testPasswordLengthLimit256Characters() {
        let ok = String(repeating: "a", count: 256)
        let tooLong = String(repeating: "a", count: 257)
        XCTAssertNotNil(PrivacyPassword.hash(password: ok, saltHex: saltHex, iterations: 100))
        XCTAssertNil(PrivacyPassword.hash(password: tooLong, saltHex: saltHex, iterations: 100))
    }
}
