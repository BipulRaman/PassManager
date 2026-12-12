package `in`.bipul.passman.passkey

import `in`.bipul.passman.autofill.PublicSuffixes
import `in`.bipul.passman.autofill.TrustedBrowsers
import `in`.bipul.passman.vault.Item
import `in`.bipul.passman.vault.ItemType
import `in`.bipul.passman.vault.Login
import `in`.bipul.passman.vault.Passkey
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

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
    fun `findMatchingPasskeys filters by rpId, allowList and trash, most recently used first`() {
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
            Item(id = "a", type = ItemType.LOGIN, name = "GitHub Work", login = Login("bob", uris = listOf("https://github.com"), passkeys = listOf(pk1))),
            Item(id = "b", type = ItemType.LOGIN, name = "GitHub Personal", login = Login("alice", uris = listOf("https://gist.github.com"), passkeys = listOf(pk2))),
            Item(id = "trash", type = ItemType.LOGIN, name = "Deleted", deleted = 1L, login = Login("alice", passkeys = listOf(pk1))),
            Item(id = "other", type = ItemType.LOGIN, name = "Example", login = Login("alice", "pw", listOf("https://example.com"))),
        )
        val matched = WebAuthn.findMatchingPasskeys(items, "github.com")
        assertEquals(listOf(pk2.credentialId, pk1.credentialId), matched.map { it.second.credentialId })

        val filtered = WebAuthn.findMatchingPasskeys(items, "github.com", allowCredentialIds = setOf(pk1.credentialId))
        assertEquals(listOf(pk1.credentialId), filtered.map { it.second.credentialId })
    }

    @Test
    fun `an app's client data is never signed, and UV is set only when the user was verified`() {
        val browser = CallerOrigin("https://bank.example", isPrivilegedBrowser = true, packageName = "com.android.chrome")
        val app = CallerOrigin("android:apk-key-hash:YXBw", isPrivilegedBrowser = false, packageName = "com.evil.app")
        val forged = PasskeyCrypto.sha256("""{"type":"webauthn.get","challenge":"Y2hhbA","origin":"https://bank.example"}""".toByteArray())
        assertArrayEquals(forged, WebAuthn.clientDataHashFor(browser, forged))
        assertNull(WebAuthn.clientDataHashFor(app, forged))

        val opts = WebAuthn.parseCreateOptions(
            """
            {
              "rp": { "id": "bank.example", "name": "Bank" },
              "user": { "id": "dTE", "name": "alice" },
              "challenge": "Y2hhbA",
              "pubKeyCredParams": [ { "type": "public-key", "alg": -7 } ],
              "authenticatorSelection": { "userVerification": "required" }
            }
            """.trimIndent(),
        )
        assertEquals("required", opts.userVerification)
        val created = WebAuthn.createPasskey(opts, "https://bank.example", userVerified = false)
        val createdJson = JSONObject(created.responseJson).getJSONObject("response")
        val createFlags = Base64Url.decode(createdJson.getString("authenticatorData"))[32].toInt()
        assertEquals(0, createFlags and 0x04)
        assertEquals(1, createFlags and 0x01)

        val get = GetPasskeyOptions("bank.example", "Y2hhbA", emptySet(), "preferred")
        fun flags(json: String) = Base64Url.decode(JSONObject(json).getJSONObject("response").getString("authenticatorData"))[32].toInt()
        assertEquals(0x04, flags(WebAuthn.assertPasskey(created.passkey, get, "https://bank.example", userVerified = true).responseJson) and 0x04)
        assertEquals(0, flags(WebAuthn.assertPasskey(created.passkey, get, "https://bank.example", userVerified = false).responseJson) and 0x04)
        assertTrue(WebAuthn.wantsUserVerification("preferred"))
        assertFalse(WebAuthn.wantsUserVerification("discouraged"))

        // Asked by an app, the signature covers PassManager's own client data, which names the app, not the forged website.
        val assertion = JSONObject(
            WebAuthn.assertPasskey(created.passkey, get, app.origin, app.packageName, clientDataHash = WebAuthn.clientDataHashFor(app, forged)).responseJson,
        ).getJSONObject("response")
        val clientData = Base64Url.decode(assertion.getString("clientDataJSON"))
        assertEquals(app.origin, JSONObject(String(clientData)).getString("origin"))
        val publicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64Url.decode(createdJson.getString("publicKey"))))
        val verifier = Signature.getInstance("SHA256withECDSA").apply {
            initVerify(publicKey)
            update(Base64Url.decode(assertion.getString("authenticatorData")))
            update(PasskeyCrypto.sha256(clientData))
        }
        assertTrue(verifier.verify(Base64Url.decode(assertion.getString("signature"))))
    }

    @Test
    fun `the browser allowlist keeps release keys only, and autofill pins browsers to them`() {
        val json = """
            {"apps":[
              {"type":"android","info":{"package_name":"com.example.browser","signatures":[
                {"build":"release","cert_fingerprint_sha256":"AA:BB"},{"build":"userdebug","cert_fingerprint_sha256":"CC:DD"}]}},
              {"type":"android","info":{"package_name":"com.debug.only","signatures":[{"build":"userdebug","cert_fingerprint_sha256":"EE:FF"}]}}
            ]}
        """.trimIndent()
        assertEquals(mapOf("com.example.browser" to setOf("AA:BB")), PrivilegedApps.certificatesOf(PrivilegedApps.releaseOnly(json)))

        val context = RuntimeEnvironment.getApplication()
        assertFalse(PrivilegedApps.allowlist(context).contains("\"userdebug\""))
        assertTrue(
            "F0:FD:6C:5B:41:0F:25:CB:25:C3:B5:33:46:C8:97:2F:AE:30:F8:EE:74:11:DF:91:04:80:AD:6B:2D:60:DB:83" in
                PrivilegedApps.browserCertificates(context).getValue("com.android.chrome"),
        )
        val certificate = byteArrayOf(1, 2, 3)
        assertTrue(TrustedBrowsers.matches(listOf(certificate), setOf(TrustedBrowsers.fingerprint(certificate))))
        assertFalse(TrustedBrowsers.matches(listOf(certificate), setOf("AA:BB")))
        // An app that isn't installed, or has no pinned release key, is never a trusted browser.
        assertFalse(TrustedBrowsers.isTrusted(context, "com.evil.app"))
        assertFalse(TrustedBrowsers.isTrusted(context, "com.android.chrome"))
    }

    @Test
    fun `the passkey sign-in check says why a site's passkey wasn't offered, keeping no vault details once locked`() {
        val context = RuntimeEnvironment.getApplication()
        val mine = Passkey(credentialId = "Y3JlZC0x", rpId = "google.com", userHandle = "dTE", userName = "me@gmail.com", privateKey = "a2V5")
        val elsewhere = Passkey(credentialId = "b3RoZXI", rpId = "accounts.google.com", userHandle = "dTI", userName = "me@gmail.com", privateKey = "a2V5")
        val items = listOf(
            Item(id = "g", type = ItemType.LOGIN, name = "Google", login = Login("me@gmail.com", passkeys = listOf(mine))),
            Item(id = "a", type = ItemType.LOGIN, name = "Accounts", login = Login("me@gmail.com", passkeys = listOf(elsewhere))),
        )
        // Google asks only for the passkeys registered to the account being signed in to: PassManager's isn't one.
        PasskeyDiagnostics.record(context, items, "com.android.chrome", "https://accounts.google.com", "google.com", setOf("c29tZW9uZQ"), offered = 0)
        val check = PasskeyDiagnostics.checks.value!!
        assertEquals(PasskeyVerdict.NOT_FOR_THIS_ACCOUNT, check.verdict)
        assertEquals(1, check.requested)
        assertEquals(1, check.forSite)
        assertEquals(listOf("me@gmail.com"), check.accounts)
        assertEquals(listOf("accounts.google.com"), check.similar)

        PasskeyDiagnostics.forgetVaultDetails()
        val locked = PasskeyDiagnostics.checks.value!!
        assertEquals(PasskeyVerdict.NOT_FOR_THIS_ACCOUNT, locked.verdict)
        assertTrue(locked.accounts.isEmpty() && locked.similar.isEmpty())

        PasskeyDiagnostics.record(context, items, "com.android.chrome", "https://github.com", "github.com", emptySet(), offered = 0)
        assertEquals(PasskeyVerdict.NO_PASSKEY_FOR_SITE, PasskeyDiagnostics.checks.value!!.verdict)
        PasskeyDiagnostics.record(context, items, "com.android.chrome", "https://accounts.google.com", "google.com", setOf(mine.credentialId), offered = 1)
        assertEquals(PasskeyVerdict.OFFERED, PasskeyDiagnostics.checks.value!!.verdict)
    }
}
