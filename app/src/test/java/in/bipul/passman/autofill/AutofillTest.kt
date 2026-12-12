package `in`.bipul.passman.autofill

import android.text.InputType
import `in`.bipul.passman.vault.Item
import `in`.bipul.passman.vault.ItemType
import `in`.bipul.passman.vault.Login
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class AutofillTest {

    private val suffixes by lazy { PublicSuffixes.get(RuntimeEnvironment.getApplication()) }

    @Test
    fun `Domains parses hosts, IDN, IPv6, apps and local addresses`() {
        assertEquals("www.github.com", Domains.hostOf("https://user:pass@www.GitHub.com:443/login?a=1#b"))
        assertEquals("github.com", Domains.hostOf("github.com."))
        assertEquals("[::1]", Domains.hostOf("http://[::1]:8080/"))
        assertEquals("xn--mnchen-3ya.de", Domains.hostOf("https://m\u00fcnchen.de/path"))
        assertNull(Domains.hostOf("androidapp://com.github.android"))
        assertNull(Domains.hostOf("ftp://files.example.com"))
        assertNull(Domains.hostOf(""))

        assertEquals("com.github.android", Domains.appOf("androidapp://com.github.android/"))
        assertNull(Domains.appOf("https://github.com"))

        assertTrue(Domains.isLocal("localhost"))
        assertTrue(Domains.isLocal("127.0.0.1"))
        assertTrue(Domains.isLocal("10.1.2.3"))
        assertTrue(Domains.isLocal("192.168.1.1"))
        assertTrue(Domains.isLocal("172.16.0.1"))
        assertTrue(Domains.isLocal("172.31.255.254"))
        assertFalse(Domains.isLocal("172.32.0.1"))
        assertTrue(Domains.isLocal("nas.local"))
        assertTrue(Domains.isLocal("::1"))
        assertFalse(Domains.isLocal("example.com"))
    }

    @Test
    fun `PublicSuffixes handles multi-level TLDs, private suffixes like github_io, and exceptions`() {
        assertEquals("google.com", suffixes.registrable("accounts.google.com"))
        assertEquals("example.co.uk", suffixes.registrable("a.b.example.co.uk"))
        assertEquals("alice.github.io", suffixes.registrable("alice.github.io"))
        assertNull(suffixes.registrable("github.io"))
        assertNull(suffixes.registrable("192.168.1.1"))
        assertNull(suffixes.registrable("localhost"))

        assertTrue(suffixes.sameSite("accounts.google.com", "mail.google.com"))
        assertFalse("Separate github.io sites must never share logins", suffixes.sameSite("alice.github.io", "bob.github.io"))
        assertTrue(suffixes.sameSite("a.alice.github.io", "alice.github.io"))
        // Exception rule !www.ck under *.ck
        assertEquals("www.ck", suffixes.registrable("www.ck"))
    }

    @Test
    fun `FillTarget and LoginMatcher never trust webDomain from non-browsers and rank exact matches first`() {
        val matcher = LoginMatcher(suffixes)
        val exact = Item(id = "exact", type = ItemType.LOGIN, name = "Login", login = Login("u", "p", listOf("https://accounts.example.com")))
        val sub = Item(id = "sub", type = ItemType.LOGIN, name = "Main", login = Login("u", "p", listOf("https://example.com")))
        val app = Item(id = "app", type = ItemType.LOGIN, name = "Evil", login = Login("u", "p", listOf("androidapp://com.evil.app")))
        val otherSite = Item(id = "other", type = ItemType.LOGIN, name = "Other", login = Login("u", "p", listOf("https://bob.github.io")))
        val trashed = Item(id = "trash", type = ItemType.LOGIN, name = "Old", login = Login("u", "p", listOf("https://accounts.example.com")), deleted = 1L)
        val all = listOf(sub, exact, app, otherSite, trashed)

        // Browser verified by its signing key: trusts webDomain, ranks exact host before sibling subdomain
        val chrome = FillTarget.of("com.android.chrome", "accounts.example.com", verifiedBrowser = true)
        assertEquals("accounts.example.com", chrome.webDomain)
        assertEquals(listOf("exact", "sub"), matcher.matches(all, chrome).map { it.id })

        // Untrusted app claiming a webDomain: must NOT match web logins OR app logins automatically
        val spoofed = FillTarget.of("com.evil.app", "accounts.example.com", verifiedBrowser = false)
        assertNull(spoofed.webDomain)
        assertTrue(spoofed.browser)
        assertNull(spoofed.uri)
        assertEquals(emptyList<Item>(), matcher.matches(all, spoofed))

        // An app named like a browser but not signed with its key is just as untrusted
        val fakeChrome = FillTarget.of("com.android.chrome", "accounts.example.com", verifiedBrowser = false)
        assertNull(fakeChrome.webDomain)
        assertEquals(emptyList<Item>(), matcher.matches(all, fakeChrome))

        // Native app without reported webDomain: matches androidapp:// URI
        val native = FillTarget.of("com.evil.app", null, verifiedBrowser = false)
        assertFalse(native.browser)
        assertEquals("androidapp://com.evil.app", native.uri)
        assertEquals(listOf("app"), matcher.matches(all, native).map { it.id })

        // Never-save matches subdomains and apps
        val never = setOf("https://example.com", "androidapp://com.evil.app")
        assertTrue(matcher.neverSave(never, chrome))
        assertTrue(matcher.neverSave(never, native))
        assertFalse(matcher.neverSave(never, FillTarget.of("com.android.chrome", "other.test", verifiedBrowser = true)))
    }

    @Test
    fun `FormParser finds login fields from hints, HTML attributes, InputType and heuristics`() {
        // Explicit autofill hints + change password form
        val changeForm = FormParser.parse(
            listOf(
                FormField("u", hints = listOf("username"), value = "alice"),
                FormField("cur", hints = listOf("password"), value = "old"),
                FormField("new", hints = listOf("newPassword"), value = "fresh"),
            ),
        )
        assertEquals(listOf("u"), changeForm.usernames.map { it.key })
        assertEquals(listOf("cur"), changeForm.passwords.map { it.key })
        assertEquals(listOf("new"), changeForm.newPasswords.map { it.key })
        assertEquals("alice", changeForm.typedUsername)
        assertEquals("fresh", changeForm.typedPassword)

        // HTML form with hidden CSRF, search box, OTP field, email and password
        val htmlForm = FormParser.parse(
            listOf(
                FormField("csrf", htmlTag = "input", htmlAttributes = mapOf("type" to "hidden", "name" to "password_token")),
                FormField("q", htmlTag = "input", htmlAttributes = mapOf("type" to "search", "name" to "q")),
                FormField("email", htmlTag = "input", htmlAttributes = mapOf("type" to "email", "autocomplete" to "username")),
                FormField("pw", htmlTag = "input", htmlAttributes = mapOf("type" to "password", "autocomplete" to "current-password")),
                FormField("otp", htmlTag = "input", htmlAttributes = mapOf("type" to "text", "autocomplete" to "one-time-code")),
            ),
        )
        assertEquals(listOf("email"), htmlForm.usernames.map { it.key })
        assertEquals(listOf("pw"), htmlForm.passwords.map { it.key })

        // Native Android InputType + positional username fallback
        val nativeForm = FormParser.parse(
            listOf(
                FormField("field1", inputType = InputType.TYPE_CLASS_TEXT),
                FormField("field2", inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD),
            ),
        )
        assertEquals(listOf("field1"), nativeForm.usernames.map { it.key })
        assertEquals(listOf("field2"), nativeForm.passwords.map { it.key })

        // Two-step sign-in: username only with explicit email/username hint still counts
        val twoStep = FormParser.parse(listOf(FormField("em", inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)))
        assertFalse(twoStep.isEmpty)
        assertEquals(listOf("em"), twoStep.usernames.map { it.key })

        // Unrelated form (coupon + search) produces empty LoginForm
        val unrelated = FormParser.parse(listOf(FormField("c", hint = "Promo code"), FormField("s", hint = "Search")))
        assertTrue(unrelated.isEmpty)
    }
}
