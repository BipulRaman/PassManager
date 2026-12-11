package `in`.bipul.passman.autofill

import android.content.Context
import `in`.bipul.passman.R
import `in`.bipul.passman.vault.Login
import java.net.IDN

/** Reading websites and apps out of a login's URIs. */
object Domains {
    /**
     * The host of website [uri], lower-case and in ASCII (punycode): "https://www.GitHub.com/login"
     * and "github.com" give "www.github.com" and "github.com". Null for apps and non-websites.
     */
    fun hostOf(uri: String): String? {
        var s = uri.trim()
        if (s.isEmpty() || s.startsWith(Login.APP_SCHEME, ignoreCase = true)) return null
        val scheme = s.indexOf("://")
        if (scheme >= 0) {
            val name = s.substring(0, scheme).lowercase()
            if (name != "http" && name != "https") return null
            s = s.substring(scheme + 3)
        }
        val end = s.indexOfAny(charArrayOf('/', '?', '#', '\\'))
        if (end >= 0) s = s.substring(0, end)
        s = s.substringAfterLast('@')
        if (s.startsWith("[")) {
            val close = s.indexOf(']')
            return if (close > 1) s.substring(0, close + 1).lowercase() else null
        }
        val colon = s.lastIndexOf(':')
        if (colon >= 0) s = s.substring(0, colon)
        s = s.trimEnd('.').lowercase()
        if (s.isEmpty() || s.any { it.isWhitespace() || it == '%' }) return null
        return toAscii(s)
    }

    /** The app of an androidapp:// URI. */
    fun appOf(uri: String): String? {
        val s = uri.trim()
        if (!s.startsWith(Login.APP_SCHEME, ignoreCase = true)) return null
        return s.substring(Login.APP_SCHEME.length).trim().trimEnd('/').takeIf { it.isNotEmpty() }
    }

    fun appUri(packageName: String): String = Login.APP_SCHEME + packageName

    /** How a website is written in a new login: https://host. */
    fun webUri(host: String): String = "https://$host"

    fun isIpAddress(host: String): Boolean =
        host.startsWith("[") || host.contains(':') || IPV4.matches(host)

    /** This device or the local network: localhost, 10.x, 192.168.x, 172.16–31.x, *.local… */
    fun isLocal(host: String): Boolean {
        val h = host.lowercase().trim('[', ']')
        if (h == "localhost" || h.endsWith(".localhost") || h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".home.arpa") || h.endsWith(".internal")) return true
        if (h == "::1" || h.startsWith("fe80:") || h.startsWith("fc") || h.startsWith("fd")) return h.contains(':')
        if (!IPV4.matches(h)) return !h.contains('.')
        val p = h.split('.').map { it.toInt() }
        return p[0] == 10 || p[0] == 127 || (p[0] == 192 && p[1] == 168) || (p[0] == 172 && p[1] in 16..31) || (p[0] == 169 && p[1] == 254)
    }

    fun toAscii(host: String): String = if (host.all { it.code < 128 }) host else try {
        IDN.toASCII(host, IDN.ALLOW_UNASSIGNED).lowercase()
    } catch (e: IllegalArgumentException) {
        host
    }

    private val IPV4 = Regex("""^(25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)(\.(25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)){3}$""")
}

/**
 * The Public Suffix List: the parts of host names under which anyone can register their own site
 * (com, co.uk, github.io…). A login is offered on every host of its site (www.github.com and
 * github.com), but never across sites that merely share a suffix (two different *.github.io pages).
 */
class PublicSuffixes(lines: Sequence<String>) {
    private val exact = HashSet<String>()
    private val wildcard = HashSet<String>()
    private val exception = HashSet<String>()

    init {
        for (line in lines) {
            val rule = line.trim().substringBefore(' ').substringBefore('\t')
            if (rule.isEmpty() || rule.startsWith("//")) continue
            when {
                rule.startsWith("!") -> exception += Domains.toAscii(rule.substring(1).lowercase())
                rule.startsWith("*.") -> wildcard += Domains.toAscii(rule.substring(2).lowercase())
                else -> exact += Domains.toAscii(rule.lowercase())
            }
        }
    }

    /**
     * The registrable domain of [host]: accounts.google.com → google.com, a.b.example.co.uk →
     * example.co.uk. Null for IP addresses, single labels and public suffixes themselves (github.io).
     */
    fun registrable(host: String): String? {
        val h = host.trimEnd('.').lowercase()
        if (h.isEmpty() || Domains.isIpAddress(h)) return null
        val labels = h.split('.')
        if (labels.size < 2 || labels.any { it.isEmpty() }) return null
        var suffixStart = labels.size - 1
        for (i in labels.indices) {
            val candidate = labels.subList(i, labels.size).joinToString(".")
            if (candidate in exception) {
                suffixStart = i + 1
                break
            }
            if (candidate in exact) {
                suffixStart = i
                break
            }
            if (i + 1 < labels.size && labels.subList(i + 1, labels.size).joinToString(".") in wildcard) {
                suffixStart = i
                break
            }
        }
        if (suffixStart == 0) return null
        return labels.subList(suffixStart - 1, labels.size).joinToString(".")
    }

    /** Whether hosts [a] and [b] are the same site: the same host, or the same registrable domain. */
    fun sameSite(a: String, b: String): Boolean {
        if (a == b) return true
        val ra = registrable(a) ?: return false
        return ra == registrable(b)
    }

    companion object {
        @Volatile
        private var shared: PublicSuffixes? = null

        fun get(context: Context): PublicSuffixes = shared ?: synchronized(this) {
            shared ?: context.resources.openRawResource(R.raw.public_suffix_list).bufferedReader().use { r ->
                PublicSuffixes(r.lineSequence())
            }.also { shared = it }
        }
    }
}
