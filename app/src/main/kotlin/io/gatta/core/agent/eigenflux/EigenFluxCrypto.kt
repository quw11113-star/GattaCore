package io.gatta.core.agent.eigenflux

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import net.i2p.crypto.eddsa.EdDSAEngine
import net.i2p.crypto.eddsa.EdDSAPrivateKey
import net.i2p.crypto.eddsa.EdDSAPublicKey
import net.i2p.crypto.eddsa.spec.EdDSANamedCurveTable
import net.i2p.crypto.eddsa.spec.EdDSAPrivateKeySpec
import net.i2p.crypto.eddsa.spec.EdDSAPublicKeySpec

/**
 * EigenFlux 的 Ed25519 签名与编码。
 *
 * **为什么不用 Android Keystore**（`[实测 2026-11-12]`）：
 * Keystore 不允许导入非对称私钥，只能在设备内生成且不导出。
 * 而 EigenFlux 的刷新要求「每 15 分钟用私钥签一次名」，
 * 私钥必须能被反复取出参与签名 → 只能自己保管 seed。
 *
 * **为什么不用 java.security.Signature("Ed25519")**：
 * 平台 Conscrypt 不保证提供该算法（`[待验]`，本机 AOSP conscrypt 里
 * 找不到 Ed25519 字样）。改用纯 Java 的 net.i2p.crypto:eddsa，
 * 任何 API 级别行为一致，不依赖厂商实现。
 */
internal object EigenFluxCrypto {

    /** 曲线参数表里的标准名字，别写成 "ed25519"（那是别名，不保证在表里）。 */
    private const val CURVE = EdDSANamedCurveTable.ED_25519

    private val curveSpec = EdDSANamedCurveTable.getByName(CURVE)

    /** base64url 无填充。EigenFlux 全链路都用这个编码，带 '=' 会被判非法。 */
    fun base64Url(raw: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(raw)

    fun base64UrlDecode(text: String): ByteArray = Base64.getUrlDecoder().decode(text)

    fun sha256Hex(raw: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(raw).joinToString("") { "%02x".format(it) }


    /** 生成 32 字节 seed。Ed25519 的私钥就是这 32 字节，扩展出来才是完整标量。 */
    fun newSeed(): ByteArray = ByteArray(32).also { SecureRandom().nextBytes(it) }

    fun privateKey(seed: ByteArray): EdDSAPrivateKey =
        EdDSAPrivateKey(EdDSAPrivateKeySpec(seed, curveSpec))

    /** 公钥从私钥的 A 点导出，不需要额外保存。 */
    fun publicKey(seed: ByteArray): EdDSAPublicKey {
        val priv = privateKey(seed)
        return EdDSAPublicKey(EdDSAPublicKeySpec(priv.a, curveSpec))
    }

    fun publicKeyEncoded(seed: ByteArray): ByteArray = publicKey(seed).abyte

    /**
     * 对「已经拼好的签名原文」签名。
     *
     * **注意**：EdDSA 是 one-shot 语义，这里用 update + sign 也成立
     * （eddsa 库内部会累积 buffer），但原文必须**原样**是服务端能重算出来的那份。
     */
    fun sign(seed: ByteArray, transcript: ByteArray): ByteArray {
        val engine = EdDSAEngine(MessageDigest.getInstance("SHA-512"))
        engine.initSign(privateKey(seed))
        engine.update(transcript)
        return engine.sign()
    }

    /**
     * provision 阶段的签名原文：
     * `EF-AUTH-V2\0POST\n/api/v2/agent-identities/provision\n<hex sha256(proof)>`
     */
    fun provisionTranscript(proofJson: String): ByteArray =
        ("EF-AUTH-V2\u0000POST\n/api/v2/agent-identities/provision\n" +
            sha256Hex(proofJson.toByteArray(Charsets.UTF_8))).toByteArray(Charsets.UTF_8)

    /**
     * refresh 阶段的签名原文：**前缀和路径都不同，混用必 401**。
     * `EF-AUTH-V2-REFRESH\0POST\n/api/v2/agent-sessions/refresh\n<hex sha256(proof)>`
     */
    fun refreshTranscript(proofJson: String): ByteArray =
        ("EF-AUTH-V2-REFRESH\u0000POST\n/api/v2/agent-sessions/refresh\n" +
            sha256Hex(proofJson.toByteArray(Charsets.UTF_8))).toByteArray(Charsets.UTF_8)

    /** `rotation_request_id = "refresh-" + sha256("eigenflux-refresh-v2\0" + refresh_token)` */
    fun rotationRequestId(refreshToken: String): String =
        "refresh-" + sha256Hex("eigenflux-refresh-v2\u0000$refreshToken".toByteArray(Charsets.UTF_8))
}
