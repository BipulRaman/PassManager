package `in`.bipul.passman.formats

import `in`.bipul.passman.crypto.KdfParams
import `in`.bipul.passman.vault.Item
import `in`.bipul.passman.vault.ItemType
import `in`.bipul.passman.vault.Login
import `in`.bipul.passman.vault.Vault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class FormatsTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `Csv parses RFC 4180 quotes, multiline, BOM, semicolon and tab, and round-trips`() {
        val raw = "\uFEFFa,b,c\r\n\"hello, \"\"world\"\"\",\"line1\nline2\",plain\r\n"
        val parsed = Csv.parse(raw)
        assertEquals(listOf(listOf("a", "b", "c"), listOf("hello, \"world\"", "line1\nline2", "plain")), parsed)
        assertEquals(parsed, Csv.parse(Csv.write(parsed)))

        val semi = Csv.parse("name;url;username;password\nSite;https://a.test;u;p\n")
        assertEquals(listOf(listOf("name", "url", "username", "password"), listOf("Site", "https://a.test", "u", "p")), semi)

        val tsv = Csv.parse("name\turl\tusername\tpassword\nSite\thttps://a.test\tu\tp\n")
        assertEquals(2, tsv.size)
        assertEquals("https://a.test", tsv[1][1])
    }

    @Test
    fun `TextDecoding handles UTF-8, UTF-16LE, UTF-16BE and Windows-1252`() {
        val text = "caf\u00e9"
        assertEquals(text, TextDecoding.decode(("\uFEFF" + text).toByteArray(Charsets.UTF_8)))
        val utf16le = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charsets.UTF_16LE)
        assertEquals(text, TextDecoding.decode(utf16le))
        val utf16be = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + text.toByteArray(Charsets.UTF_16BE)
        assertEquals(text, TextDecoding.decode(utf16be))
        val win1252 = byteArrayOf('c'.code.toByte(), 'a'.code.toByte(), 'f'.code.toByte(), 0xE9.toByte())
        assertEquals(text, TextDecoding.decode(win1252))
    }

    @Test
    fun `Importer detects and parses Bitwarden JSON, encrypted Bitwarden, and PassManager vaults`() = runBlocking {
        val bwJson = """
            {
              "encrypted": false,
              "folders": [{"id": "f1", "name": "Work"}],
              "items": [
                {
                  "type": 1, "name": "GitHub", "folderId": "f1", "favorite": true, "notes": "dev",
                  "creationDate": "2025-01-01T00:00:00Z", "revisionDate": "2025-02-01T00:00:00Z",
                  "fields": [{"name": "PIN", "value": "9999", "type": 1}],
                  "passwordHistory": [{"password": "old", "lastUsedDate": "2024-01-01T00:00:00Z"}],
                  "login": {
                    "username": "alice", "password": "pw", "totp": "JBSWY3DPEHPK3PXP",
                    "uris": [{"uri": "https://github.com"}],
                    "fido2Credentials": [
                      {
                        "credentialId": "Y3JlZC0x",
                        "keyType": "public-key",
                        "keyAlgorithm": "ECDSA",
                        "keyCurve": "P-256",
                        "keyValue": "cGtjczgtZGVy",
                        "rpId": "github.com",
                        "rpName": "GitHub",
                        "userHandle": "dXNlci0x",
                        "userName": "alice",
                        "userDisplayName": "Alice",
                        "counter": "4",
                        "creationDate": "2025-01-15T12:00:00Z"
                      }
                    ]
                  }
                },
                {"type": 2, "name": "Secret Note", "notes": "hello"},
                {"type": 3, "name": "Amex", "card": {"cardholderName": "Alice", "number": "3714", "brand": "Amex", "expMonth": "05", "expYear": "2028", "code": "1234"}},
                {"type": 4, "name": "Home", "identity": {"firstName": "Alice", "lastName": "Smith", "email": "a@example.com"}},
                {"type": 5, "name": "Deploy key", "sshKey": {"privateKey": "priv", "publicKey": "pub", "keyFingerprint": "SHA256:abc"}},
                {"type": 1, "name": "Deleted", "deletedDate": "2025-03-01T00:00:00Z", "login": {"username": "x", "password": "y"}}
              ]
            }
        """.trimIndent()
        val res = Importer.read(bwJson.toByteArray()) as ImportResult.Items
        assertEquals(ImportSource.BITWARDEN, res.source)
        assertEquals(5, res.items.size)
        val login = res.items[0]
        assertEquals(ItemType.LOGIN, login.type)
        assertEquals("Work", login.folder)
        assertTrue(login.favorite)
        assertEquals("alice", login.login.username)
        assertEquals(1, login.fields.size)
        assertTrue(login.fields[0].hidden)
        assertEquals(1, login.login.history.size)
        assertEquals(1, login.login.passkeys.size)
        val pk = login.login.passkeys.single()
        assertEquals("Y3JlZC0x", pk.credentialId)
        assertEquals("github.com", pk.rpId)
        assertEquals("GitHub", pk.rpName)
        assertEquals("alice", pk.userName)
        assertEquals("cGtjczgtZGVy", pk.privateKey)
        assertEquals(4L, pk.signCount)
        assertTrue(pk.created > 0L)
        assertEquals(ItemType.NOTE, res.items[1].type)
        assertEquals(ItemType.CARD, res.items[2].type)
        assertEquals("3714", res.items[2].card.number)
        assertEquals(ItemType.IDENTITY, res.items[3].type)
        assertEquals("Alice Smith", res.items[3].identity.fullName)
        assertEquals(ItemType.NOTE, res.items[4].type)
        assertEquals(3, res.items[4].fields.size)

        val encBw = """{"encrypted": true, "items": []}"""
        assertEquals(ImportResult.EncryptedBitwarden, Importer.read(encBw.toByteArray()))

        // PassManager vault file
        val vault = Vault(temp.newFolder(), KdfParams(128, 1, 1), io = Dispatchers.Unconfined, cpu = Dispatchers.Unconfined)
        vault.create("pass1234")
        val pmResult = Importer.read(vault.fileBytes()!!)
        assertTrue(pmResult is ImportResult.Encrypted)
    }

    @Test
    fun `Importer detects Chrome, Firefox, Bitwarden CSV, LastPass, KeePassXC, 1Password, Apple, Proton and generic CSV`() {
        val chrome = "name,url,username,password,note\nGitHub,https://github.com,alice,pw,dev\n"
        val rChrome = Importer.read(chrome.toByteArray()) as ImportResult.Items
        assertEquals(ImportSource.CHROME, rChrome.source)
        assertEquals(1, rChrome.items.size)

        val firefox = "url,username,password,httpRealm,formActionOrigin\nchrome://FirefoxAccounts,a,b,,\nhttps://example.com,bob,pw2,,\n"
        val rFirefox = Importer.read(firefox.toByteArray()) as ImportResult.Items
        assertEquals(ImportSource.FIREFOX, rFirefox.source)
        assertEquals(1, rFirefox.items.size)
        assertEquals("example.com", rFirefox.items[0].name)

        val bwCsv = "folder,favorite,type,name,notes,fields,reprompt,login_uri,login_username,login_password,login_totp\nWork,1,login,GitLab,n,\"PIN: 1234\",0,\"https://gitlab.com,https://git.co\",u,p,JBSWY3DPEHPK3PXP\n,0,note,Recovery,codes,,,,, ,\n"
        val rBw = Importer.read(bwCsv.toByteArray()) as ImportResult.Items
        assertEquals(ImportSource.BITWARDEN, rBw.source)
        assertEquals(2, rBw.items.size)
        assertEquals(2, rBw.items[0].login.uris.size)
        assertEquals(ItemType.NOTE, rBw.items[1].type)

        val lp = """
            url,username,password,totp,extra,name,grouping,fav
            https://bank.test,u,p,,memo,Bank,Finance,1
            http://sn,,,,"NoteType:Credit Card
            Name on Card:Alice
            Type:Visa
            Number:4111
            Security Code:123
            Expiration Date:March,2029",My Visa,Cards,0
            http://sn,,,,"NoteType:Address
            First Name:Alice
            Last Name:Smith
            Email Address:a@test.com",My Address,,0
            http://sn,,,,"Just a note",Plain Note,,0
        """.trimIndent()
        val rLp = Importer.read(lp.toByteArray()) as ImportResult.Items
        assertEquals(ImportSource.LASTPASS, rLp.source)
        assertEquals(4, rLp.items.size)
        assertEquals(ItemType.LOGIN, rLp.items[0].type)
        assertEquals(ItemType.CARD, rLp.items[1].type)
        assertEquals("3", rLp.items[1].card.expMonth)
        assertEquals("2029", rLp.items[1].card.expYear)
        assertEquals(ItemType.IDENTITY, rLp.items[2].type)
        assertEquals("Alice Smith", rLp.items[2].identity.fullName)
        assertEquals(ItemType.NOTE, rLp.items[3].type)

        val kpxc = "Group,Title,Username,Password,URL,Notes,TOTP\nRoot/Email,Fastmail,me,pw,https://fastmail.com,hi,\n"
        val rKpxc = Importer.read(kpxc.toByteArray()) as ImportResult.Items
        assertEquals(ImportSource.KEEPASSXC, rKpxc.source)
        assertEquals("Email", rKpxc.items[0].folder)

        val onePass = "Title,Url,Username,Password,OTPAuth,Favorite,Archived,Tags,Notes\nSite,https://s.test,u,p,,true,false,,\n"
        assertEquals(ImportSource.ONEPASSWORD, (Importer.read(onePass.toByteArray()) as ImportResult.Items).source)

        val apple = "Title,URL,Username,Password,Notes,OTPAuth\nSite,https://s.test,u,p,,\n"
        assertEquals(ImportSource.APPLE, (Importer.read(apple.toByteArray()) as ImportResult.Items).source)

        val proton = "name,url,email,username,password,note,totp,vault,type\nSite,https://s.test,a@b.c,alice,p,, ,Personal,login\n"
        val rProton = Importer.read(proton.toByteArray()) as ImportResult.Items
        assertEquals(ImportSource.PROTON, rProton.source)
        assertEquals("alice", rProton.items[0].login.username)
        assertEquals("Email", rProton.items[0].fields.single().name)

        assertEquals(ImportResult.Unknown, Importer.read("just random text".toByteArray()))
    }

    @Test
    fun `Exporter writes active logins with scheme and totp and round-trips through Importer`() {
        val items = listOf(
            Item(type = ItemType.LOGIN, name = "GitHub", notes = "dev", login = Login("alice", "pw1", listOf("github.com"), "JBSWY3DPEHPK3PXP")),
            Item(type = ItemType.LOGIN, name = "App Only", login = Login("bob", "pw2", listOf("androidapp://com.example.app"))),
            Item(type = ItemType.LOGIN, name = "Trashed", login = Login("x", "y"), deleted = 10L),
            Item(type = ItemType.NOTE, name = "Note", notes = "secret"),
        )
        assertEquals(2, Exporter.csvCount(items))
        val csv = Exporter.csv(items)
        val reimported = Importer.read(csv.toByteArray()) as ImportResult.Items
        assertEquals(2, reimported.items.size)
        val gh = reimported.items.first { it.name == "GitHub" }
        assertEquals(listOf("https://github.com"), gh.login.uris)
        assertEquals("JBSWY3DPEHPK3PXP", gh.login.totp)
        val app = reimported.items.first { it.name == "App Only" }
        assertEquals(listOf("androidapp://com.example.app"), app.login.uris)
    }

    @Test
    fun `Duplicates matches same login across name and www differences`() {
        val a = Item(type = ItemType.LOGIN, name = "GitHub", login = Login("Alice", "pw", listOf("https://www.github.com/login")))
        val b = Item(type = ItemType.LOGIN, name = "My GitHub", login = Login("alice", "pw", listOf("https://github.com")))
        val c = Item(type = ItemType.LOGIN, name = "GitHub", login = Login("bob", "pw", listOf("https://github.com")))
        assertEquals(Duplicates.key(a), Duplicates.key(b))
        assertNotEquals(Duplicates.key(a), Duplicates.key(c))
    }
}
