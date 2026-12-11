package `in`.bipul.passman.formats

import `in`.bipul.passman.autofill.Domains
import `in`.bipul.passman.vault.Card
import `in`.bipul.passman.vault.CustomField
import `in`.bipul.passman.vault.Identity
import `in`.bipul.passman.vault.Item
import `in`.bipul.passman.vault.ItemType
import `in`.bipul.passman.vault.Login
import `in`.bipul.passman.vault.OldPassword

/**
 * Importing again and again without duplicates: an imported item that's already in the vault (the
 * same account on the same site, the same passkey, card, identity or note) updates that entry
 * instead of being added twice.
 *
 * Whether the imported copy is newer or stale is cross-checked first:
 * - password history: an imported password the vault entry has already replaced (it's in its
 *   history) is stale; an import whose history holds the vault's current password is newer;
 * - otherwise, when both say when they last changed (the source's own dates, or the export file's
 *   date), the later one wins.
 * A newer (or undated) import replaces the entry's details, keeping anything it leaves empty and
 * moving the replaced password into the history. A stale one only fills in what the entry lacks
 * (a 2FA code, a passkey, a website…) and never overwrites newer values.
 */
object ImportMerge {

    class Plan(
        /** Items new to the vault. */
        val added: List<Item>,
        /** Vault entries with newer details, filled gaps, or a 2FA code joined to them, in their updated form. */
        val updated: List<Item>,
        /** Imported items already in the vault as they are. */
        val unchanged: Int,
        /** Imported items older than the vault's copy, so the vault's version is kept. */
        val stale: Int,
        /** Of [updated], those that only got a 2FA code from a code-only import. */
        val linkedCodes: Int,
    ) {
        val changes: Int get() = added.size + updated.size
    }

    enum class Freshness { NEWER, STALE, UNKNOWN }

    private enum class Origin { VAULT, IMPORT }

    /** What importing [imported] into a vault holding [existing] does; [updateExisting] false only adds new items. */
    fun plan(imported: List<Item>, existing: List<Item>, updateExisting: Boolean = true, now: Long = System.currentTimeMillis()): Plan {
        val current = LinkedHashMap<String, Item>()
        existing.filter { !it.inTrash }.forEach { current[it.id] = it }
        val changed = LinkedHashSet<String>()
        val added = mutableListOf<Item>()
        var unchanged = 0
        var stale = 0
        for (incoming in imported.filter { !it.inTrash }) {
            val match = find(incoming, current.values, added)
            when {
                match == null -> added += incoming
                match.second == Origin.IMPORT -> {
                    // The same entry twice in one import: one item, with the newer details.
                    val at = added.indexOfFirst { it.id == match.first.id }
                    merge(match.first, incoming, now)?.let { added[at] = it }
                }
                !updateExisting -> unchanged++
                else -> {
                    val old = match.first
                    val merged = merge(old, incoming, now)
                    when {
                        merged != null -> {
                            current[merged.id] = merged
                            changed += merged.id
                        }
                        freshness(old, incoming) == Freshness.STALE && !sameDetails(old, incoming) -> stale++
                        else -> unchanged++
                    }
                }
            }
        }
        // 2FA codes on their own join the login of their service, or are skipped if already in the vault.
        val codes = TotpImport.plan(added, current.values.toList())
        val updated = LinkedHashMap<String, Item>()
        changed.forEach { updated[it] = current.getValue(it) }
        codes.updated.forEach { updated[it.id] = it }
        return Plan(codes.added, updated.values.toList(), unchanged + codes.skipped, stale, codes.linked)
    }

    /** Whether [a] and [b] are the same entry, whatever their details: the vault keeps one of them. */
    fun sameEntry(a: Item, b: Item): Boolean {
        if (a.type != b.type) return false
        return when (a.type) {
            ItemType.LOGIN -> {
                val ids = a.login.passkeys.map { it.credentialId }.toSet()
                if (ids.isNotEmpty() && b.login.passkeys.any { it.credentialId in ids }) return true
                if (user(a) != user(b)) return false
                val sitesA = sites(a)
                val sitesB = sites(b)
                when {
                    sitesA.isNotEmpty() && sitesB.isNotEmpty() -> sitesA.any { it in sitesB }
                    sitesA.isEmpty() && sitesB.isEmpty() -> title(a) == title(b) && title(a).isNotEmpty()
                    else -> false
                }
            }
            ItemType.CARD -> digits(a).isNotEmpty() && digits(a) == digits(b)
            ItemType.IDENTITY -> {
                val name = a.identity.fullName.trim().lowercase()
                name.isNotEmpty() && name == b.identity.fullName.trim().lowercase() &&
                    a.identity.email.trim().equals(b.identity.email.trim(), ignoreCase = true)
            }
            ItemType.NOTE -> title(a).isNotEmpty() && title(a) == title(b) && (title(a) != "untitled" || a.notes == b.notes)
        }
    }

    /** Whether [incoming] is a newer or a stale copy of the vault's [old] entry, or there's no telling. */
    fun freshness(old: Item, incoming: Item): Freshness {
        if (old.type == ItemType.LOGIN) {
            val theirs = incoming.login.password
            val ours = old.login.password
            if (theirs.isNotEmpty() && theirs != ours) {
                if (old.login.history.any { it.password == theirs }) return Freshness.STALE
                if (ours.isNotEmpty() && incoming.login.history.any { it.password == ours }) return Freshness.NEWER
            }
        }
        if (old.updated > 0 && incoming.updated > 0) return if (incoming.updated >= old.updated) Freshness.NEWER else Freshness.STALE
        return Freshness.UNKNOWN
    }

    /**
     * [old] updated with [incoming]'s details, or null if nothing changes. A newer (or undated)
     * [incoming] replaces values; a stale one only fills in what [old] lacks. [old]'s ID, name and
     * folder are kept either way.
     */
    fun merge(old: Item, incoming: Item, now: Long = System.currentTimeMillis()): Item? {
        val fresh = freshness(old, incoming) != Freshness.STALE
        val merged = combine(old, incoming, fresh, now)
        if (merged.sameContent(old)) return null
        // Dated by when its content last changed: the import's date when it's the newer copy.
        val updated = if (fresh) maxOf(old.updated, incoming.updated.takeIf { it > 0 } ?: now) else old.updated
        return merged.copy(updated = updated)
    }

    private fun combine(old: Item, incoming: Item, fresh: Boolean, now: Long): Item = old.copy(
        name = old.name.ifBlank { incoming.name },
        folder = old.folder.ifBlank { incoming.folder },
        favorite = old.favorite || incoming.favorite,
        notes = pick(fresh, old.notes, incoming.notes),
        fields = mergeFields(old.fields, incoming.fields, fresh),
        login = if (old.type == ItemType.LOGIN) mergeLogin(old.login, incoming.login, fresh, now) else old.login,
        card = if (old.type == ItemType.CARD) mergeCard(old.card, incoming.card, fresh) else old.card,
        identity = if (old.type == ItemType.IDENTITY) mergeIdentity(old.identity, incoming.identity, fresh) else old.identity,
    )

    /** Whether the two copies hold the same details, so a stale one isn't worth mentioning. */
    private fun sameDetails(old: Item, incoming: Item): Boolean {
        val replaced = combine(old, incoming, fresh = true, now = 0L)
        return replaced.copy(login = replaced.login.copy(history = old.login.history)).sameContent(old)
    }

    private fun find(incoming: Item, vault: Collection<Item>, added: List<Item>): Pair<Item, Origin>? {
        vault.firstOrNull { it.id == incoming.id && it.type == incoming.type }?.let { return it to Origin.VAULT }
        best(incoming, vault.filter { sameEntry(it, incoming) })?.let { return it to Origin.VAULT }
        return best(incoming, added.filter { sameEntry(it, incoming) })?.let { it to Origin.IMPORT }
    }

    /** Of several matching entries (the vault already had duplicates), the one with the same password, else the newest. */
    private fun best(incoming: Item, candidates: List<Item>): Item? =
        candidates.firstOrNull { it.type == ItemType.LOGIN && it.login.password == incoming.login.password && it.login.password.isNotEmpty() }
            ?: candidates.maxByOrNull { it.updated }

    /** A value from a [fresh] import replaces ours when it isn't empty; a stale one only fills an empty one. */
    private fun pick(fresh: Boolean, ours: String, theirs: String): String =
        if (fresh) theirs.ifBlank { ours } else ours.ifBlank { theirs }

    private fun mergeLogin(old: Login, theirs: Login, fresh: Boolean, now: Long): Login {
        val password = pick(fresh, old.password, theirs.password)
        val history = buildList {
            if (password != old.password && old.password.isNotEmpty()) add(OldPassword(old.password, now))
            addAll(old.history)
            if (fresh) addAll(theirs.history)
        }.filter { it.password.isNotEmpty() && it.password != password }
            .sortedByDescending { it.replaced }
            .distinctBy { it.password }
            .take(Login.HISTORY_SIZE)
        val totp = when {
            theirs.totp.isBlank() -> old.totp
            old.totp.isBlank() -> theirs.totp.trim()
            TotpImport.secretKey(old.totp) == TotpImport.secretKey(theirs.totp) -> old.totp
            fresh -> theirs.totp.trim()
            else -> old.totp
        }
        val known = old.uris.mapNotNull(::siteOf).toSet()
        val uris = old.uris + theirs.uris.filter { uri -> siteOf(uri)?.let { it !in known } ?: (uri !in old.uris) }.distinct()
        val passkeyIds = old.passkeys.map { it.credentialId }.toSet()
        return old.copy(
            username = old.username.ifBlank { theirs.username },
            password = password,
            uris = uris,
            totp = totp,
            history = history,
            passkeys = old.passkeys + theirs.passkeys.filter { it.credentialId !in passkeyIds },
        )
    }

    private fun mergeCard(old: Card, incoming: Card, fresh: Boolean): Card = Card(
        holder = pick(fresh, old.holder, incoming.holder),
        number = pick(fresh, old.number, incoming.number),
        brand = pick(fresh, old.brand, incoming.brand),
        expMonth = pick(fresh, old.expMonth, incoming.expMonth),
        expYear = pick(fresh, old.expYear, incoming.expYear),
        code = pick(fresh, old.code, incoming.code),
        pin = pick(fresh, old.pin, incoming.pin),
    )

    private fun mergeIdentity(old: Identity, incoming: Identity, fresh: Boolean): Identity = Identity(
        title = pick(fresh, old.title, incoming.title),
        firstName = pick(fresh, old.firstName, incoming.firstName),
        middleName = pick(fresh, old.middleName, incoming.middleName),
        lastName = pick(fresh, old.lastName, incoming.lastName),
        company = pick(fresh, old.company, incoming.company),
        email = pick(fresh, old.email, incoming.email),
        phone = pick(fresh, old.phone, incoming.phone),
        address1 = pick(fresh, old.address1, incoming.address1),
        address2 = pick(fresh, old.address2, incoming.address2),
        city = pick(fresh, old.city, incoming.city),
        state = pick(fresh, old.state, incoming.state),
        postalCode = pick(fresh, old.postalCode, incoming.postalCode),
        country = pick(fresh, old.country, incoming.country),
        username = pick(fresh, old.username, incoming.username),
        passport = pick(fresh, old.passport, incoming.passport),
        license = pick(fresh, old.license, incoming.license),
        nationalId = pick(fresh, old.nationalId, incoming.nationalId),
    )

    /** Same-named fields take the imported value (if it's the newer copy); others are kept or added. */
    private fun mergeFields(old: List<CustomField>, incoming: List<CustomField>, fresh: Boolean): List<CustomField> {
        val replaced = old.map { f ->
            val theirs = incoming.firstOrNull { it.name.isNotBlank() && it.name.equals(f.name, ignoreCase = true) }
            if (theirs != null && (fresh || f.value.isBlank())) theirs else f
        }
        val extra = incoming.filter { f -> f.name.isBlank() || old.none { it.name.equals(f.name, ignoreCase = true) } }
        return (replaced + extra).distinct()
    }

    private fun user(item: Item): String = item.login.username.trim().lowercase()

    private fun title(item: Item): String = item.name.trim().lowercase()

    private fun digits(item: Item): String = item.card.number.filter(Char::isDigit)

    private fun sites(item: Item): Set<String> = item.login.uris.mapNotNullTo(HashSet(), ::siteOf)

    /** A website's host without "www.", or "app:" and an app's package. */
    private fun siteOf(uri: String): String? = Domains.hostOf(uri)?.removePrefix("www.") ?: Domains.appOf(uri)?.let { "app:$it" }
}
