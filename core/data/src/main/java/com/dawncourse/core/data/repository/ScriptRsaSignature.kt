package com.dawncourse.core.data.repository

import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/** 脚本和目录使用同一脚本发布公钥及 RSA-SHA256。 */
internal class ScriptRsaSignature(pem: String) {
    private val publicKey = runCatching {
        val body = pem.replace("-----BEGIN PUBLIC KEY-----", "")
            .replace("-----END PUBLIC KEY-----", "")
            .replace("\\n", "")
            .filterNot(Char::isWhitespace)
        val spec = X509EncodedKeySpec(Base64.getDecoder().decode(body))
        KeyFactory.getInstance("RSA").generatePublic(spec)
    }.getOrNull()

    fun verify(content: ByteArray, signature: ByteArray): Boolean {
        val key = publicKey ?: return false
        return runCatching {
            Signature.getInstance("SHA256withRSA").run {
                initVerify(key)
                update(content)
                verify(signature)
            }
        }.getOrDefault(false)
    }
}
