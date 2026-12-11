package `in`.bipul.passman.health

import `in`.bipul.passman.autofill.Domains
import `in`.bipul.passman.generator.Strength
import `in`.bipul.passman.generator.StrengthMeter
import `in`.bipul.passman.vault.Item
import `in`.bipul.passman.vault.ItemType

data class WeakLogin(val item: Item, val strength: Strength)

/** What could be better about the vault's logins. Only logins with a password are looked at. */
data class HealthReport(
    val logins: Int,
    val weak: List<WeakLogin>,
    /** Logins sharing a password, one list per password, most shared first. */
    val reused: List<List<Item>>,
    /** Logins for websites that don't use HTTPS. */
    val unsecured: List<Item>,
) {
    val atRisk: Set<String> by lazy {
        (weak.map { it.item.id } + reused.flatten().map { it.id } + unsecured.map { it.id }).toSet()
    }

    /** The share of logins without any issue, 0–100. */
    val score: Int get() = if (logins == 0) 100 else ((logins - atRisk.size) * 100 + logins / 2) / logins

    val issues: Int get() = weak.size + reused.sumOf { it.size } + unsecured.size

    companion object {
        fun of(items: List<Item>, meter: StrengthMeter): HealthReport {
            val logins = items.filter { !it.inTrash && it.type == ItemType.LOGIN && it.login.password.isNotEmpty() }
            val weak = logins.map { WeakLogin(it, meter.estimate(it.login.password)) }
                .filter { it.strength.weak }
                .sortedBy { it.strength.bits }
            val reused = logins.groupBy { it.login.password }.values
                .filter { it.size > 1 }
                .map { group -> group.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }) }
                .sortedByDescending { it.size }
            val unsecured = logins.filter { item -> item.login.uris.any(::isUnsecured) }
            return HealthReport(logins.size, weak, reused, unsecured)
        }

        /** An http:// website, unless it's on this device or the local network (a router's page, say). */
        fun isUnsecured(uri: String): Boolean {
            if (!uri.trim().startsWith("http://", ignoreCase = true)) return false
            val host = Domains.hostOf(uri) ?: return false
            return !Domains.isLocal(host)
        }
    }
}
