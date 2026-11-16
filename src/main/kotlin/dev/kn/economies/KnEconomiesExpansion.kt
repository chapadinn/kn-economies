package dev.kn.economies

import me.clip.placeholderapi.expansion.PlaceholderExpansion
import org.bukkit.OfflinePlayer



/** Loaded only when PlaceholderAPI is present on the server. */
class KnEconomiesExpansion(private val plugin: KnEconomies) : PlaceholderExpansion() {
    override fun getIdentifier(): String = "kneconomies"
    override fun getAuthor(): String = plugin.description.authors.joinToString(", ").ifBlank { "KN" }
    override fun getVersion(): String = plugin.description.version
    override fun persist(): Boolean = true

    override fun onRequest(player: OfflinePlayer?, params: String): String? {
        val key = params.lowercase()
        if (key == "magnata_player") return plugin.magnataName()
        if (player == null) return ""
        if (key == "magnata_tag") return plugin.magnataTag(player)
        if (key.endsWith("_compact")) {
            val currency = plugin.currencyForAlias(key.removeSuffix("_compact")) ?: return null
            return runCatching { plugin.compactBalance(player, currency) }.getOrDefault("0")
        }
        if (key == "rank" || key == "position") return rank(player, "coins")
        if (key.startsWith("rank_")) return rank(player, key.removePrefix("rank_"))
        if (key.startsWith("position_")) return rank(player, key.removePrefix("position_"))
        if (key.endsWith("_rank")) return rank(player, key.removeSuffix("_rank"))
        if (key.endsWith("_position")) return rank(player, key.removeSuffix("_position"))
        val formatted: Boolean
        val alias: String
        when {
            key == "balance" -> { formatted = false; alias = "coins" }
            key == "formatted" || key == "balance_formatted" -> { formatted = true; alias = "coins" }
            key.startsWith("balance_formatted_") -> { formatted = true; alias = key.removePrefix("balance_formatted_") }
            key.startsWith("formatted_") -> { formatted = true; alias = key.removePrefix("formatted_") }
            key.startsWith("balance_") -> { formatted = false; alias = key.removePrefix("balance_") }
            key.endsWith("_formatted") -> { formatted = true; alias = key.removeSuffix("_formatted") }
            else -> { formatted = false; alias = key }
        }
        val currency = plugin.currencyForAlias(alias) ?: return null
        return runCatching { plugin.placeholderBalance(player, currency, formatted) }.getOrDefault("0")
    }

    private fun rank(player: OfflinePlayer, alias: String): String =
        runCatching { plugin.placeholderRank(player, alias) }.getOrDefault("#0")
}
