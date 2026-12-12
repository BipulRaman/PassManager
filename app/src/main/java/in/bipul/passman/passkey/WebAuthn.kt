package `in`.bipul.passman.passkey

import `in`.bipul.passman.autofill.Domains
import `in`.bipul.passman.autofill.PublicSuffixes
import `in`.bipul.passman.vault.Item
import `in`.bipul.passman.vault.ItemType
import `in`.bipul.passman.vault.Passkey
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/** Base64url encoding/decoding (RFC 4648 §5, unpadded) used throughout WebAuthn. */
object Base64Url {
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()

    fun encode(bytes: ByteArray): String = encoder.encodeToString(bytes)

    fun decode(text: String): ByteArray {
        val clean = text.trim().filterNot(Char::isWhitespace)
            .replace('+', '-')
            .replace('/', '_')
            .trimEnd('=')
        return decoder.decode(clean)
    }

    fun normalize(text: String): String = encode(decode(text))
}

/** EC P-256 (ES256, COSE alg -7) cryptographic primitives for WebAuthn passkeys. */
object PasskeyCrypto {
    const val ALG_ES256 = -7
    private const val CURVE = "secp256r1"
    private const val COORDINATE_BYTES = 32
    private const val CREDENTIAL_ID_BYTES = 32

    /** Fixed 16-byte AAGUID identifying PassManager (UUID 4b9c3d82-7f21-4e65-9c14-8a3f5e2b7d91). */
    val AAGUID: ByteArray = byteArrayOf(
        0x4b, 0x9c.toByte(), 0x3d, 0x82.toByte(),
        0x7f, 0x21, 0x4e, 0x65,
        0x9c.toByte(), 0x14, 0x8a.toByte(), 0x3f,
        0x5e, 0x2b, 0x7d, 0x91.toByte(),
    )

    private val random = SecureRandom()

    fun generateCredentialId(): ByteArray = ByteArray(CREDENTIAL_ID_BYTES).also(random::nextBytes)

    fun generateKeyPair(): KeyPair = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec(CURVE), random)
    }.generateKeyPair()

    /** COSE_Key CBOR map for an EC2 P-256 public key: {1: 2, 3: -7, -1: 1, -2: x, -3: y}. */
    fun cosePublicKey(publicKey: ECPublicKey): ByteArray {
        val x = toUnsignedFixed(publicKey.w.affineX, COORDINATE_BYTES)
        val y = toUnsignedFixed(publicKey.w.affineY, COORDINATE_BYTES)
        return Cbor.encode(
            Cbor.mapOf(
                Cbor.int(1) to Cbor.int(2),
                Cbor.int(3) to Cbor.int(ALG_ES256.toLong()),
                Cbor.int(-1) to Cbor.int(1),
                Cbor.int(-2) to CborValue.Bytes(x),
                Cbor.int(-3) to CborValue.Bytes(y),
            ),
        )
    }

    /** Produces an ASN.1 DER-encoded ECDSA-SHA256 signature over [data] using a PKCS#8 private key. */
    fun sign(privateKeyPkcs8: ByteArray, data: ByteArray): ByteArray {
        val privateKey = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(privateKeyPkcs8))
        return Signature.getInstance("SHA256withECDSA").run {
            initSign(privateKey, random)
            update(data)
            sign()
        }
    }

    /** Verifies an ASN.1 DER ECDSA-SHA256 [signature] over [data] using an X.509 SPKI public key. */
    fun verify(publicKeySpki: ByteArray, data: ByteArray, signature: ByteArray): Boolean {
        val publicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(publicKeySpki))
        return Signature.getInstance("SHA256withECDSA").run {
            initVerify(publicKey)
            update(data)
            verify(signature)
        }
    }

    fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    internal fun toUnsignedFixed(value: BigInteger, length: Int): ByteArray {
        val raw = value.toByteArray()
        return when {
            raw.size == length -> raw
            raw.size == length + 1 && raw[0] == 0.toByte() -> raw.copyOfRange(1, raw.size)
            raw.size < length -> ByteArray(length).also { System.arraycopy(raw, 0, it, length - raw.size, raw.size) }
            else -> throw IllegalArgumentException("Coordinate length ${raw.size} exceeds $length bytes")
        }
    }
}

sealed class PasskeyError(message: String) : Exception(message) {
    class InvalidRequest(message: String) : PasskeyError(message)
    class NotSupported(message: String) : PasskeyError(message)
    class AlreadyExists(message: String) : PasskeyError(message)
    class SecurityError(message: String) : PasskeyError(message)
}

data class CreatePasskeyOptions(
    val rpId: String,
    val rpName: String,
    val userIdB64Url: String,
    val userName: String,
    val userDisplayName: String,
    val challengeB64Url: String,
    val excludeCredentialIds: Set<String>,
    val pubKeyCredAlgs: List<Int>,
    val attestation: String,
    val userVerification: String = "preferred",
)

data class GetPasskeyOptions(
    val rpId: String,
    val challengeB64Url: String,
    val allowCredentialIds: Set<String>,
    val userVerification: String,
)

data class CreatedPasskey(
    val passkey: Passkey,
    val responseJson: String,
)

data class PasskeyAssertion(
    val responseJson: String,
)

/** Pure-Kotlin WebAuthn / FIDO2 request parser and ceremony engine (registration & authentication). */
object WebAuthn {
    // WebAuthn §6.1 authenticatorData flags: UP (0x01) | UV (0x04) | BE (0x08) | BS (0x10) | AT (0x40).
    private const val FLAG_UV: Int = 0x04
    private const val FLAGS_CREATE: Int = 0x5D
    private const val FLAGS_GET: Int = 0x1D

    /**
     * The client data hash to sign: a verified browser's own (its origin was checked against the
     * privileged-browser allowlist), never an app's. An app's hash could claim any website as its
     * origin, so for apps PassManager always signs its own client data, which names the app
     * (`android:apk-key-hash:…`) and lets the site check that the app is really its own.
     */
    fun clientDataHashFor(caller: CallerOrigin, supplied: ByteArray?): ByteArray? = supplied.takeIf { caller.isPrivilegedBrowser }

    /** Whether the site asked for the user to be verified (a fingerprint, the screen lock or the master password). */
    fun wantsUserVerification(userVerification: String): Boolean = !userVerification.equals("discouraged", ignoreCase = true)

    fun parseCreateOptions(requestJson: String): CreatePasskeyOptions {
        val root = try {
            JSONObject(requestJson)
        } catch (e: JSONException) {
            throw PasskeyError.InvalidRequest("Malformed creation request JSON")
        }
        val rp = root.optJSONObject("rp") ?: throw PasskeyError.InvalidRequest("Missing rp")
        val rpId = rp.optString("id").trim().lowercase()
        if (rpId.isEmpty()) throw PasskeyError.InvalidRequest("Missing rp.id")
        val rpName = rp.optString("name").trim().ifEmpty { rpId }

        val user = root.optJSONObject("user") ?: throw PasskeyError.InvalidRequest("Missing user")
        val rawUserId = user.optString("id").trim()
        if (rawUserId.isEmpty()) throw PasskeyError.InvalidRequest("Missing user.id")
        val userIdB64Url = try {
            Base64Url.normalize(rawUserId)
        } catch (e: IllegalArgumentException) {
            throw PasskeyError.InvalidRequest("Invalid user.id encoding")
        }
        val userName = user.optString("name").trim()
        val userDisplayName = user.optString("displayName").trim()

        val rawChallenge = root.optString("challenge").trim()
        if (rawChallenge.isEmpty()) throw PasskeyError.InvalidRequest("Missing challenge")
        val challengeB64Url = try {
            Base64Url.normalize(rawChallenge)
        } catch (e: IllegalArgumentException) {
            throw PasskeyError.InvalidRequest("Invalid challenge encoding")
        }

        val params = root.optJSONArray("pubKeyCredParams")
        val algs = if (params == null) emptyList() else (0 until params.length()).mapNotNull { i ->
            val entry = params.optJSONObject(i) ?: return@mapNotNull null
            if (entry.optString("type", "public-key") == "public-key" && entry.has("alg")) entry.optInt("alg") else null
        }
        if (algs.isNotEmpty() && PasskeyCrypto.ALG_ES256 !in algs) {
            throw PasskeyError.NotSupported("Only ES256 (alg -7) passkeys are supported")
        }

        val excluded = parseDescriptorIds(root.optJSONArray("excludeCredentials"))
        val attestation = root.optString("attestation", "none").trim()
        val uv = root.optJSONObject("authenticatorSelection")?.optString("userVerification", "preferred")?.trim()?.ifEmpty { null } ?: "preferred"
        return CreatePasskeyOptions(
            rpId = rpId,
            rpName = rpName,
            userIdB64Url = userIdB64Url,
            userName = userName,
            userDisplayName = userDisplayName,
            challengeB64Url = challengeB64Url,
            excludeCredentialIds = excluded,
            pubKeyCredAlgs = algs,
            attestation = attestation,
            userVerification = uv,
        )
    }

    fun parseGetOptions(requestJson: String): GetPasskeyOptions {
        val root = try {
            JSONObject(requestJson)
        } catch (e: JSONException) {
            throw PasskeyError.InvalidRequest("Malformed authentication request JSON")
        }
        val rpId = root.optString("rpId").trim().lowercase()
        if (rpId.isEmpty()) throw PasskeyError.InvalidRequest("Missing rpId")
        val rawChallenge = root.optString("challenge").trim()
        if (rawChallenge.isEmpty()) throw PasskeyError.InvalidRequest("Missing challenge")
        val challengeB64Url = try {
            Base64Url.normalize(rawChallenge)
        } catch (e: IllegalArgumentException) {
            throw PasskeyError.InvalidRequest("Invalid challenge encoding")
        }
        val allowed = parseDescriptorIds(root.optJSONArray("allowCredentials"))
        val uv = root.optString("userVerification", "preferred").trim()
        return GetPasskeyOptions(rpId, challengeB64Url, allowed, uv)
    }

    /**
     * Generates a new EC P-256 passkey and builds the W3C WebAuthn registration response JSON.
     *
     * [clientDataHash] is a verified browser's own client data hash (see [clientDataHashFor]); the
     * response still carries a valid clientDataJSON. [userVerified]: the user proved it's them
     * (fingerprint, screen lock or master password) for this request, which sets the UV flag.
     */
    fun createPasskey(
        options: CreatePasskeyOptions,
        origin: String,
        packageName: String? = null,
        clientDataHash: ByteArray? = null,
        existingForRp: List<Passkey> = emptyList(),
        now: Long = System.currentTimeMillis(),
        userVerified: Boolean = true,
    ): CreatedPasskey {
        if (options.excludeCredentialIds.isNotEmpty()) {
            val conflict = existingForRp.any { it.rpId.equals(options.rpId, ignoreCase = true) && it.credentialId in options.excludeCredentialIds }
            if (conflict) throw PasskeyError.AlreadyExists("A passkey for ${options.rpId} already exists in this vault")
        }

        val credId = PasskeyCrypto.generateCredentialId()
        val credIdB64Url = Base64Url.encode(credId)
        val keyPair = PasskeyCrypto.generateKeyPair()
        val publicKey = keyPair.public as ECPublicKey
        val cosePubKey = PasskeyCrypto.cosePublicKey(publicKey)
        val spkiB64Url = Base64Url.encode(publicKey.encoded)
        val privateKeyPkcs8B64Url = Base64Url.encode(keyPair.private.encoded)

        val authData = buildCreateAuthenticatorData(options.rpId, credId, cosePubKey, userVerified)
        val attestationObject = Cbor.encode(
            Cbor.mapOf(
                CborValue.Text("fmt") to CborValue.Text("none"),
                CborValue.Text("attStmt") to Cbor.mapOf(),
                CborValue.Text("authData") to CborValue.Bytes(authData),
            ),
        )
        val clientDataBytes = buildClientDataJson(
            type = "webauthn.create",
            challenge = options.challengeB64Url,
            origin = origin,
            packageName = if (clientDataHash == null) packageName else null,
        )

        val response = JSONObject()
            .put("clientDataJSON", Base64Url.encode(clientDataBytes))
            .put("attestationObject", Base64Url.encode(attestationObject))
            .put("transports", JSONArray().put("internal").put("hybrid"))
            .put("authenticatorData", Base64Url.encode(authData))
            .put("publicKey", spkiB64Url)
            .put("publicKeyAlgorithm", PasskeyCrypto.ALG_ES256)

        val extensions = JSONObject().put("credProps", JSONObject().put("rk", true))

        val payload = JSONObject()
            .put("id", credIdB64Url)
            .put("rawId", credIdB64Url)
            .put("type", "public-key")
            .put("authenticatorAttachment", "platform")
            .put("response", response)
            .put("clientExtensionResults", extensions)

        val passkey = Passkey(
            credentialId = credIdB64Url,
            rpId = options.rpId,
            rpName = options.rpName,
            userHandle = options.userIdB64Url,
            userName = options.userName,
            userDisplayName = options.userDisplayName,
            privateKey = privateKeyPkcs8B64Url,
            created = now,
            lastUsed = 0L,
            signCount = 0L,
        )
        return CreatedPasskey(passkey, payload.toString())
    }

    /**
     * Signs a WebAuthn authentication challenge using [passkey] and returns the assertion JSON.
     * [clientDataHash]: a verified browser's own (see [clientDataHashFor]); [userVerified]: the user
     * proved it's them for this request, which sets the UV flag.
     */
    fun assertPasskey(
        passkey: Passkey,
        options: GetPasskeyOptions,
        origin: String,
        packageName: String? = null,
        clientDataHash: ByteArray? = null,
        userVerified: Boolean = true,
    ): PasskeyAssertion {
        val authData = buildGetAuthenticatorData(options.rpId, passkey.signCount, userVerified)
        val clientDataBytes = buildClientDataJson(
            type = "webauthn.get",
            challenge = options.challengeB64Url,
            origin = origin,
            packageName = if (clientDataHash == null) packageName else null,
        )
        val effectiveHash = clientDataHash ?: PasskeyCrypto.sha256(clientDataBytes)
        val signedData = ByteArray(authData.size + effectiveHash.size).apply {
            System.arraycopy(authData, 0, this, 0, authData.size)
            System.arraycopy(effectiveHash, 0, this, authData.size, effectiveHash.size)
        }
        val pkcs8 = Base64Url.decode(passkey.privateKey)
        val signature = try {
            PasskeyCrypto.sign(pkcs8, signedData)
        } finally {
            pkcs8.fill(0)
        }

        val response = JSONObject()
            .put("clientDataJSON", Base64Url.encode(clientDataBytes))
            .put("authenticatorData", Base64Url.encode(authData))
            .put("signature", Base64Url.encode(signature))
            .put("userHandle", passkey.userHandle)

        val payload = JSONObject()
            .put("id", passkey.credentialId)
            .put("rawId", passkey.credentialId)
            .put("type", "public-key")
            .put("authenticatorAttachment", "platform")
            .put("response", response)
            .put("clientExtensionResults", JSONObject())

        return PasskeyAssertion(payload.toString())
    }

    /**
     * Validates that [rpId] is permitted for a web [origin] (W3C WebAuthn §7.1/§7.2):
     * origin must be `https://` (or `http://localhost`), and [rpId] must equal the origin host or
     * be a registrable domain suffix of it (never a bare public suffix like `co.uk`).
     */
    fun isValidRpIdForOrigin(rpId: String, origin: String, suffixes: PublicSuffixes): Boolean {
        val cleanOrigin = origin.trim()
        val isHttps = cleanOrigin.startsWith("https://", ignoreCase = true)
        val isHttp = cleanOrigin.startsWith("http://", ignoreCase = true)
        if (!isHttps && !isHttp) return false
        val originHost = Domains.hostOf(cleanOrigin)?.trimEnd('.') ?: return false
        if (isHttp && originHost != "localhost" && !originHost.endsWith(".localhost")) return false
        val cleanRpId = Domains.toAscii(rpId.trim().lowercase()).trimEnd('.')
        if (cleanRpId.isEmpty() || Domains.isIpAddress(cleanRpId)) return false
        if (cleanRpId == originHost) return true
        if (!originHost.endsWith(".$cleanRpId")) return false
        val originReg = suffixes.registrable(originHost) ?: return false
        return cleanRpId == originReg || cleanRpId.endsWith(".$originReg")
    }

    /** Active passkeys matching [rpId] (and [allowCredentialIds], if non-empty), most recently used first. */
    fun findMatchingPasskeys(
        items: List<Item>,
        rpId: String,
        allowCredentialIds: Set<String> = emptySet(),
    ): List<Pair<Item, Passkey>> = items.asSequence()
        .filter { !it.inTrash && it.type == ItemType.LOGIN }
        .flatMap { item -> item.login.passkeys.asSequence().map { item to it } }
        .filter { (_, pk) ->
            pk.rpId.equals(rpId, ignoreCase = true) &&
                (allowCredentialIds.isEmpty() || pk.credentialId in allowCredentialIds)
        }
        .sortedWith(compareByDescending<Pair<Item, Passkey>> { it.second.lastUsed }.thenByDescending { it.second.created })
        .toList()

    internal fun buildCreateAuthenticatorData(rpId: String, credId: ByteArray, cosePublicKey: ByteArray, userVerified: Boolean = true): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(PasskeyCrypto.sha256(rpId.toByteArray(Charsets.UTF_8)))
        out.write(if (userVerified) FLAGS_CREATE else FLAGS_CREATE and FLAG_UV.inv())
        writeUInt32(out, 0L)
        out.write(PasskeyCrypto.AAGUID)
        out.write((credId.size ushr 8) and 0xFF)
        out.write(credId.size and 0xFF)
        out.write(credId)
        out.write(cosePublicKey)
        return out.toByteArray()
    }

    internal fun buildGetAuthenticatorData(rpId: String, signCount: Long, userVerified: Boolean = true): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(PasskeyCrypto.sha256(rpId.toByteArray(Charsets.UTF_8)))
        out.write(if (userVerified) FLAGS_GET else FLAGS_GET and FLAG_UV.inv())
        writeUInt32(out, signCount.coerceAtLeast(0L))
        return out.toByteArray()
    }

    internal fun buildClientDataJson(type: String, challenge: String, origin: String, packageName: String?): ByteArray {
        val o = JSONObject()
            .put("type", type)
            .put("challenge", challenge)
            .put("origin", origin)
        if (!packageName.isNullOrBlank()) o.put("androidPackageName", packageName)
        return o.toString().toByteArray(Charsets.UTF_8)
    }

    private fun parseDescriptorIds(array: JSONArray?): Set<String> {
        if (array == null) return emptySet()
        return (0 until array.length()).mapNotNull { i ->
            val id = array.optJSONObject(i)?.optString("id")?.trim().orEmpty()
            if (id.isEmpty()) null else try {
                Base64Url.normalize(id)
            } catch (_: IllegalArgumentException) {
                null
            }
        }.toSet()
    }

    private fun writeUInt32(out: ByteArrayOutputStream, value: Long) {
        out.write(((value ushr 24) and 0xFFL).toInt())
        out.write(((value ushr 16) and 0xFFL).toInt())
        out.write(((value ushr 8) and 0xFFL).toInt())
        out.write((value and 0xFFL).toInt())
    }
}
