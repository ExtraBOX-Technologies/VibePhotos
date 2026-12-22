package tech.extrabox.vibephotos.localsend

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509ExtendedTrustManager

/**
 * This device's LocalSend identity: a key and a self-signed certificate. Other devices recognise us
 * by the certificate's SHA-256, so it is created once and kept.
 */
class Identity(val privateKey: PrivateKey, val certificate: X509Certificate) {
    val fingerprint: String = certificate.fingerprint()

    /** TLS that presents our certificate and accepts any well-formed one from the other side. */
    val serverContext: SSLContext by lazy { sslContext(expectedFingerprint = null) }

    /** TLS that refuses to talk to anyone but the holder of [expectedFingerprint], if given. */
    fun sslContext(expectedFingerprint: String?): SSLContext {
        return SSLContext.getInstance("TLS").apply {
            init(
                arrayOf(FixedKeyManager(privateKey, certificate)),
                arrayOf(FingerprintTrustManager(expectedFingerprint)),
                null,
            )
        }
    }

    fun save(file: File) {
        val store = KeyStore.getInstance(STORE_TYPE).apply {
            load(null, null)
            setKeyEntry(ALIAS, privateKey, STORE_PASSWORD, arrayOf(certificate))
        }
        val temporary = File(file.path + ".tmp")
        temporary.outputStream().use { store.store(it, STORE_PASSWORD) }
        check(temporary.renameTo(file)) { "Could not save the LocalSend identity" }
    }

    companion object {
        private const val ALIAS = "localsend"
        private const val STORE_TYPE = "PKCS12"

        // PKCS12 needs a password. The file is protected by the app's private storage, not by this.
        private val STORE_PASSWORD = "vibephotos".toCharArray()

        fun loadOrCreate(file: File): Identity {
            if (file.exists()) {
                runCatching { load(file) }
                    .getOrNull()
                    ?.takeIf { it.certificate.notAfter.toInstant().isAfter(Instant.now()) }
                    ?.let { return it }
            }
            return create().also { it.save(file) }
        }

        private fun load(file: File): Identity {
            val store = KeyStore.getInstance(STORE_TYPE)
            file.inputStream().use { store.load(it, STORE_PASSWORD) }
            return Identity(
                store.getKey(ALIAS, STORE_PASSWORD) as PrivateKey,
                store.getCertificate(ALIAS) as X509Certificate,
            )
        }

        fun create(now: Instant = Instant.now()): Identity {
            val keys = KeyPairGenerator.getInstance("EC").run {
                initialize(ECGenParameterSpec("secp256r1"))
                generateKeyPair()
            }
            val algorithm = Der.sequence(Der.oid(1, 2, 840, 10045, 4, 3, 2))
            val name = Der.sequence(
                Der.set(Der.sequence(Der.oid(2, 5, 4, 3), Der.utf8("VibePhotos"))),
            )
            val notACertificateAuthority = Der.sequence(
                Der.oid(2, 5, 29, 19),
                Der.boolean(true),
                Der.octets(Der.sequence()),
            )
            val body = Der.sequence(
                Der.explicit(0, Der.integer(BigInteger.valueOf(2))),
                Der.integer(BigInteger(SERIAL_BITS, SecureRandom()).add(BigInteger.ONE)),
                algorithm,
                name,
                Der.sequence(
                    Der.utcTime(now.minus(1, ChronoUnit.DAYS)),
                    Der.utcTime(now.plus(VALID_DAYS, ChronoUnit.DAYS)),
                ),
                name,
                keys.public.encoded,
                Der.explicit(3, Der.sequence(notACertificateAuthority)),
            )
            val signature = Signature.getInstance("SHA256withECDSA").run {
                initSign(keys.private)
                update(body)
                sign()
            }
            val encoded = Der.sequence(body, algorithm, Der.bits(signature))
            val certificate = CertificateFactory.getInstance("X.509")
                .generateCertificate(ByteArrayInputStream(encoded)) as X509Certificate
            return Identity(keys.private, certificate)
        }

        private const val SERIAL_BITS = 120
        private const val VALID_DAYS = 3650L
    }
}

fun X509Certificate.fingerprint(): String {
    return MessageDigest.getInstance("SHA-256").digest(encoded).toHex().uppercase()
}

fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

/**
 * LocalSend certificates are self-signed, so there is no authority to ask. A certificate has to be
 * in date and signed by its own key, and when we already know who we are calling, its fingerprint
 * has to match. The handshake fails otherwise, before anything about the files is sent.
 */
private class FingerprintTrustManager(private val expected: String?) : X509ExtendedTrustManager() {
    private fun check(chain: Array<out X509Certificate>?) {
        val certificate = chain?.firstOrNull() ?: throw CertificateException("No certificate")
        certificate.checkValidity()
        try {
            certificate.verify(certificate.publicKey)
        } catch (e: java.security.GeneralSecurityException) {
            throw CertificateException("Certificate is not signed by its own key", e)
        }
        if (expected != null && !certificate.fingerprint().equals(expected, ignoreCase = true)) {
            throw WrongDeviceException()
        }
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, type: String?) = check(chain)

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, type: String?) = check(chain)

    override fun checkClientTrusted(c: Array<out X509Certificate>?, t: String?, s: Socket?) = check(c)

    override fun checkServerTrusted(c: Array<out X509Certificate>?, t: String?, s: Socket?) = check(c)

    override fun checkClientTrusted(c: Array<out X509Certificate>?, t: String?, e: SSLEngine?) = check(c)

    override fun checkServerTrusted(c: Array<out X509Certificate>?, t: String?, e: SSLEngine?) = check(c)

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

class WrongDeviceException : CertificateException("The device answering is not the one expected")

/**
 * Always offers our one certificate. The stock key manager only offers certificates issued by an
 * authority the server names, and LocalSend servers name themselves, so it would offer nothing and
 * the server would hang up.
 */
private class FixedKeyManager(
    private val key: PrivateKey,
    private val certificate: X509Certificate,
) : X509ExtendedKeyManager() {
    private fun alias(type: String?): String? = ALIAS.takeIf { type == "EC" || type == "EC_EC" }

    override fun chooseClientAlias(types: Array<out String>?, i: Array<out Principal>?, s: Socket?) =
        types?.firstNotNullOfOrNull(::alias)

    override fun chooseEngineClientAlias(
        types: Array<out String>?,
        issuers: Array<out Principal>?,
        engine: SSLEngine?,
    ) = types?.firstNotNullOfOrNull(::alias)

    override fun chooseServerAlias(type: String?, i: Array<out Principal>?, s: Socket?) = alias(type)

    override fun chooseEngineServerAlias(
        type: String?,
        issuers: Array<out Principal>?,
        engine: SSLEngine?,
    ) = alias(type)

    override fun getClientAliases(type: String?, issuers: Array<out Principal>?) =
        alias(type)?.let { arrayOf(it) }

    override fun getServerAliases(type: String?, issuers: Array<out Principal>?) =
        alias(type)?.let { arrayOf(it) }

    override fun getCertificateChain(alias: String?) = arrayOf(certificate)

    override fun getPrivateKey(alias: String?) = key

    private companion object {
        const val ALIAS = "localsend"
    }
}

/** The few DER types an X.509 certificate needs. */
private object Der {
    private val utc = DateTimeFormatter.ofPattern("yyMMddHHmmss'Z'").withZone(ZoneOffset.UTC)

    private fun tagged(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(content.size + 6)
        out.write(tag)
        if (content.size < 0x80) {
            out.write(content.size)
        } else {
            val length = BigInteger.valueOf(content.size.toLong()).toByteArray()
                .dropWhile { it == 0.toByte() }
                .toByteArray()
            out.write(0x80 or length.size)
            out.write(length)
        }
        out.write(content)
        return out.toByteArray()
    }

    private fun join(parts: Array<out ByteArray>): ByteArray {
        return parts.fold(ByteArrayOutputStream()) { out, part -> out.apply { write(part) } }
            .toByteArray()
    }

    fun sequence(vararg parts: ByteArray) = tagged(0x30, join(parts))

    fun set(vararg parts: ByteArray) = tagged(0x31, join(parts))

    fun explicit(number: Int, content: ByteArray) = tagged(0xA0 or number, content)

    fun integer(value: BigInteger) = tagged(0x02, value.toByteArray())

    fun boolean(value: Boolean) = tagged(0x01, byteArrayOf(if (value) -1 else 0))

    fun octets(content: ByteArray) = tagged(0x04, content)

    fun bits(content: ByteArray) = tagged(0x03, byteArrayOf(0) + content)

    fun utf8(text: String) = tagged(0x0C, text.toByteArray())

    fun utcTime(time: Instant) = tagged(0x17, utc.format(time).toByteArray())

    fun oid(first: Int, second: Int, vararg rest: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(first * 40 + second)
        for (part in rest) {
            val groups = generateSequence(part) { it shr 7 }.takeWhile { it > 0 }.toList().reversed()
            groups.forEachIndexed { index, group ->
                out.write((group and 0x7F) or if (index < groups.lastIndex) 0x80 else 0)
            }
        }
        return tagged(0x06, out.toByteArray())
    }
}
