package com.dawncourse.feature.transfer.transport.lan

import java.math.BigInteger
import java.net.InetAddress
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import javax.security.auth.x500.X500Principal

/** 每次展示配对码都使用新的内存密钥和证书，进程退出时也不会留下密钥库条目。 */
internal class LanTlsIdentity(
    random: SecureRandom,
    address: InetAddress = InetAddress.getLoopbackAddress(),
    now: Instant = Instant.now(),
) {
    val fingerprint: ByteArray
    val context: SSLContext

    init {
        val key = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"), random)
        }.generateKeyPair()
        val certificate = lanCertificate(key.public.encoded, address, now, random) { body ->
            Signature.getInstance("SHA256withECDSA").run {
                initSign(key.private, random)
                update(body)
                sign()
            }
        }
        fingerprint = LanWire.sha256(certificate.encoded)
        val password = CharArray(0)
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setKeyEntry("dawn", key.private, password, arrayOf(certificate))
        }
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(store, password)
        }
        context = SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, random) }
    }
}

/** 配对串里的 SHA-256 是唯一信任锚。默认 CA、系统代理和主机名都不参与授权。 */
internal fun pinnedLanContext(fingerprint: ByteArray): SSLContext {
    require(fingerprint.size == LanPairing.DIGEST_BYTES)
    val trust = object : X509TrustManager {
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            throw CertificateException("Unexpected LAN client certificate")
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            val leaf = chain?.singleOrNull() ?: throw CertificateException("Expected one LAN certificate")
            if (!MessageDigest.isEqual(fingerprint, LanWire.sha256(leaf.encoded))) {
                throw CertificateException("LAN certificate fingerprint mismatch")
            }
            // 临时信任的存续由一次性令牌和单调计时的服务截止控制，双方设备时间无需同步。
        }
    }
    return SSLContext.getInstance("TLS").apply { init(null, arrayOf<TrustManager>(trust), null) }
}

internal fun lanTlsSocket(context: SSLContext, raw: Socket, client: Boolean): SSLSocket {
    // 已连接的 Socket 使用数字对端地址。关闭原始 Socket 可以打断握手和阻塞读写。
    val socket = context.socketFactory.createSocket(raw, raw.inetAddress.hostAddress, raw.port, true) as SSLSocket
    try {
        socket.useClientMode = client
        socket.enabledProtocols = socket.supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }.toTypedArray()
        // 启用 HTTPS 端点识别算法，与 SHA-256 指纹固定共同校验证书 IP SAN。
        val sslParams = socket.sslParameters
        sslParams.endpointIdentificationAlgorithm = "HTTPS"
        socket.sslParameters = sslParams
        return socket
    } catch (failure: Exception) {
        runCatching { socket.close() }
        throw failure
    }
}

/** 仅编码自签名 X.509 v3 证书的固定结构，携带绑定 IP 的 SAN 扩展。 */
private fun lanCertificate(
    publicKey: ByteArray,
    address: InetAddress,
    now: Instant,
    random: SecureRandom,
    sign: (ByteArray) -> ByteArray,
): X509Certificate {
    // ecdsa-with-SHA256 的 AlgorithmIdentifier 不携带参数。
    val algorithm = byteArrayOf(0x30, 0x0a, 0x06, 0x08, 0x2a, 0x86.toByte(), 0x48,
        0xce.toByte(), 0x3d, 0x04, 0x03, 0x02)
    // X.509 v3 版本号：context-specific [0] EXPLICIT INTEGER 2。
    val versionV3 = der(0xa0, der(0x02, byteArrayOf(0x02)))
    val name = X500Principal("CN=Dawn LAN").encoded
    val serial = BigInteger(127, random).setBit(126).toByteArray()
    val validity = der(0x30, derTime(now.minusSeconds(600)) + derTime(now.plusSeconds(600)))
    // SubjectAltName 扩展（OID 2.5.29.17），写入绑定地址对应的 IP SAN 供 HTTPS 端点识别核验。
    val sanOid = byteArrayOf(0x06, 0x03, 0x55, 0x1d, 0x11)
    val sanValue = der(0x04, der(0x30, der(0x87, address.address)))
    val extensions = der(0xa3, der(0x30, der(0x30, sanOid + sanValue)))
    val body = der(0x30, versionV3 + der(0x02, serial) + algorithm + name + validity + name + publicKey + extensions)
    val certificate = der(0x30, body + algorithm + der(0x03, byteArrayOf(0) + sign(body)))
    return CertificateFactory.getInstance("X.509").generateCertificate(certificate.inputStream()) as X509Certificate
}

private fun derTime(instant: Instant): ByteArray {
    val time = instant.atOffset(ZoneOffset.UTC)
    val utc = time.year in 1950..2049
    val format = if (utc) "yyMMddHHmmss'Z'" else "uuuuMMddHHmmss'Z'"
    val text = DateTimeFormatter.ofPattern(format, Locale.ROOT).format(time)
    return der(if (utc) 0x17 else 0x18, text.toByteArray(Charsets.US_ASCII))
}

private fun der(tag: Int, value: ByteArray): ByteArray {
    require(value.size <= 65535)
    val size = value.size.toByte()
    val header = when (value.size) {
        in 0..127 -> byteArrayOf(tag.toByte(), size)
        in 128..255 -> byteArrayOf(tag.toByte(), 0x81.toByte(), size)
        else -> byteArrayOf(tag.toByte(), 0x82.toByte(), (value.size ushr 8).toByte(), size)
    }
    return header + value
}
