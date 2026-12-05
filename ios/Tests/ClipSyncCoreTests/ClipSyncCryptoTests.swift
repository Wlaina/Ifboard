import CryptoKit
import Foundation
import XCTest
@testable import ClipSyncCore

/// 期望值原样移植自安卓 `ClipSyncCryptoTest.kt`（全部由 Windows 端 `ClipSyncCrypto.cs` 生成）：三端必须逐字节一致
final class ClipSyncCryptoTests: XCTestCase {
    private let secret = Data((0..<15).map { UInt8(($0 * 17 + 3) & 0xff) })

    private func hexUpper(_ data: Data) -> String {
        data.map { String(format: "%02X", $0) }.joined()
    }

    private func unhex(_ string: String) -> Data {
        let chars = Array(string)
        var data = Data(capacity: chars.count / 2)
        var i = 0
        while i + 1 < chars.count {
            let byteStr = String(chars[i...(i + 1)])
            data.append(UInt8(byteStr, radix: 16)!)
            i += 2
        }
        return data
    }

    func testPairingCodeMatchesWindows() {
        let code = PairingCode.format(secret)
        XCTAssertEqual("0CA2-ADJ7-B1MQ-N2WW-NPZC-ZR7H", code)
        // 大小写、横线、空格、O/0、I/L/1 混用都能识别
        XCTAssertEqual(secret, PairingCode.parse(code))
        XCTAssertEqual(secret, PairingCode.parse(" 0ca2adj7 b1mqn2ww npzczr7h "))
        XCTAssertEqual(secret, PairingCode.parse("OCA2-ADJ7-B1MQ-N2WW-NPZC-ZR7H"))
        XCTAssertEqual(secret, PairingCode.parse("OCA2-ADJ7-BIMQ-N2WW-NPZC-ZR7H"))
        XCTAssertEqual(secret, PairingCode.parse("OCA2-ADJ7-BLMQ-N2WW-NPZC-ZR7H"))
        XCTAssertNil(PairingCode.parse("0CA2-ADJ7-B1MQ-N2WW-NPZC"))
        XCTAssertNil(PairingCode.parse("0CA2-ADJ7-B1MQ-N2WW-NPZC-ZR7U"))
        // 随机生成的码也能往返
        for _ in 0..<50 {
            let s = PairingCode.generate()
            XCTAssertEqual(s, PairingCode.parse(PairingCode.format(s)))
        }
    }

    func testKeysMatchWindows() throws {
        let keys = try ClipSyncKeys.fromSecret(secret)
        XCTAssertEqual("19980869ED74495FF209492E28400B29E40687836C6B9492957CB3AB29DFBBFB", hexUpper(keys.enc))
        XCTAssertEqual("C9C57A9342236E4A8DDCACDF9EEF35D9C5ACAF5F78B8C7FC33EF6E870BE450F3", hexUpper(keys.disc))
        XCTAssertEqual("04FB9F1857E575853BAE6D94FF04756BEEC2FE7EE8558FCE2AEADE7D683E539E", hexUpper(keys.auth))
        XCTAssertEqual("24ae4794", keys.fingerprint)
    }

    /// Cloudflare 中转房间号、文件存储钥匙与访问口令：与安卓 ClipSyncKeys、Windows ClipSyncKeys 逐字节一致
    func testRelayRoomMatchesAndroidAndWindows() throws {
        let keys = try ClipSyncKeys.fromSecret(secret)
        XCTAssertEqual("57ce4094e169bdf37441538c8f2c4374a930478cf9491f942365a6ee3a647ccb", keys.room)
        XCTAssertEqual(64, keys.room.count)
        XCTAssertEqual("2b0317e10f5f14ce33792ca01cc96d44737daf07699c8483c9da6bdd68763148", ClipSyncCrypto.hexLower(keys.store))
        XCTAssertEqual(32, keys.store.count)
        XCTAssertEqual("9e993e188e56ae66c1a0369770f626fa47eca3ed0125d21e65efe2e7bb02ac13", keys.token)
        XCTAssertEqual(64, keys.token.count)
        let other = try ClipSyncKeys.fromSecret(PairingCode.generate())
        XCTAssertNotEqual(keys.room, other.room)
        XCTAssertNotEqual(keys.store, other.store)
        XCTAssertNotEqual(keys.token, other.token)
    }

    func testHandshakeMatchesWindows() throws {
        let keys = try ClipSyncKeys.fromSecret(secret)
        let a = Data((0..<ClipHandshake.aLen).map { UInt8($0 & 0xff) })
        let b = Data((0..<ClipHandshake.bLen).map { UInt8((255 - $0) & 0xff) })
        let z = Data(repeating: 0x11, count: 32)

        XCTAssertEqual(
            "636F2A469B298BD7D14DEE41596ADA475BDD0D5D378527B15A035F8F38F8BEA0",
            hexUpper(ClipHandshake.macC(auth: keys.auth, a: a, bPrefix: Data(b.prefix(85))))
        )
        XCTAssertEqual(
            "2D7371C4286E545E4A1BBCFF545B12905B46CD4273DA12D221177B846CE82E08",
            hexUpper(ClipHandshake.macS(auth: keys.auth, a: a, b: b))
        )
        let (c2s, s2c) = ClipHandshake.sessionKeys(auth: keys.auth, z: z, a: a, b: b)
        XCTAssertEqual("10EE877495DE2675CCFE4E93CC34123F50E733EE35D554D2CEB8DEDA03E06CD7", hexUpper(c2s))
        XCTAssertEqual("1B755C348D971631F2E2C2957090DEFFC9374306139AA9324BE1343780F96727", hexUpper(s2c))

        let ch = SecureChannel(sendKey: c2s, recvKey: s2c)
        XCTAssertEqual(
            "C365DB63D0F7EB9E7D5F6C79395E16952D1557A808",
            hexUpper(try ch.seal(Data("hello".utf8)))
        )
        XCTAssertEqual(
            "E7ACFBD7248AA23D7BD37D4C3694BDE64388BEE099",
            hexUpper(try ch.seal(Data("world".utf8)))
        )
        // 电脑那一侧（收发钥匙对调）按顺序能解开
        let pc = SecureChannel(sendKey: s2c, recvKey: c2s)
        XCTAssertEqual("hello", String(data: pc.open(unhex("C365DB63D0F7EB9E7D5F6C79395E16952D1557A808"))!, encoding: .utf8))
        XCTAssertEqual("world", String(data: pc.open(unhex("E7ACFBD7248AA23D7BD37D4C3694BDE64388BEE099"))!, encoding: .utf8))
    }

    func testEcdhMatchesWindows() throws {
        let q1 = unhex("047630F47D3969DF8F8C2081829ED69C71CC9BEB4FCAE38A142655A8E9F307987060A06060ECD0EEBF4DDAF3AEEB3E555062A558EBCCA906DD2760D839932A1867")
        let q2 = unhex("04F5187FA9E7D602031B668D5AC675F23F57D9BBE70E9E53B428AF87E7FB6520C9A41E223DCFCA5F785B059520DE7D5C08F242E043DC76E5893ADF545B4E15D28D")
        let d1 = unhex("6F2EC9441E27825A6E3CDC02C3A2E20EC2CB27C54CF602316F8D3D1DBA80A914")
        let kp1 = try P256.KeyAgreement.PrivateKey(rawRepresentation: d1)
        XCTAssertEqual(q1, ClipHandshake.encodePub(kp1))
        XCTAssertEqual(
            "58DBEF74D3CD2335A24EF7B2BF9ED84F21C9D755104B15F9A9F201B31861560D",
            hexUpper(try ClipHandshake.agree(privateKey: kp1, peerPub: q2))
        )
    }

    func testChannelRejectsReplayReorderAndTamper() throws {
        let k1 = Data(repeating: 1, count: 32)
        let k2 = Data(repeating: 2, count: 32)
        let phone = SecureChannel(sendKey: k1, recvKey: k2)
        let pc = SecureChannel(sendKey: k2, recvKey: k1)
        let f0 = try phone.seal(Data("a".utf8))
        let f1 = try phone.seal(Data("b".utf8))
        XCTAssertNil(pc.open(f1)) // 乱序
        XCTAssertNotNil(pc.open(f0))
        XCTAssertNil(pc.open(f0)) // 重放
        var bad = f1
        bad[0] ^= 1
        XCTAssertNil(pc.open(bad)) // 篡改
        XCTAssertNotNil(pc.open(f1))
        // 反方向用另一把钥匙：自己发的帧不能被反射回来当成对方的
        XCTAssertNil(SecureChannel(sendKey: k1, recvKey: k1).open(try SecureChannel(sendKey: k2, recvKey: k1).seal(Data("x".utf8))))
    }

    func testCloudSealRoundTripAndTamper() throws {
        let keys = try ClipSyncKeys.fromSecret(secret)
        let body = Data((0..<5000).map { UInt8($0 % 251) })
        let msg = ClipMessage.of("clip", fields: ["id": "x", "ts": Int64(42)], body: body)
        var sealed = try ClipSyncCrypto.seal(key: keys.enc, plain: msg.encode())
        let opened = try XCTUnwrap(ClipSyncCrypto.open(key: keys.enc, sealed: sealed))
        let back = try XCTUnwrap(ClipMessage.decode(opened))
        XCTAssertEqual(42, back.long("ts"))
        XCTAssertEqual(body, back.body)

        sealed[sealed.count / 2] ^= 1
        XCTAssertNil(ClipSyncCrypto.open(key: keys.enc, sealed: sealed))

        let other = try ClipSyncKeys.fromSecret(PairingCode.generate())
        XCTAssertNil(ClipSyncCrypto.open(key: other.enc, sealed: try ClipSyncCrypto.seal(key: keys.enc, plain: msg.encode())))
    }

    func testBatchEncodeDecodeRoundTrip() {
        let m1 = ClipMessage.of("clip", fields: ["id": "a1", "mime": "text/plain", "ts": Int64(100)], body: Data("第一条".utf8))
        let m2 = ClipMessage.of("clip", fields: ["id": "a2", "mime": "text/plain", "ts": Int64(200)], body: Data("second line\nwith newline".utf8))
        let batch = ClipMessage.encodeBatch([m1, m2])
        let decoded = ClipMessage.decodeBatch(batch)
        XCTAssertEqual(decoded.count, 2)
        XCTAssertEqual(decoded[0].str("id"), "a1")
        XCTAssertEqual(String(data: decoded[0].body, encoding: .utf8), "第一条")
        XCTAssertEqual(decoded[1].str("id"), "a2")
        XCTAssertEqual(String(data: decoded[1].body, encoding: .utf8), "second line\nwith newline")
    }
}
