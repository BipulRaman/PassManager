package `in`.bipul.passman.passkey

import `in`.bipul.passman.autofill.PublicSuffixes
import `in`.bipul.passman.vault.Item
import `in`.bipul.passman.vault.ItemType
import `in`.bipul.passman.vault.Login
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WebAuthnTest {

    private val suffixes = PublicSuffixes(sequenceOf("com", "org", "co.uk", "github.io"))

    @Test
    fun `Cbor encodes ints, negative ints, bytes, text and CTAP2 canonical map order`() {
        assertArrayEquals(byteArrayOf(0x00), Cbor.encode(Cbor.int(0)))
        assertArrayEquals(byteArrayOf(0x18, 0x20), Cbor.encode(Cbor.int(32)))
        assertArrayEquals(byteArrayOf(0x20), Cbor.encode(Cbor.int(-1)))
        assertArrayEquals(byteArrayOf(0x26), Cbor.encode(Cbor.int(-7)))

        // CTAP2 canonical map ordering: shortest encoded key first, then unsigned byte order.
        // Keys: 1 (0x01), 3 (0x03), -1 (0x20), -2 (0x21), -3 (0x22)
        val encoded = Cbor.encode(
            Cbor.mapOf(
                Cbor.int(-3) to Cbor.int(3),
                Cbor.int(3) to Cbor.int(-7),
                Cbor.int(-1) to Cbor.int(1),
                Cbor.int(1) to Cbor.int(2),
                Cbor.int(-2) to Cbor.int(2),
            ),
        )
        assertArrayEquals(
            byteArrayOf(
                0xA5.toByte(), // map(5)
                0x01, 0x02,    // 1: 2
                0x03, 0x26,    // 3: -7
                0x20, 0x01,    // -1: 1
                0x21, 0x02,    // -2: 2
                0x22, 0x03,    // -3: 3
            ),
            encoded,
        )

        // Text map keys sorted by encoded length: "fmt" (4 bytes) < "attStmt" (8 bytes) < "authData" (9 bytes)
        val att = Cbor.encode(
            Cbor.mapOf(
                CborValue.Text("authData") to CborValue.Bytes(byteArrayOf(0x01)),
                CborValue.Text("fmt") to CborValue.Text("none"),
                CborValue.Text("attStmt") to Cbor.mapOf(),
            ),
        )
        assertEquals(0xA3.toByte(), att[0])
        assertEquals(0x63.toByte(), att[1]) // "fmt" first
    }

    @Test
    fun `WebAuthn create and assert round-trips and produces verifiable ES256 signature`() {
        val createJson = """
            {
              "rp": { "id": "github.com", "name": "GitHub" },
              "user": { "id": "YWxpY2UtMTIz", "name": "alice@example.com", "displayName": "Alice" },
              "challenge": "Y3JlYXRlLWNoYWxsZW5nZQ",
              "pubKeyCredParams": [
                { "type": "public-key", "alg": -7 },
                { "type": "public-key", "alg": -257 }
              ]
            }
        """.trimIndent()
        val createOpts = WebAuthn.parseCreateOptions(createJson)
        assertEquals("github.com", createOpts.rpId)
        assertEquals("GitHub", createOpts.rpName)
        assertEquals("alice@example.com", createOpts.userName)

        val created = WebAuthn.createPasskey(
            options = createOpts,
            origin = "https://github.com",
            now = 1_700_000_000_000L,
        )
        val regRoot = JSONObject(created.responseJson)
        assertEquals(created.passkey.credentialId, regRoot.getString("id"))
        assertEquals("public-key", regRoot.getString("type"))
        val regResp = regRoot.getJSONObject("response")
        assertEquals(-7, regResp.getInt("publicKeyAlgorithm"))
        val spki = Base64Url.decode(regResp.getString("publicKey"))
        val regAuthData = Base64Url.decode(regResp.getString("authenticatorData"))
        assertArrayEquals(PasskeyCrypto.sha256("github.com".toByteArray()), regAuthData.copyOfRange(0, 32))
        assertEquals(0x5D.toByte(), regAuthData[32]) // UP | UV | BE | BS | AT
        val regClientData = JSONObject(String(Base64Url.decode(regResp.getString("clientDataJSON"))))
        assertEquals("webauthn.create", regClientData.getString("type"))
        assertEquals("Y3JlYXRlLWNoYWxsZW5nZQ", regClientData.getString("challenge"))
        assertEquals("https://github.com", regClientData.getString("origin"))

        // Authenticate with the created passkey and verify the ECDSA signature against the registered SPKI key.
        val getJson = """
            {
              "rpId": "github.com",
              "challenge": "bG9naW4tY2hhbGxlbmdl",
              "allowCredentials": [
                { "type": "public-key", "id": "${created.passkey.credentialId}" }
              ]
            }
        """.trimIndent()
        val getOpts = WebAuthn.parseGetOptions(getJson)
        val assertion = WebAuthn.assertPasskey(
            passkey = created.passkey,
            options = getOpts,
            origin = "https://github.com",
        )
        val authRoot = JSONObject(assertion.responseJson)
        assertEquals(created.passkey.credentialId, authRoot.getString("id"))
        val authResp = authRoot.getJSONObject("response")
        val clientDataBytes = Base64Url.decode(authResp.getString("clientDataJSON"))
        val authData = Base64Url.decode(authResp.getString("authenticatorData"))
        val signature = Base64Url.decode(authResp.getString("signature"))
        assertEquals("YWxpY2UtMTIz", authResp.getString("userHandle"))
        assertEquals(37, authData.size)
        assertEquals(0x1D.toByte(), authData[32]) // UP | UV | BE | BS
        val signedPayload = authData + PasskeyCrypto.sha256(clientDataBytes)
        assertTrue(PasskeyCrypto.verify(spki, signedPayload, signature))

        // Privileged browser mode with explicit clientDataHash signs authData || clientDataHash directly.
        val externalHash = PasskeyCrypto.sha256("browser-owned-client-data".toByteArray())
        val browserAssertion = WebAuthn.assertPasskey(
            passkey = created.passkey,
            options = getOpts,
            origin = "https://github.com",
            clientDataHash = externalHash,
        )
        val bResp = JSONObject(browserAssertion.responseJson).getJSONObject("response")
        val bAuthData = Base64Url.decode(bResp.getString("authenticatorData"))
        val bSig = Base64Url.decode(bResp.getString("signature"))
        assertTrue(PasskeyCrypto.verify(spki, bAuthData + externalHash, bSig))
    }

    @Test
    fun `rejects unsupported algorithms and excluded existing credentials`() {
        val rs256Only = """
            {
              "rp": { "id": "example.com", "name": "Example" },
              "user": { "id": "dTE", "name": "u" },
              "challenge": "Y2hhbA",
              "pubKeyCredParams": [ { "type": "public-key", "alg": -257 } ]
            }
        """.trimIndent()
        assertThrows(PasskeyError.NotSupported::class.java) { WebAuthn.parseCreateOptions(rs256Only) }

        val validOpts = WebAuthn.parseCreateOptions(
            """
            {
              "rp": { "id": "example.com", "name": "Example" },
              "user": { "id": "dTE", "name": "alice" },
              "challenge": "Y2hhbA",
              "pubKeyCredParams": [ { "type": "public-key", "alg": -7 } ]
            }
            """.trimIndent(),
        )
        val first = WebAuthn.createPasskey(validOpts, "https://example.com").passkey
        val dupOpts = validOpts.copy(excludeCredentialIds = setOf(first.credentialId))
        assertThrows(PasskeyError.AlreadyExists::class.java) {
            WebAuthn.createPasskey(dupOpts, "https://example.com", existingForRp = listOf(first))
        }
    }

    @Test
    fun `isValidRpIdForOrigin enforces WebAuthn origin and public suffix rules`() {
        assertTrue(WebAuthn.isValidRpIdForOrigin("example.com", "https://example.com", suffixes))
        assertTrue(WebAuthn.isValidRpIdForOrigin("example.com", "https://login.example.com:8443", suffixes))
        assertTrue(WebAuthn.isValidRpIdForOrigin("sub.example.co.uk", "https://a.sub.example.co.uk", suffixes))
        assertTrue(WebAuthn.isValidRpIdForOrigin("example.co.uk", "https://a.sub.example.co.uk", suffixes))
        assertTrue(WebAuthn.isValidRpIdForOrigin("localhost", "http://localhost:3000", suffixes))

        assertFalse(WebAuthn.isValidRpIdForOrigin("evil.com", "https://example.com", suffixes))
        assertFalse(WebAuthn.isValidRpIdForOrigin("example.com", "https://notexample.com", suffixes))
        assertFalse(WebAuthn.isValidRpIdForOrigin("co.uk", "https://example.co.uk", suffixes))
        assertFalse(WebAuthn.isValidRpIdForOrigin("com", "https://example.com", suffixes))
        assertFalse(WebAuthn.isValidRpIdForOrigin("github.io", "https://alice.github.io", suffixes))
        assertFalse(WebAuthn.isValidRpIdForOrigin("example.com", "http://example.com", suffixes))
        assertFalse(WebAuthn.isValidRpIdForOrigin("192.168.1.1", "https://192.168.1.1", suffixes))
    }

    @Test
    fun `findMatchingPasskeys and findMatchingLogins filter by rpId, allowList, trash and username`() {
        val opts = WebAuthn.parseCreateOptions(
            """
            {
              "rp": { "id": "github.com", "name": "GitHub" },
              "user": { "id": "dTE", "name": "alice" },
              "challenge": "Y2hhbA",
              "pubKeyCredParams": [ { "type": "public-key", "alg": -7 } ]
            }
            """.trimIndent(),
        )
        val pk1 = WebAuthn.createPasskey(opts, "https://github.com", now = 100L).passkey.copy(lastUsed = 500L)
        val pk2 = WebAuthn.createPasskey(opts, "https://github.com", now = 200L).passkey.copy(lastUsed = 900L)
        val items = listOf(
            Item(id = "a", type = ItemType.LOGIN, name = "GitHub Work", login = Login("bob", "pw", listOf("https://github.com"), passkeys = listOf(pk1))),
            Item(id = "b", type = ItemType.LOGIN, name = "GitHub Personal", login = Login("alice", "pw", listOf("https://gist.github.com"), passkeys = listOf(pk2))),
            Item(id = "trash", type = ItemType.LOGIN, name = "Deleted", deleted = 1L, login = Login("alice", "pw", passkeys = listOf(pk1))),
            Item(id = "other", type = ItemType.LOGIN, name = "Example", login = Login("alice", "pw", listOf("https://example.com"))),
        )
        val matched = WebAuthn.findMatchingPasskeys(items, "github.com")
        assertEquals(listOf(pk2.credentialId, pk1.credentialId), matched.map { it.second.credentialId })

        val filtered = WebAuthn.findMatchingPasskeys(items, "github.com", allowCredentialIds = setOf(pk1.credentialId))
        assertEquals(listOf(pk1.credentialId), filtered.map { it.second.credentialId })

        val loginMatches = WebAuthn.findMatchingLogins(items, "github.com", "alice", suffixes)
        assertEquals(listOf("b", "a"), loginMatches.map { it.id })
    }
}
