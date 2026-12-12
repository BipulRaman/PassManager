package `in`.bipul.passman.autofill

import `in`.bipul.passman.vault.Item
import `in`.bipul.passman.vault.ItemType
import `in`.bipul.passman.vault.LoginKind

/**
 * Where autofill was asked to fill: a website ([webDomain]) or else an app ([packageName]).
 *
 * Any app can claim to show any website, so a website is only trusted from browsers verified by their
 * signing key ([TrustedBrowsers]): from other apps showing web pages ([browser] without [webDomain])
 * logins can be picked by hand, but are never offered on their own, nor tied to the app. [siteHint] is
 * the site such an app said it shows, only ever used to suggest a name.
 */
data class FillTarget(val packageName: String, val webDomain: String?, val browser: Boolean, val siteHint: String? = webDomain) {
    /** How it's stored in a login, and in the never-save list. */
    val uri: String? get() = when {
        webDomain != null -> Domains.webUri(webDomain)
        browser -> null
        else -> Domains.appUri(packageName)
    }

    companion object {
        /** [verifiedBrowser]: [packageName] is a browser signed with its real release key ([TrustedBrowsers]). */
        fun of(packageName: String, reportedDomain: String?, verifiedBrowser: Boolean): FillTarget {
            val knownBrowser = verifiedBrowser || packageName in Browsers.PACKAGES
            return FillTarget(
                packageName = packageName,
                webDomain = reportedDomain?.takeIf { verifiedBrowser },
                browser = knownBrowser || reportedDomain != null,
                siteHint = reportedDomain,
            )
        }
    }
}

/** Which logins belong on a [FillTarget]. */
class LoginMatcher(private val suffixes: PublicSuffixes) {

    /** 2: the exact website or app; 1: the same website (another host of it); 0: no. Only password logins fill. */
    fun score(item: Item, target: FillTarget): Int {
        if (item.type != ItemType.LOGIN || item.inTrash || item.kind != LoginKind.PASSWORD) return 0
        var best = 0
        for (uri in item.login.uris) {
            val score = if (target.webDomain != null) {
                val host = Domains.hostOf(uri) ?: continue
                when {
                    host == target.webDomain -> 2
                    suffixes.sameSite(host, target.webDomain) -> 1
                    else -> 0
                }
            } else {
                if (!target.browser && Domains.appOf(uri) == target.packageName) 2 else 0
            }
            if (score > best) best = score
        }
        return best
    }

    /** The logins for [target], best matches first, then by name. */
    fun matches(items: List<Item>, target: FillTarget): List<Item> = items
        .map { it to score(it, target) }
        .filter { it.second > 0 }
        .sortedWith(compareByDescending<Pair<Item, Int>> { it.second }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.first.name })
        .map { it.first }

    /** Whether [target] is in the never-save list (as the site, any host of it, or the app). */
    fun neverSave(neverSave: Set<String>, target: FillTarget): Boolean {
        val web = target.webDomain
        return neverSave.any { entry ->
            if (web != null) Domains.hostOf(entry)?.let { suffixes.sameSite(it, web) } == true else Domains.appOf(entry) == target.packageName
        }
    }
}
