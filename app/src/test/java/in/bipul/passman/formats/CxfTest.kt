package `in`.bipul.passman.formats

import `in`.bipul.passman.passkey.Base64Url
import `in`.bipul.passman.passkey.PasskeyCrypto
import `in`.bipul.passman.passkey.WebAuthn
import `in`.bipul.passman.vault.Card
import `in`.bipul.passman.vault.CustomField
import `in`.bipul.passman.vault.Identity
import `in`.bipul.passman.vault.Item
import `in`.bipul.passman.vault.ItemType
import `in`.bipul.passman.vault.Login
import `in`.bipul.passman.vault.LoginKind
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.security.KeyPairGenerator

@RunWith(RobolectricTestRunner::class)
class CxfTest {

    private val options = WebAuthn.parseCreateOptions(
        """{"rp":{"id":"github.com","name":"GitHub"},"user":{"id":"dTE","name":"alice"},"challenge":"Y2hhbA","pubKeyCredParams":[{"type":"public-key","alg":-7}]}""",
    )

    @Test
    fun `vault round-trips through CXF with passkeys that still sign, and counted passkeys are left out`() {
        val created = WebAuthn.createPasskey(options, "https://github.com", now = 1_000L)
        val pk = created.passkey
        val registeredKey = Base64Url.decode(JSONObject(created.responseJson).getJSONObject("response").getString("publicKey"))
        val counted = WebAuthn.createPasskey(options, "https://github.com").passkey.copy(signCount = 7)
        val items = listOf(
            Item(
                id = "login-1", type = ItemType.LOGIN, name = "GitHub", folder = "Work", favorite = true,
                notes = "recovery codes in safe", fields = listOf(CustomField("PIN", "1234", hidden = true)),
                login = Login("alice", "pw", listOf("https://github.com", "androidapp://com.github.android"), totp = "otpauth://totp/GitHub:alice?secret=JBSWY3DPEHPK3PXP&issuer=GitHub", passkeys = listOf(pk, counted)),
                created = 5_000L, updated = 9_000L,
            ),
            Item(id = "card-1", type = ItemType.CARD, name = "Visa", card = Card("Alice", "4111 1111 1111 1111", "Visa", "3", "2029", "123", "0000")),
            Item(id = "id-1", type = ItemType.IDENTITY, name = "Me", identity = Identity(firstName = "Alice", lastName = "Smith", address1 = "1 Main St", address2 = "Flat 2", city = "Pune", country = "IN", email = "alice@example.com")),
            Item(id = "note-1", type = ItemType.NOTE, name = "Wi-Fi", notes = "guest / hunter2"),
            Item(id = "gone", type = ItemType.NOTE, name = "Trashed", notes = "x", deleted = 1L),
        ).flatMap { it.separated() } // As the vault keeps them: password, 2FA code and each passkey apart.
        val export = Cxf.write(items, now = 1_700_000_000_000L)
        assertEquals(1, export.logins)
        assertEquals(1, export.passkeys)
        assertEquals(1, export.skippedPasskeys)
        assertEquals(1, export.codes)
        assertEquals(6, export.items) // password, 2FA code, passkey, card, identity, note

        val header = JSONObject(export.json)
        assertEquals(1, header.getJSONObject("version").getInt("major"))
        assertEquals(1_700_000_000L, header.getLong("timestamp"))
        val account = header.getJSONArray("accounts").getJSONObject(0)
        assertEquals("Work", account.getJSONArray("collections").getJSONObject(0).getString("title"))

        val back = Cxf.read(export.json)
        val logins = back.filter { it.type == ItemType.LOGIN }
        assertEquals(listOf(LoginKind.PASSWORD, LoginKind.TOTP, LoginKind.PASSKEY), logins.map { it.kind })
        val login = logins[0]
        assertEquals("GitHub", login.name)
        assertEquals("Work", login.folder)
        assertTrue(login.favorite)
        assertEquals("alice", login.login.username)
        assertEquals("pw", login.login.password)
        assertEquals(listOf("https://github.com", "androidapp://com.github.android"), login.login.uris)
        assertEquals("recovery codes in safe", login.notes)
        assertEquals(listOf(CustomField("PIN", "1234", hidden = true)), login.fields)
        assertEquals(5_000L, login.created)
        assertTrue(logins[1].login.totp.contains("secret=JBSWY3DPEHPK3PXP"))
        assertEquals("alice", logins[1].login.username)

        val imported = logins[2].login.passkeys.single()
        assertEquals(pk.credentialId, imported.credentialId)
        assertEquals("github.com", imported.rpId)
        assertEquals(0L, imported.signCount)
        // The copied passkey still produces signatures the website's registered public key accepts.
        val assertion = WebAuthn.assertPasskey(imported, WebAuthn.parseGetOptions("""{"rpId":"github.com","challenge":"bG9naW4"}"""), "https://github.com")
        val response = JSONObject(assertion.responseJson).getJSONObject("response")
        val signed = Base64Url.decode(response.getString("authenticatorData")) + PasskeyCrypto.sha256(Base64Url.decode(response.getString("clientDataJSON")))
        assertTrue(PasskeyCrypto.verify(registeredKey, signed, Base64Url.decode(response.getString("signature"))))

        val card = back.single { it.type == ItemType.CARD }.card
        assertEquals("4111111111111111", card.number)
        assertEquals("3", card.expMonth)
        assertEquals("2029", card.expYear)
        assertEquals("123", card.code)
        val identity = back.single { it.type == ItemType.IDENTITY }
        assertEquals("Alice Smith", identity.identity.fullName)
        assertEquals("1 Main St", identity.identity.address1)
        assertEquals("Flat 2", identity.identity.address2)
        assertEquals("IN", identity.identity.country)
        assertTrue(identity.fields.any { it.name == "Email" && it.value == "alice@example.com" })
        assertEquals("guest / hunter2", back.single { it.type == ItemType.NOTE }.notes)
        assertFalse(back.any { it.name == "Trashed" })

        // Only the types the other app asks for are written.
        val onlyPasswords = Cxf.read(Cxf.write(items, setOf(Cxf.BASIC_AUTH)).json)
        assertEquals(listOf("GitHub"), onlyPasswords.map { it.name })
        assertTrue(onlyPasswords.single().login.passkeys.isEmpty())
        assertEquals("", onlyPasswords.single().login.totp)
    }

    @Test
    fun `reads another manager's CXF, skipping passkeys PassManager can't sign with`() {
        val good = WebAuthn.createPasskey(options, "https://github.com").passkey
        val ed25519 = Base64Url.encode(KeyPairGenerator.getInstance("Ed25519").generateKeyPair().private.encoded)
        val doc = """
            {"version":{"major":1,"minor":0},"exporterRpId":"google.com","exporterDisplayName":"Google Password Manager","timestamp":1700000000,
             "accounts":[{"id":"YWNj","username":"","email":"me@gmail.com",
               "collections":[{"id":"Yw","title":"Banks","items":[{"item":"aTI"}],"subCollections":[{"id":"ZA","title":"India","items":[{"item":"aTM"}]}]}],
               "items":[
                 {"id":"aTE","title":"","creationAt":1600000000,"scope":{"urls":["https://github.com"],"androidApps":[]},
                  "credentials":[
                    {"type":"basic-auth","username":{"fieldType":"string","value":"me@gmail.com"},"password":{"fieldType":"concealed-string","value":"s3cret"}},
                    {"type":"passkey","credentialId":"${good.credentialId}","rpId":"github.com","username":"me","userDisplayName":"Me","userHandle":"dTE","key":"${good.privateKey}"},
                    {"type":"passkey","credentialId":"AAAA","rpId":"github.com","username":"me","userDisplayName":"Me","userHandle":"dTE","key":"$ed25519"},
                    {"type":"totp","secret":"JBSWY3DPEHPK3PXP","period":30,"digits":6,"algorithm":"sha256","username":"me"}]},
                 {"id":"aTI","title":"HDFC","credentials":[{"type":"basic-auth","username":{"fieldType":"string","value":"u"},"password":{"fieldType":"concealed-string","value":"p"}}]},
                 {"id":"aTM","title":"SBI","credentials":[{"type":"basic-auth","username":{"fieldType":"string","value":"v"},"password":{"fieldType":"concealed-string","value":"q"}}]},
                 {"id":"aTQ","title":"Passkey only","credentials":[{"type":"passkey","credentialId":"${good.credentialId}","rpId":"example.com","username":"x","userDisplayName":"","userHandle":"dTI","key":"${good.privateKey}"}]},
                 {"id":"aTU","title":"Server","credentials":[{"type":"ssh-key","keyType":"ssh-ed25519","privateKey":"cHJpdg","keyComment":"laptop"}]}
               ]}]}
        """.trimIndent()
        val items = Cxf.read(doc, now = 42L)
        val github = items.first()
        assertEquals("github.com", github.name)
        assertEquals("me@gmail.com", github.login.username)
        assertEquals(1, github.login.passkeys.size)
        assertEquals("github.com", github.login.passkeys.single().rpId)
        assertTrue(github.login.totp.contains("algorithm=SHA256"))
        assertEquals(1_600_000_000_000L, github.created)

        assertEquals("Banks", items.single { it.name == "HDFC" }.folder)
        assertEquals("Banks/India", items.single { it.name == "SBI" }.folder)

        val passkeyOnly = items.single { it.name == "Passkey only" }
        assertEquals(listOf("https://example.com"), passkeyOnly.login.uris)
        assertEquals("x", passkeyOnly.login.username)

        val ssh = items.single { it.name == "Server" }
        assertEquals(ItemType.NOTE, ssh.type)
        assertTrue(ssh.fields.any { it.name == "Private key" && it.hidden && it.value == "cHJpdg" })
        assertTrue(ssh.fields.any { it.name == "Key comment" && !it.hidden && it.value == "laptop" })
    }
}
