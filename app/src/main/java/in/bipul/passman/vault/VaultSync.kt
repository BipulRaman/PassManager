package `in`.bipul.passman.vault

/**
 * Syncing phones through one backup file, three ways: the file as this phone last wrote or synced it
 * (the base), this phone's vault, and the file as it is now (changed on another phone). Each entry's
 * change is worked out on its own: made on the other phone (incoming), made here (outgoing), or made
 * differently on both (a conflict the user settles). Without a base (the first sync with a file),
 * nothing can be told deleted, so everything on either side is kept.
 *
 * Nothing here changes the vault: [analyze] says what's different, for the user to review, and
 * [merge] builds the result the user agreed to.
 */
object VaultSync {

    enum class Side { THIS_PHONE, OTHER }

    enum class ChangeType { ADDED, EDITED, TRASHED, RESTORED, DELETED }

    /** What a change touched; never the values themselves, which stay out of sight in the review. */
    enum class Field { NAME, USERNAME, PASSWORD, CODE, PASSKEY, WEBSITES, NOTES, FOLDER, FAVORITE, FIELDS, CARD, IDENTITY }

    /** An entry changed on one side: [item] as it is after the change (before it, for [ChangeType.DELETED]). */
    data class Change(val id: String, val type: ChangeType, val item: Item, val fields: Set<Field>)

    /** An entry changed differently on both sides since the last sync; null: deleted for good on that side. */
    data class Conflict(val id: String, val local: Item?, val remote: Item?) {
        val item: Item get() = local ?: remote!!

        /** The newer edit; an edit always beats a deletion. */
        val suggested: Side
            get() = when {
                local == null -> Side.OTHER
                remote == null -> Side.THIS_PHONE
                remote.updated > local.updated -> Side.OTHER
                else -> Side.THIS_PHONE
            }
    }

    class Analysis(
        /** Made on the other phone: syncing brings them here. */
        val incoming: List<Change>,
        /** Made on this phone and not in the file yet: syncing writes them to it. */
        val outgoing: List<Change>,
        val conflicts: List<Conflict>,
        /** The other phone put the 2FA codes in a new order. */
        val orderChanged: Boolean,
        /** The other phone changed which sites and apps are never saved. */
        val neverSaveChanged: Boolean,
        /** False on the first sync with a file: deletions can't be told from additions, so nothing is deleted. */
        val hasBase: Boolean,
        /** The file is older than the one this phone last synced: it was replaced by an older copy. */
        val rollback: Boolean,
        /** Entries active here that syncing would move to the Trash or delete. */
        val removals: Int,
        val activeHere: Int,
    ) {
        /** Anything the other phone did, or did differently: the user decides before it's applied. */
        val needsReview: Boolean get() = incoming.isNotEmpty() || conflicts.isNotEmpty() || orderChanged || neverSaveChanged || rollback

        /** Syncing would remove a large share of this phone's entries: a sign of a damaged or reset file. */
        val massRemoval: Boolean get() = removals >= MASS_REMOVAL_MIN && removals * 100 >= activeHere * MASS_REMOVAL_PERCENT
    }

    const val MASS_REMOVAL_MIN = 5
    const val MASS_REMOVAL_PERCENT = 20

    fun analyze(base: VaultContents?, local: VaultContents, remote: VaultContents): Analysis {
        val b = base?.items?.associateBy { it.id }
        val l = local.items.associateBy { it.id }
        val r = remote.items.associateBy { it.id }
        val twins = twins(b, l, r)
        val incoming = mutableListOf<Change>()
        val outgoing = mutableListOf<Change>()
        val conflicts = mutableListOf<Conflict>()
        val ids = LinkedHashSet<String>().apply {
            addAll(l.keys)
            addAll(r.keys)
            b?.let { addAll(it.keys) }
        }
        for (id in ids) {
            if (id in twins.keys || id in twins.values) continue
            val li = l[id]
            val ri = r[id]
            if (b != null) {
                val bi = b[id]
                val here = !same(li, bi)
                val there = !same(ri, bi)
                when {
                    !here && !there -> Unit
                    !there -> outgoing += change(id, bi, li)
                    !here -> incoming += change(id, bi, ri)
                    same(li, ri) -> Unit
                    else -> conflicts += Conflict(id, li, ri)
                }
            } else {
                when {
                    same(li, ri) -> Unit
                    ri == null -> outgoing += change(id, null, li)
                    li == null -> incoming += change(id, null, ri)
                    else -> conflicts += Conflict(id, li, ri)
                }
            }
        }
        val removals = incoming.count { c ->
            (c.type == ChangeType.TRASHED || c.type == ChangeType.DELETED) && l[c.id]?.inTrash == false
        }
        return Analysis(
            incoming = incoming,
            outgoing = outgoing,
            conflicts = conflicts,
            orderChanged = mergedOrder(base, local, remote) != local.totpOrder,
            neverSaveChanged = mergedNeverSave(base, local, remote) != local.neverSave,
            hasBase = base != null,
            rollback = base != null && remote.generation < base.generation,
            removals = removals,
            activeHere = local.items.count { !it.inTrash },
        )
    }

    /**
     * This phone's vault with the other phone's changes the user agreed to: every incoming change, and
     * for each conflict the side in [choices] (else [Conflict.suggested]). This phone's own changes stay.
     */
    fun merge(base: VaultContents?, local: VaultContents, remote: VaultContents, choices: Map<String, Side> = emptyMap()): VaultContents {
        val analysis = analyze(base, local, remote)
        val r = remote.items.associateBy { it.id }
        val result = LinkedHashMap<String, Item>()
        local.items.forEach { result[it.id] = it }
        for (c in analysis.incoming) {
            val theirs = r[c.id]
            if (theirs == null) result.remove(c.id) else result[c.id] = theirs
        }
        for (k in analysis.conflicts) {
            if ((choices[k.id] ?: k.suggested) != Side.OTHER) continue
            if (k.remote == null) result.remove(k.id) else result[k.id] = k.remote
        }
        return local.copy(
            items = result.values.toList(),
            totpOrder = mergedOrder(base, local, remote),
            neverSave = mergedNeverSave(base, local, remote),
            generation = maxOf(local.generation, remote.generation),
        )
    }

    /** What changed between [a] and [b] (the same entry). */
    fun fields(a: Item, b: Item): Set<Field> = buildSet {
        if (a.name != b.name) add(Field.NAME)
        if (a.login.username != b.login.username) add(Field.USERNAME)
        if (a.login.password != b.login.password) add(Field.PASSWORD)
        if (a.login.totp != b.login.totp) add(Field.CODE)
        if (a.login.passkeys != b.login.passkeys) add(Field.PASSKEY)
        if (a.login.uris != b.login.uris) add(Field.WEBSITES)
        if (a.notes != b.notes) add(Field.NOTES)
        if (a.folder.trim() != b.folder.trim()) add(Field.FOLDER)
        if (a.favorite != b.favorite) add(Field.FAVORITE)
        if (a.fields != b.fields) add(Field.FIELDS)
        if (a.card != b.card) add(Field.CARD)
        if (a.identity != b.identity) add(Field.IDENTITY)
    }

    /** Whether [a] and [b] hold the same entries (dates aside), never-save list and 2FA order. */
    fun sameContents(a: VaultContents, b: VaultContents): Boolean {
        if (a.neverSave != b.neverSave || a.totpOrder != b.totpOrder || a.items.size != b.items.size) return false
        val theirs = b.items.associateBy { it.id }
        return a.items.all { same(it, theirs[it.id]) }
    }

    /** The same entry as the user sees it (dates aside), in or out of the Trash alike. */
    private fun same(a: Item?, b: Item?): Boolean = when {
        a == null || b == null -> a == null && b == null
        else -> a.inTrash == b.inTrash && a.sameContent(b)
    }

    private fun change(id: String, from: Item?, to: Item?): Change = when {
        to == null -> Change(id, ChangeType.DELETED, from!!, emptySet())
        from == null -> Change(id, ChangeType.ADDED, to, emptySet())
        !from.inTrash && to.inTrash -> Change(id, ChangeType.TRASHED, to, fields(from, to))
        from.inTrash && !to.inTrash -> Change(id, ChangeType.RESTORED, to, fields(from, to))
        else -> Change(id, ChangeType.EDITED, to, fields(from, to))
    }

    /**
     * New entries on each side that are really the same (each phone split an old combined login on its
     * own, giving the parts different ids): other side's id → this phone's id, so they aren't doubled.
     */
    private fun twins(b: Map<String, Item>?, l: Map<String, Item>, r: Map<String, Item>): Map<String, String> {
        val newHere = l.values.filter { it.id !in r && (b == null || it.id !in b) }.toMutableList()
        val pairs = LinkedHashMap<String, String>()
        for (theirs in r.values) {
            if (theirs.id in l || (b != null && theirs.id in b)) continue
            val mine = newHere.firstOrNull { same(it, theirs) } ?: continue
            newHere.remove(mine)
            pairs[theirs.id] = mine.id
        }
        return pairs
    }

    private fun mergedOrder(base: VaultContents?, local: VaultContents, remote: VaultContents): List<String> = when {
        base == null -> local.totpOrder.ifEmpty { remote.totpOrder }
        remote.totpOrder != base.totpOrder && local.totpOrder == base.totpOrder -> remote.totpOrder
        else -> local.totpOrder
    }

    private fun mergedNeverSave(base: VaultContents?, local: VaultContents, remote: VaultContents): Set<String> {
        if (base == null) return local.neverSave + remote.neverSave
        val removed = (base.neverSave - local.neverSave) + (base.neverSave - remote.neverSave)
        return (local.neverSave + remote.neverSave) - removed
    }
}
