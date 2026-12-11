package `in`.bipul.passman.formats

import `in`.bipul.passman.crypto.KdfParams
import `in`.bipul.passman.otp.Base32
import `in`.bipul.passman.otp.OtpSecret
import `in`.bipul.passman.vault.Card
import `in`.bipul.passman.vault.Item
import `in`.bipul.passman.vault.ItemType
import `in`.bipul.passman.vault.Login
import `in`.bipul.passman.vault.LoginKind
import `in`.bipul.passman.vault.OldPassword
import `in`.bipul.passman.vault.Passkey
import `in`.bipul.passman.vault.Vault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
    fun `sameEntry matches the same account across name and www differences`() {
        val a = Item(type = ItemType.LOGIN, name = "GitHub", login = Login("Alice", "pw", listOf("https://www.github.com/login")))
        val b = Item(type = ItemType.LOGIN, name = "My GitHub", login = Login("alice", "pw2", listOf("https://github.com")))
        val c = Item(type = ItemType.LOGIN, name = "GitHub", login = Login("bob", "pw", listOf("https://github.com")))
        assertTrue(ImportMerge.sameEntry(a, b))
        assertFalse(ImportMerge.sameEntry(a, c))
        assertTrue(ImportMerge.sameEntry(Item(type = ItemType.CARD, name = "x", card = Card(number = "4111 1111 1111 1111")), Item(type = ItemType.CARD, name = "y", card = Card(number = "4111111111111111"))))
    }

    @Test
    fun `incremental import updates entries with newer details, keeps newer vault copies, and adds only what's new`() {
        val vault = listOf(
            Item(id = "gh", type = ItemType.LOGIN, name = "GitHub", login = Login("alice", "old-pw", listOf("https://github.com")), created = 1_000, updated = 1_000),
            Item(id = "mail", type = ItemType.LOGIN, name = "Mail", login = Login("me", "same", listOf("https://mail.example")), updated = 1_000),
            Item(id = "bank", type = ItemType.LOGIN, name = "Bank", login = Login("me", "bank-now", listOf("https://bank.example"), history = listOf(OldPassword("bank-old", 500))), updated = 500),
            Item(id = "shop", type = ItemType.LOGIN, name = "Shop", login = Login("me", "shop-now", listOf("https://shop.example")), updated = 9_000),
            Item(id = "wiki", type = ItemType.LOGIN, name = "Wiki", login = Login("me", "wiki-1", listOf("https://wiki.example")), updated = 9_000),
        )
        // A CSV export made at t=3000: every row is dated by the file.
        val csv = """
            name,url,username,password,totp
            GitHub,https://www.github.com/login,alice,new-pw,
            GitHub,https://github.com,alice,new-pw,
            Mail,https://mail.example,me,same,
            Bank,https://bank.example,me,bank-old,
            Shop,https://shop.example,me,shop-older,JBSWY3DPEHPK3PXP
            New,https://new.example,me,fresh,
        """.trimIndent()
        val imported = (Importer.read(csv.toByteArray(), exported = 3_000L) as ImportResult.Items).items
        // An older copy whose history shows it replaced the vault's password is still the newer one.
        val wiki = Item(type = ItemType.LOGIN, name = "Wiki", login = Login("me", "wiki-2", listOf("https://wiki.example"), history = listOf(OldPassword("wiki-1", 100))), updated = 100)

        val plan = ImportMerge.plan(imported + wiki, vault, now = 10_000L)
        // Shop's 2FA code becomes a 2FA entry of its own, never part of the Shop password login.
        assertEquals(listOf("Shop", "New"), plan.added.map { it.name })
        assertEquals(listOf(LoginKind.TOTP, LoginKind.PASSWORD), plan.added.map { it.kind })
        assertEquals(setOf("gh", "wiki"), plan.updated.map { it.id }.toSet())
        assertEquals(2, plan.unchanged) // Mail, and GitHub's second row
        assertEquals(2, plan.stale) // Bank: its password was already replaced; Shop: the vault's copy is newer

        val gh = plan.updated.single { it.id == "gh" }
        assertEquals("new-pw", gh.login.password)
        assertEquals(listOf("old-pw"), gh.login.history.map { it.password })
        assertEquals(listOf("https://github.com"), gh.login.uris)
        assertEquals("GitHub", gh.name)
        assertEquals(3_000L, gh.updated)

        val shopCode = plan.added.first()
        assertEquals("JBSWY3DPEHPK3PXP", shopCode.login.totp)
        assertEquals("", shopCode.login.password)
        assertEquals("me", shopCode.login.username)

        assertEquals("wiki-2", plan.updated.single { it.id == "wiki" }.login.password)
        assertEquals(ImportMerge.Freshness.STALE, ImportMerge.freshness(vault[2], imported.single { it.name == "Bank" }))

        // "Only add new" leaves every vault entry as it is.
        val onlyNew = ImportMerge.plan(imported, vault, updateExisting = false, now = 10_000L)
        assertEquals(2, onlyNew.added.size)
        assertTrue(onlyNew.updated.isEmpty())

        // The same file again, after importing it: nothing left to do.
        val after = vault.map { old -> plan.updated.firstOrNull { it.id == old.id } ?: old } + plan.added
        val again = ImportMerge.plan(imported, after, now = 20_000L)
        assertEquals(0, again.changes)
    }

    @Test
    fun `imports keep passwords, 2FA codes and passkeys as separate entries`() {
        val pk = Passkey(credentialId = "Y3JlZC0x", rpId = "github.com", rpName = "GitHub", userHandle = "dTE", userName = "alice", privateKey = "a2V5")
        val combined = Item(
            type = ItemType.LOGIN, name = "GitHub", notes = "n", favorite = true,
            login = Login("alice", "pw", listOf("https://github.com"), totp = "otpauth://totp/GitHub:alice?secret=GEZDGNBVGY3TQOJQ&issuer=GitHub", passkeys = listOf(pk)),
        )
        val parts = combined.separated()
        assertEquals(listOf(LoginKind.PASSWORD, LoginKind.TOTP, LoginKind.PASSKEY), parts.map { it.kind })
        assertEquals(combined.id, parts[0].id)
        assertEquals(3, parts.map { it.id }.toSet().size)
        assertEquals("pw", parts[0].login.password)
        assertTrue(parts[0].login.totp.isEmpty() && parts[0].login.passkeys.isEmpty())
        assertEquals("n", parts[0].notes)
        assertTrue(parts[0].favorite)
        assertEquals("", parts[1].login.password)
        assertEquals("alice", parts[1].login.username)
        assertEquals(listOf("https://github.com"), parts[1].login.uris)
        assertEquals(listOf(pk), parts[2].login.passkeys)
        assertTrue(parts[2].login.password.isEmpty() && parts[2].login.totp.isEmpty())
        val single = Item(type = ItemType.LOGIN, name = "x", login = Login("u", "p"))
        assertEquals(listOf(single), single.separated())

        // Importing the combined login next to the same account's password: its 2FA code and passkey
        // become entries of their own; nothing joins the password login. A known 2FA code is skipped.
        val vault = listOf(
            Item(id = "pw", type = ItemType.LOGIN, name = "GitHub", login = Login("alice", "pw", listOf("https://github.com")), updated = 1),
            Item(id = "code", type = ItemType.LOGIN, name = "AWS", login = Login("ops", totp = "JBSWY3DPEHPK3PXP"), updated = 1),
        )
        val aws = TotpImport.itemFor(OtpSecret(Base32.decode("JBSWY3DPEHPK3PXP")!!, issuer = "Amazon Web Services", account = "ops"))
        val plan = ImportMerge.plan(listOf(combined.copy(id = Item.newId(), notes = "", favorite = false), aws), vault, now = 5)
        assertEquals(listOf(LoginKind.TOTP, LoginKind.PASSKEY), plan.added.map { it.kind })
        assertTrue(plan.updated.isEmpty())
        assertEquals(2, plan.unchanged)
    }
    @Test
    fun `authenticator app exports and otpauth lists import as named 2FA logins`() {
        val aegis = """{"version":1,"header":{"slots":null,"params":null},"db":{"version":2,"entries":[
            {"type":"totp","name":"alice@example.com","issuer":"GitHub","info":{"secret":"JBSWY3DPEHPK3PXP","algo":"SHA256","digits":8,"period":30}},
            {"type":"hotp","name":"counter","issuer":"Old","info":{"secret":"JBSWY3DPEHPK3PXP","algo":"SHA1","digits":6,"counter":1}},
            {"type":"steam","name":"gamer","issuer":"Steam","info":{"secret":"JBSWY3DPEHPK3PXP","algo":"SHA1","digits":5,"period":30}}]}}"""
        val aegisCodes = (TotpImport.readFile(aegis) as TotpImport.FileResult.Codes).secrets
        assertEquals(listOf("GitHub", "Steam"), aegisCodes.map { it.issuer })
        assertEquals("SHA256", aegisCodes[0].algorithm)
        assertEquals(8, aegisCodes[0].digits)
        assertEquals("STEAM", aegisCodes[1].algorithm)
        assertEquals(TotpImport.FileResult.Encrypted, TotpImport.readFile("""{"version":1,"header":{"slots":[{}]},"db":"c2VjcmV0"}"""))

        val twoFas = """{"services":[{"name":"Dropbox","secret":"JBSWY3DPEHPK3PXP","otp":{"account":"bob","digits":6,"period":30,"algorithm":"SHA1","tokenType":"TOTP"}}],"schemaVersion":4}"""
        val dropbox = (TotpImport.readFile(twoFas) as TotpImport.FileResult.Codes).secrets.single()
        assertEquals("Dropbox", dropbox.issuer)
        assertEquals("bob", dropbox.account)

        val andOtp = """[{"secret":"JBSWY3DPEHPK3PXP","issuer":"Slack","label":"carol","digits":6,"type":"TOTP","algorithm":"SHA1","period":30}]"""
        assertEquals("Slack", (TotpImport.readFile(andOtp) as TotpImport.FileResult.Codes).secrets.single().issuer)

        val list = "otpauth://totp/Ente:dave?secret=JBSWY3DPEHPK3PXP&issuer=Ente\notpauth://totp/Proton%20Mail:erin?secret=GEZDGNBVGY3TQOJQ&issuer=Proton%20Mail\n"
        val result = Importer.read(list.toByteArray()) as ImportResult.Items
        assertEquals(ImportSource.AUTHENTICATOR, result.source)
        assertEquals(listOf("Ente", "Proton Mail"), result.items.map { it.name })
        assertEquals(listOf("dave", "erin"), result.items.map { it.login.username })
        assertEquals(ImportResult.EncryptedAuthenticator, Importer.read("""{"servicesEncrypted":"abc","services":[]}""".toByteArray()))

        // A CSV row holding only a 2FA code is kept, named after the code's service.
        val csv = Importer.read("name,totp\n,otpauth://totp/GitLab:frank?secret=JBSWY3DPEHPK3PXP&issuer=GitLab\n".toByteArray()) as ImportResult.Items
        assertEquals("GitLab", csv.items.single().name)
    }
}
