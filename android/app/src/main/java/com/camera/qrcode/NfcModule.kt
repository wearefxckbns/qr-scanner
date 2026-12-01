package com.camera.qrcode

import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.IsoDep
import android.util.Base64
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod
import org.json.JSONObject
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.EllipticCurve
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * NFC reader for contactless cards.
 *
 * Generic tags: returns UID and technology list.
 * eMRTD cards (such as CCCD): reads EF.CardAccess, then authenticates
 * with PACE (ECDH generic mapping, AES or 3DES) when the card offers
 * it, falling back to BAC (Basic Access Control). Both follow
 * ICAO Doc 9303. After authentication it reads EF.COM, DG1, DG2 and
 * EF.SOD under secure messaging.
 *
 * The MRZ password is built from document number, date of birth and
 * expiry date supplied by the caller.
 */
class NfcModule(reactContext: ReactApplicationContext) :
    ReactContextBaseJavaModule(reactContext) {

    private var pendingPromise: Promise? = null
    private var mrzInfo: String? = null
    private val random = SecureRandom()

    override fun getName(): String = "NfcReader"

    @ReactMethod
    fun isAvailable(promise: Promise) {
        val adapter = NfcAdapter.getDefaultAdapter(reactApplicationContext)
        val result = JSONObject()
        result.put("supported", adapter != null)
        result.put("enabled", adapter?.isEnabled == true)
        promise.resolve(result.toString())
    }

    @ReactMethod
    fun readCard(documentNumber: String, dateOfBirth: String, expiryDate: String, promise: Promise) {
        val activity = currentActivity
        if (activity == null) {
            promise.reject("NO_ACTIVITY", "No foreground activity")
            return
        }
        val adapter = NfcAdapter.getDefaultAdapter(reactApplicationContext)
        if (adapter == null) {
            promise.reject("NFC_UNSUPPORTED", "This device has no NFC")
            return
        }
        if (!adapter.isEnabled) {
            promise.reject("NFC_DISABLED", "NFC is turned off")
            return
        }
        mrzInfo = buildMrzInfo(documentNumber, dateOfBirth, expiryDate)
        pendingPromise = promise
        val flags = NfcAdapter.FLAG_READER_NFC_A or
            NfcAdapter.FLAG_READER_NFC_B or
            NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK
        adapter.enableReaderMode(activity, { tag -> onTag(tag) }, flags, null)
    }

    @ReactMethod
    fun stop(promise: Promise) {
        disableReader()
        pendingPromise?.reject("NFC_CANCELLED", "NFC reading cancelled")
        pendingPromise = null
        promise.resolve(null)
    }

    private fun disableReader() {
        val activity = currentActivity ?: return
        NfcAdapter.getDefaultAdapter(reactApplicationContext)?.disableReaderMode(activity)
    }

    private fun onTag(tag: Tag) {
        val promise = pendingPromise ?: return
        pendingPromise = null
        disableReader()
        Thread {
            try {
                val result = readTag(tag)
                promise.resolve(result.toString())
            } catch (error: Exception) {
                promise.reject("NFC_READ_FAILED", error.message ?: "NFC read failed")
            }
        }.start()
    }

    private fun readTag(tag: Tag): JSONObject {
        val result = JSONObject()
        result.put("uid", tag.id.joinToString("") { "%02X".format(it) })
        result.put("techs", tag.techList.joinToString(",") { it.substringAfterLast('.') })
        val isoDep = IsoDep.get(tag)
        if (isoDep == null) {
            result.put("emrtd", false)
            return result
        }
        isoDep.connect()
        try {
            isoDep.timeout = 5000
            val channel = Channel(isoDep)
            val cardAccess = runCatching {
                channel.selectFile(byteArrayOf(0x01, 0x1C))
                channel.readFile()
            }.getOrNull()
            val paceInfos = if (cardAccess != null) parsePaceInfos(cardAccess) else emptyList()
            if (paceInfos.isNotEmpty()) {
                result.put("paceOids", paceInfos.joinToString(",") { it.oid })
            }
            val info = mrzInfo ?: throw IllegalStateException("MRZ data missing")
            channel.selectApplication(EMRTD_AID)
            var session: Session? = null
            var authMethod = "BAC"
            val paceInfo = paceInfos.firstOrNull { it.ecdh }
            if (paceInfo != null) {
                session = runCatching { pace(channel, paceInfo, info) }
                    .onSuccess { authMethod = "PACE" }
                    .getOrNull()
            }
            if (session == null) {
                session = bac(channel, info)
                authMethod = "BAC"
            }
            result.put("emrtd", true)
            result.put("auth", authMethod)
            val com = readProtected(channel, session, byteArrayOf(0x01, 0x1E))
            result.put("com", com.joinToString("") { "%02X".format(it) })
            val dg1 = readProtected(channel, session, byteArrayOf(0x01, 0x01))
            result.put("dg1Mrz", extractMrz(dg1))
            val dg2 = readProtected(channel, session, byteArrayOf(0x01, 0x02))
            val image = extractFaceImage(dg2)
            if (image != null) {
                result.put("dg2ImageBase64", Base64.encodeToString(image, Base64.NO_WRAP))
                result.put("dg2ImageBytes", image.size)
            }
            val sod = readProtected(channel, session, byteArrayOf(0x01, 0x1D))
            result.put("sodBytes", sod.size)
            result.put("sodSha256", sha256Hex(sod))
            return result
        } finally {
            runCatching { isoDep.close() }
        }
    }

    // ---- secure messaging session ----

    private enum class SmKind { DES3, AES }

    private class Session(
        val kind: SmKind,
        val encKey: ByteArray,
        val macKey: ByteArray,
        val ssc: ByteArray,
    ) {
        fun incrementSsc() {
            for (i in ssc.indices.reversed()) {
                ssc[i] = (ssc[i] + 1).toByte()
                if (ssc[i] != 0x00.toByte()) break
            }
        }

        val blockSize: Int get() = if (kind == SmKind.AES) 16 else 8
    }

    private fun readProtected(channel: Channel, session: Session, fid: ByteArray): ByteArray {
        smTransceive(channel, session, byteArrayOf(0x00, 0xA4.toByte(), 0x02, 0x0C), fid, null)
        val header = smTransceive(
            channel, session,
            byteArrayOf(0x00, 0xB0.toByte(), 0x00, 0x00), null, 4,
        )
        val total = tlvTotalLength(header)
        var out = header.copyOf()
        var offset = out.size
        while (offset < total) {
            val want = minOf(0xE0, total - offset)
            val chunk = smTransceive(
                channel, session,
                byteArrayOf(0x00, 0xB0.toByte(), (offset shr 8).toByte(), offset.toByte()),
                null, want,
            )
            if (chunk.isEmpty()) break
            out += chunk
            offset += chunk.size
        }
        return out
    }

    private fun smTransceive(
        channel: Channel,
        session: Session,
        header: ByteArray,
        data: ByteArray?,
        le: Int?,
    ): ByteArray {
        session.incrementSsc()
        val maskedHeader = header.copyOf()
        maskedHeader[0] = (maskedHeader[0].toInt() or 0x0C).toByte()
        val objects = mutableListOf<ByteArray>()
        if (data != null) {
            val encrypted = smEncrypt(session, pad(data, session.blockSize))
            objects += byteArrayOf(0x87.toByte()) + berLength(encrypted.size + 1) +
                byteArrayOf(0x01) + encrypted
        }
        if (le != null) {
            objects += byteArrayOf(0x97.toByte(), 0x01, le.toByte())
        }
        val macInput = session.ssc + pad(maskedHeader, session.blockSize) +
            objects.fold(ByteArray(0)) { acc, item -> acc + item }
        val mac = smMac(session, macInput)
        val body = objects.fold(ByteArray(0)) { acc, item -> acc + item } +
            byteArrayOf(0x8E.toByte(), 0x08) + mac
        val apdu = maskedHeader + byteArrayOf(body.size.toByte()) + body + byteArrayOf(0x00)
        val response = channel.transceive(apdu)
        return smUnwrap(session, response)
    }

    private fun smUnwrap(session: Session, response: ByteArray): ByteArray {
        requireOk(response)
        val body = response.copyOfRange(0, response.size - 2)
        session.incrementSsc()
        var dataObject: ByteArray? = null
        var statusObject: ByteArray? = null
        var macObject: ByteArray? = null
        var index = 0
        while (index < body.size) {
            val tag = body[index]
            val (length, headerSize) = readBerLength(body, index + 1)
            val value = body.copyOfRange(index + 1 + headerSize, index + 1 + headerSize + length)
            when (tag) {
                0x87.toByte() -> dataObject = body.copyOfRange(index, index + 1 + headerSize + length)
                0x99.toByte() -> statusObject = body.copyOfRange(index, index + 1 + headerSize + length)
                0x8E.toByte() -> macObject = value
            }
            index += 1 + headerSize + length
        }
        val mac = macObject ?: throw IllegalStateException("Missing SM MAC")
        val macInput = session.ssc +
            (dataObject ?: ByteArray(0)) + (statusObject ?: ByteArray(0))
        require(smMac(session, macInput).contentEquals(mac)) { "SM MAC mismatch" }
        val data = dataObject ?: return ByteArray(0)
        val (length, headerSize) = readBerLength(data, 1)
        val cipherText = data.copyOfRange(1 + headerSize + 1, 1 + headerSize + length)
        return unpad(smDecrypt(session, cipherText))
    }

    private fun smEncrypt(session: Session, data: ByteArray): ByteArray = when (session.kind) {
        SmKind.DES3 -> tripleDes(session.encKey, data, Cipher.ENCRYPT_MODE)
        SmKind.AES -> aesCbc(session.encKey, aesEcb(session.encKey, session.ssc), data, Cipher.ENCRYPT_MODE)
    }

    private fun smDecrypt(session: Session, data: ByteArray): ByteArray = when (session.kind) {
        SmKind.DES3 -> tripleDes(session.encKey, data, Cipher.DECRYPT_MODE)
        SmKind.AES -> aesCbc(session.encKey, aesEcb(session.encKey, session.ssc), data, Cipher.DECRYPT_MODE)
    }

    private fun smMac(session: Session, data: ByteArray): ByteArray = when (session.kind) {
        SmKind.DES3 -> retailMac(session.macKey, data)
        SmKind.AES -> aesCmac(session.macKey, data).copyOf(8)
    }

    // ---- BAC (ICAO Doc 9303, 3DES) ----

    private fun bac(channel: Channel, mrzInfo: String): Session {
        val kSeed = sha1(mrzInfo.toByteArray(Charsets.US_ASCII)).copyOf(16)
        val kEnc = deriveDesKey(kSeed, 1)
        val kMac = deriveDesKey(kSeed, 2)
        val challenge = channel.transceive(byteArrayOf(0x00, 0x84.toByte(), 0x00, 0x00, 0x08))
        val rndIcc = dataOf(challenge)
        require(rndIcc.size == 8) { "Bad GET CHALLENGE response" }
        val rndIfd = ByteArray(8).also { random.nextBytes(it) }
        val kIfd = ByteArray(16).also { random.nextBytes(it) }
        val s = rndIfd + rndIcc + kIfd
        val eIfd = tripleDes(kEnc, s, Cipher.ENCRYPT_MODE)
        val mIfd = retailMac(kMac, eIfd)
        val authApdu = byteArrayOf(0x00, 0x82.toByte(), 0x00, 0x00, 0x28) + eIfd + mIfd + byteArrayOf(0x28)
        val authResponse = dataOf(channel.transceive(authApdu))
        require(authResponse.size == 40) { "Bad EXTERNAL AUTHENTICATE response" }
        val eIcc = authResponse.copyOfRange(0, 32)
        val mIcc = authResponse.copyOfRange(32, 40)
        require(retailMac(kMac, eIcc).contentEquals(mIcc)) { "BAC response MAC mismatch" }
        val r = tripleDes(kEnc, eIcc, Cipher.DECRYPT_MODE)
        require(r.copyOfRange(0, 8).contentEquals(rndIcc)) { "BAC RND.ICC mismatch" }
        require(r.copyOfRange(8, 16).contentEquals(rndIfd)) { "BAC RND.IFD mismatch" }
        val kIcc = r.copyOfRange(16, 32)
        val sessionSeed = ByteArray(16) { (kIfd[it].toInt() xor kIcc[it].toInt()).toByte() }
        val ssc = rndIcc.copyOfRange(4, 8) + rndIfd.copyOfRange(4, 8)
        return Session(SmKind.DES3, deriveDesKey(sessionSeed, 1), deriveDesKey(sessionSeed, 2), ssc)
    }

    // ---- PACE (ICAO Doc 9303-11, ECDH generic mapping) ----

    private class PaceInfo(val oid: String, val oidBytes: ByteArray, val paramId: Int?, val ecdh: Boolean, val aesKeyBits: Int)

    private fun parsePaceInfos(cardAccess: ByteArray): List<PaceInfo> {
        val infos = mutableListOf<PaceInfo>()
        fun walk(data: ByteArray) {
            var index = 0
            while (index < data.size) {
                var tag = data[index].toInt() and 0xFF
                var tagSize = 1
                if (tag and 0x1F == 0x1F) {
                    tag = (tag shl 8) or (data[index + 1].toInt() and 0xFF)
                    tagSize = 2
                }
                val (length, lengthSize) = readBerLength(data, index + tagSize)
                val valueStart = index + tagSize + lengthSize
                val value = data.copyOfRange(valueStart, valueStart + length)
                if (tag == 0x30) {
                    val oid = findOid(value)
                    if (oid != null && oid.first.startsWith(PACE_OID_PREFIX)) {
                        val paramId = findIntegerAfterOid(value)
                        val last = oid.first.substringAfterLast('.').toIntOrNull() ?: -1
                        val ecdh = last in intArrayOf(2, 4, 5, 6, 8, 10, 11, 12)
                        val aesBits = when (last) {
                            3, 4, 9, 10 -> 128
                            5, 11 -> 192
                            6, 12 -> 256
                            else -> 0
                        }
                        infos += PaceInfo(oid.first, oid.second, paramId, ecdh, aesBits)
                    }
                    walk(value)
                }
                index = valueStart + length
            }
        }
        walk(cardAccess)
        return infos
    }

    private fun findOid(data: ByteArray): Pair<String, ByteArray>? {
        var index = 0
        while (index < data.size) {
            val tag = data[index].toInt() and 0xFF
            val (length, lengthSize) = readBerLength(data, index + 1)
            val value = data.copyOfRange(index + 1 + lengthSize, index + 1 + lengthSize + length)
            if (tag == 0x06) return decodeOid(value) to value
            index += 1 + lengthSize + length
        }
        return null
    }

    private fun findIntegerAfterOid(data: ByteArray): Int? {
        var seenOid = false
        var seenVersion = false
        var index = 0
        while (index < data.size) {
            val tag = data[index].toInt() and 0xFF
            val (length, lengthSize) = readBerLength(data, index + 1)
            val value = data.copyOfRange(index + 1 + lengthSize, index + 1 + lengthSize + length)
            if (tag == 0x06) seenOid = true
            if (tag == 0x02 && seenOid) {
                if (!seenVersion) {
                    seenVersion = true
                } else {
                    return value.fold(0) { acc, byte -> (acc shl 8) or (byte.toInt() and 0xFF) }
                }
            }
            index += 1 + lengthSize + length
        }
        return null
    }

    private fun pace(channel: Channel, info: PaceInfo, mrzInfo: String): Session {
        val curveName = curveNameForParam(info.paramId ?: 13)
            ?: throw IllegalStateException("Unsupported PACE domain parameters")
        val aes = info.aesKeyBits > 0
        val keyBits = if (aes) info.aesKeyBits else 128
        val password = mrzInfo.toByteArray(Charsets.US_ASCII)
        val kPi = paceKdf(password, 3, keyBits, aes)

        // MSE:Set AT
        val mseData = byteArrayOf(0x80.toByte()) + berLength(info.oidBytes.size) + info.oidBytes +
            byteArrayOf(0x83.toByte(), 0x01, 0x01) +
            if (info.paramId != null) byteArrayOf(0x84.toByte(), 0x01, info.paramId.toByte()) else ByteArray(0)
        requireOk(channel.transceive(
            byteArrayOf(0x00, 0x22, 0xC1.toByte(), 0xA4.toByte(), mseData.size.toByte()) + mseData,
        ))

        // Step 1: encrypted nonce
        val step1 = generalAuthenticate(channel, byteArrayOf(0x7C, 0x00), chained = true)
        val encryptedNonce = dynamicAuthData(step1, 0x80)
        val nonceBytes = if (aes) {
            aesCbc(kPi, ByteArray(16), encryptedNonce, Cipher.DECRYPT_MODE)
        } else {
            tripleDes(kPi, encryptedNonce, Cipher.DECRYPT_MODE)
        }
        val nonce = BigInteger(1, nonceBytes)

        val params = ecParams(curveName)
        val curve = params.curve
        val fieldSize = (curve.field.fieldSize + 7) / 8

        // Step 2: mapping
        val mappingPrivate = randomScalar(params.order)
        val mappingPublic = scalarMultiply(curve, params.generator, mappingPrivate)
        val step2 = generalAuthenticate(
            channel,
            dynamicAuthRequest(0x81, encodePoint(mappingPublic, fieldSize)),
            chained = true,
        )
        val cardMappingPublic = decodePoint(dynamicAuthData(step2, 0x82), fieldSize)
        val sharedMapping = scalarMultiply(curve, cardMappingPublic, mappingPrivate)
        val mappedGenerator = pointAdd(
            curve,
            scalarMultiply(curve, params.generator, nonce.mod(params.order)),
            sharedMapping,
        )

        // Step 3: ephemeral key agreement on the mapped generator
        val ephemeralPrivate = randomScalar(params.order)
        val ephemeralPublic = scalarMultiply(curve, mappedGenerator, ephemeralPrivate)
        val step3 = generalAuthenticate(
            channel,
            dynamicAuthRequest(0x83, encodePoint(ephemeralPublic, fieldSize)),
            chained = true,
        )
        val cardEphemeralPublic = decodePoint(dynamicAuthData(step3, 0x84), fieldSize)
        val sharedSecret = scalarMultiply(curve, cardEphemeralPublic, ephemeralPrivate)
        val sharedBytes = toFixedBytes(sharedSecret.affineX, fieldSize)

        val encKey = paceKdf(sharedBytes, 1, keyBits, aes)
        val macKey = paceKdf(sharedBytes, 2, keyBits, aes)

        // Step 4: mutual authentication tokens
        val tokenInputIcc = authTokenInput(info.oidBytes, encodePoint(cardEphemeralPublic, fieldSize))
        val tokenIfd = paceMac(macKey, aes, tokenInputIcc)
        val step4 = generalAuthenticate(
            channel,
            dynamicAuthRequest(0x85, tokenIfd),
            chained = false,
        )
        val tokenIcc = dynamicAuthData(step4, 0x86)
        val tokenInputIfd = authTokenInput(info.oidBytes, encodePoint(ephemeralPublic, fieldSize))
        require(paceMac(macKey, aes, tokenInputIfd).contentEquals(tokenIcc)) { "PACE token mismatch" }

        return if (aes) {
            Session(SmKind.AES, encKey, macKey, ByteArray(16))
        } else {
            Session(SmKind.DES3, encKey, macKey, ByteArray(8))
        }
    }

    private fun generalAuthenticate(channel: Channel, data: ByteArray, chained: Boolean): ByteArray {
        val cla = if (chained) 0x10 else 0x00
        val apdu = byteArrayOf(cla.toByte(), 0x86.toByte(), 0x00, 0x00, data.size.toByte()) + data + byteArrayOf(0x00)
        return dataOf(channel.transceive(apdu))
    }

    private fun dynamicAuthRequest(tag: Int, value: ByteArray): ByteArray {
        val inner = byteArrayOf(tag.toByte()) + berLength(value.size) + value
        return byteArrayOf(0x7C) + berLength(inner.size) + inner
    }

    private fun dynamicAuthData(response: ByteArray, wantedTag: Int): ByteArray {
        val outer = findTlv(response, 0x7C) ?: throw IllegalStateException("Missing dynamic authentication data")
        return findTlv(outer, wantedTag) ?: throw IllegalStateException("Missing PACE step data")
    }

    private fun authTokenInput(oidBytes: ByteArray, publicKey: ByteArray): ByteArray {
        val inner = byteArrayOf(0x06) + berLength(oidBytes.size) + oidBytes +
            byteArrayOf(0x86.toByte()) + berLength(publicKey.size) + publicKey
        return byteArrayOf(0x7F, 0x49) + berLength(inner.size) + inner
    }

    private fun paceMac(macKey: ByteArray, aes: Boolean, data: ByteArray): ByteArray =
        if (aes) aesCmac(macKey, data).copyOf(8) else retailMac(macKey, data)

    private fun paceKdf(input: ByteArray, counter: Int, keyBits: Int, aes: Boolean): ByteArray {
        val counterBytes = byteArrayOf(0, 0, 0, counter.toByte())
        if (!aes) {
            val seed = sha1(input + counterBytes).copyOf(16)
            return ByteArray(24) { index ->
                val byte = seed[index % 16].toInt()
                val parity = Integer.bitCount(byte and 0xFE) % 2
                ((byte and 0xFE) or (1 - parity)).toByte()
            }
        }
        val digest = if (keyBits <= 128) {
            sha1(input + counterBytes)
        } else {
            MessageDigest.getInstance("SHA-256").digest(input + counterBytes)
        }
        return digest.copyOf(keyBits / 8)
    }

    private fun curveNameForParam(paramId: Int): String? = when (paramId) {
        8 -> "secp192r1"
        9 -> "brainpoolP192r1"
        10 -> "secp224r1"
        11 -> "brainpoolP224r1"
        12 -> "secp256r1"
        13 -> "brainpoolP256r1"
        14 -> "brainpoolP320r1"
        15 -> "secp384r1"
        16 -> "brainpoolP384r1"
        17 -> "brainpoolP512r1"
        18 -> "secp521r1"
        else -> null
    }

    private fun ecParams(curveName: String): ECParameterSpec {
        val generator = KeyPairGenerator.getInstance("EC")
        generator.initialize(ECGenParameterSpec(curveName), random)
        val publicKey = generator.generateKeyPair().public as ECPublicKey
        return publicKey.params
    }

    private fun randomScalar(order: BigInteger): BigInteger {
        while (true) {
            val candidate = BigInteger(order.bitLength(), random)
            if (candidate.signum() > 0 && candidate < order) return candidate
        }
    }

    private fun encodePoint(point: ECPoint, fieldSize: Int): ByteArray =
        byteArrayOf(0x04) + toFixedBytes(point.affineX, fieldSize) + toFixedBytes(point.affineY, fieldSize)

    private fun decodePoint(bytes: ByteArray, fieldSize: Int): ECPoint {
        require(bytes.size == 1 + 2 * fieldSize && bytes[0] == 0x04.toByte()) { "Bad EC point" }
        val x = BigInteger(1, bytes.copyOfRange(1, 1 + fieldSize))
        val y = BigInteger(1, bytes.copyOfRange(1 + fieldSize, bytes.size))
        return ECPoint(x, y)
    }

    private fun toFixedBytes(value: BigInteger, size: Int): ByteArray {
        val raw = value.toByteArray()
        val out = ByteArray(size)
        val source = if (raw.size > size) raw.copyOfRange(raw.size - size, raw.size) else raw
        source.copyInto(out, size - source.size)
        return out
    }

    private fun scalarMultiply(curve: EllipticCurve, point: ECPoint, scalar: BigInteger): ECPoint {
        var result = ECPoint.POINT_INFINITY
        var addend = point
        var k = scalar
        while (k.signum() > 0) {
            if (k.testBit(0)) result = pointAdd(curve, result, addend)
            addend = pointAdd(curve, addend, addend)
            k = k.shiftRight(1)
        }
        return result
    }

    private fun pointAdd(curve: EllipticCurve, p: ECPoint, q: ECPoint): ECPoint {
        if (p == ECPoint.POINT_INFINITY) return q
        if (q == ECPoint.POINT_INFINITY) return p
        val prime = (curve.field as java.security.spec.ECFieldFp).p
        val x1 = p.affineX
        val y1 = p.affineY
        val x2 = q.affineX
        val y2 = q.affineY
        if (x1 == x2 && (y1.add(y2)).mod(prime).signum() == 0) return ECPoint.POINT_INFINITY
        val slope = if (p == q) {
            val numerator = x1.multiply(x1).multiply(BigInteger.valueOf(3)).add(curve.a)
            numerator.multiply(y1.multiply(BigInteger.valueOf(2)).modInverse(prime)).mod(prime)
        } else {
            y2.subtract(y1).multiply(x2.subtract(x1).modInverse(prime)).mod(prime)
        }
        val x3 = slope.multiply(slope).subtract(x1).subtract(x2).mod(prime)
        val y3 = slope.multiply(x1.subtract(x3)).subtract(y1).mod(prime)
        return ECPoint(x3, y3)
    }

    // ---- APDU channel ----

    private class Channel(private val isoDep: IsoDep) {
        fun transceive(apdu: ByteArray): ByteArray = isoDep.transceive(apdu)

        fun selectApplication(aid: ByteArray) {
            val response = transceive(byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x0C, aid.size.toByte()) + aid)
            requireOk(response)
        }

        fun selectFile(fid: ByteArray) {
            val response = transceive(byteArrayOf(0x00, 0xA4.toByte(), 0x02, 0x0C, 0x02) + fid)
            requireOk(response)
        }

        fun readFile(): ByteArray {
            val header = dataOf(transceive(byteArrayOf(0x00, 0xB0.toByte(), 0x00, 0x00, 0x04)))
            val total = tlvTotalLength(header)
            var out = header.copyOf()
            var offset = out.size
            while (offset < total) {
                val want = minOf(0xE0, total - offset)
                val chunk = dataOf(
                    transceive(
                        byteArrayOf(0x00, 0xB0.toByte(), (offset shr 8).toByte(), offset.toByte(), want.toByte()),
                    ),
                )
                if (chunk.isEmpty()) break
                out += chunk
                offset += chunk.size
            }
            return out
        }
    }

    // ---- crypto helpers ----

    private fun deriveDesKey(seed: ByteArray, counter: Int): ByteArray {
        val input = seed + byteArrayOf(0, 0, 0, counter.toByte())
        val key = sha1(input).copyOf(16)
        return ByteArray(24) { index ->
            val byte = key[index % 16].toInt()
            val parity = Integer.bitCount(byte and 0xFE) % 2
            ((byte and 0xFE) or (1 - parity)).toByte()
        }
    }

    private fun tripleDes(key: ByteArray, data: ByteArray, mode: Int): ByteArray {
        val cipher = Cipher.getInstance("DESede/CBC/NoPadding")
        cipher.init(mode, SecretKeySpec(key, "DESede"), IvParameterSpec(ByteArray(8)))
        return cipher.doFinal(data)
    }

    private fun aesCbc(key: ByteArray, iv: ByteArray, data: ByteArray, mode: Int): ByteArray {
        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        cipher.init(mode, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(data)
    }

    private fun aesEcb(key: ByteArray, block: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/ECB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
        return cipher.doFinal(block)
    }

    private fun aesCmac(key: ByteArray, data: ByteArray): ByteArray {
        val zero = ByteArray(16)
        val l = aesEcb(key, zero)
        val k1 = cmacSubkey(l)
        val k2 = cmacSubkey(k1)
        val blockCount = maxOf(1, (data.size + 15) / 16)
        val lastComplete = data.isNotEmpty() && data.size % 16 == 0
        var x = ByteArray(16)
        for (block in 0 until blockCount - 1) {
            val chunk = data.copyOfRange(block * 16, block * 16 + 16)
            x = aesEcb(key, xor(x, chunk))
        }
        val lastBlock = ByteArray(16)
        val remaining = data.size - (blockCount - 1) * 16
        if (lastComplete) {
            data.copyInto(lastBlock, 0, (blockCount - 1) * 16, blockCount * 16)
            x = xor(x, xor(lastBlock, k1))
        } else {
            if (remaining > 0) data.copyInto(lastBlock, 0, (blockCount - 1) * 16, data.size)
            lastBlock[remaining] = 0x80.toByte()
            x = xor(x, xor(lastBlock, k2))
        }
        return aesEcb(key, x)
    }

    private fun cmacSubkey(block: ByteArray): ByteArray {
        val out = ByteArray(16)
        var carry = 0
        for (i in 15 downTo 0) {
            val value = block[i].toInt() and 0xFF
            out[i] = ((value shl 1) or carry).toByte()
            carry = value shr 7
        }
        if (carry == 1) out[15] = (out[15].toInt() xor 0x87).toByte()
        return out
    }

    private fun xor(a: ByteArray, b: ByteArray): ByteArray =
        ByteArray(a.size) { (a[it].toInt() xor b[it].toInt()).toByte() }

    private fun retailMac(key: ByteArray, data: ByteArray): ByteArray {
        val padded = pad(data, 8)
        val k1 = SecretKeySpec(key.copyOfRange(0, 8), "DES")
        val k2 = SecretKeySpec(key.copyOfRange(8, 16), "DES")
        var block = ByteArray(8)
        var offset = 0
        while (offset < padded.size) {
            val input = ByteArray(8) { (block[it].toInt() xor padded[offset + it].toInt()).toByte() }
            block = des(k1, input, Cipher.ENCRYPT_MODE)
            offset += 8
        }
        block = des(k2, block, Cipher.DECRYPT_MODE)
        return des(k1, block, Cipher.ENCRYPT_MODE)
    }

    private fun des(key: SecretKeySpec, data: ByteArray, mode: Int): ByteArray {
        val cipher = Cipher.getInstance("DES/ECB/NoPadding")
        cipher.init(mode, key)
        return cipher.doFinal(data)
    }

    private fun pad(data: ByteArray, blockSize: Int): ByteArray {
        val padding = blockSize - (data.size % blockSize)
        val out = ByteArray(data.size + padding)
        data.copyInto(out)
        out[data.size] = 0x80.toByte()
        return out
    }

    private fun unpad(data: ByteArray): ByteArray {
        var end = data.size
        while (end > 0 && data[end - 1] == 0x00.toByte()) end--
        require(end > 0 && data[end - 1] == 0x80.toByte()) { "Bad ISO7816 padding" }
        return data.copyOfRange(0, end - 1)
    }

    // ---- TLV helpers ----

    private fun berLength(length: Int): ByteArray = when {
        length < 0x80 -> byteArrayOf(length.toByte())
        length <= 0xFF -> byteArrayOf(0x81.toByte(), length.toByte())
        else -> byteArrayOf(0x82.toByte(), (length shr 8).toByte(), length.toByte())
    }

    private fun readBerLength(data: ByteArray, offset: Int): Pair<Int, Int> {
        val first = data[offset].toInt() and 0xFF
        return when {
            first < 0x80 -> first to 1
            first == 0x81 -> (data[offset + 1].toInt() and 0xFF) to 2
            first == 0x82 -> (((data[offset + 1].toInt() and 0xFF) shl 8) or
                (data[offset + 2].toInt() and 0xFF)) to 3
            else -> throw IllegalStateException("Unsupported BER length")
        }
    }

    private fun findTlv(data: ByteArray, wantedTag: Int): ByteArray? {
        var index = 0
        while (index < data.size) {
            var tag = data[index].toInt() and 0xFF
            var tagSize = 1
            if (tag and 0x1F == 0x1F) {
                tag = (tag shl 8) or (data[index + 1].toInt() and 0xFF)
                tagSize = 2
            }
            val (length, lengthSize) = readBerLength(data, index + tagSize)
            val valueStart = index + tagSize + lengthSize
            val value = data.copyOfRange(valueStart, valueStart + length)
            if (tag == wantedTag) return value
            val nested = findTlv(value, wantedTag)
            if (nested != null) return nested
            index = valueStart + length
        }
        return null
    }

    private fun extractMrz(dg1: ByteArray): String {
        val mrz = findTlv(dg1, 0x5F1F) ?: return ""
        return String(mrz, Charsets.US_ASCII)
    }

    private fun extractFaceImage(dg2: ByteArray): ByteArray? = findTlv(dg2, 0x5F2E)

    private fun decodeOid(bytes: ByteArray): String {
        val first = bytes[0].toInt() and 0xFF
        val parts = mutableListOf(first / 40, first % 40)
        var value = 0
        for (i in 1 until bytes.size) {
            val byte = bytes[i].toInt() and 0xFF
            value = (value shl 7) or (byte and 0x7F)
            if (byte and 0x80 == 0) {
                parts += value
                value = 0
            }
        }
        return parts.joinToString(".")
    }

    // ---- misc helpers ----

    private fun buildMrzInfo(documentNumber: String, dateOfBirth: String, expiryDate: String): String {
        val doc = documentNumber.uppercase().filter { it.isLetterOrDigit() || it == '<' }
        val paddedDoc = doc.padEnd(9, '<')
        val dob = dateOfBirth.filter { it.isDigit() }.takeLast(6).padStart(6, '0')
        val expiry = expiryDate.filter { it.isDigit() }.takeLast(6).padStart(6, '0')
        return paddedDoc + checkDigit(paddedDoc) + dob + checkDigit(dob) + expiry + checkDigit(expiry)
    }

    private fun checkDigit(value: String): Char {
        val weights = intArrayOf(7, 3, 1)
        var sum = 0
        value.forEachIndexed { index, ch ->
            val digit = when {
                ch.isDigit() -> ch - '0'
                ch.isLetter() -> ch - 'A' + 10
                else -> 0
            }
            sum += digit * weights[index % 3]
        }
        return '0' + (sum % 10)
    }

    private fun sha1(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-1").digest(data)

    private fun sha256Hex(data: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(data)
            .joinToString("") { "%02x".format(it) }

    companion object {
        private val EMRTD_AID = byteArrayOf(0xA0.toByte(), 0x00, 0x00, 0x02, 0x47, 0x10, 0x01)
        private const val PACE_OID_PREFIX = "0.4.0.127.0.7.2.2.4"

        private fun dataOf(response: ByteArray): ByteArray {
            requireOk(response)
            return response.copyOfRange(0, response.size - 2)
        }

        private fun requireOk(response: ByteArray) {
            require(response.size >= 2) { "Empty card response" }
            val sw = response.copyOfRange(response.size - 2, response.size)
            require(sw[0] == 0x90.toByte() && sw[1] == 0x00.toByte()) {
                "Card error ${"%02X%02X".format(sw[0], sw[1])}"
            }
        }

        private fun tlvTotalLength(header: ByteArray): Int {
            val first = header[1].toInt() and 0xFF
            val (length, headerSize) = when {
                first < 0x80 -> first to 1
                first == 0x81 -> (header[2].toInt() and 0xFF) to 2
                first == 0x82 -> (((header[2].toInt() and 0xFF) shl 8) or
                    (header[3].toInt() and 0xFF)) to 3
                else -> throw IllegalStateException("Unsupported BER length")
            }
            return 1 + headerSize + length
        }
    }
}
