package dev.kn.economies.text

import dev.kn.core.text.CoreText
import dev.kn.economies.KnEconomies



/** Centralizes configured currency formats, messages and legacy color conversion. */
internal class EconomyText(private val plugin: KnEconomies) {
    fun format(currency: String, amount: Double): String {
        val value = java.math.BigDecimal.valueOf(plugin.round(currency, amount)).stripTrailingZeros().toPlainString()
        val symbol = plugin.config.getString("currencies.$currency.symbol", "") ?: ""
        val raw = plugin.config.getString("currencies.$currency.format", "<white>{amount} {symbol}")!!
            .replace("{amount}", value).replace("{symbol}", symbol)
        return CoreText.normalize(raw)
    }

    fun message(key: String, vararg values: Pair<String, String>): String {
        var raw = plugin.config.getString("messages.$key", "<red>$key") ?: "<red>$key"
        values.forEach { (name, value) -> raw = raw.replace("{$name}", value) }
        return CoreText.chat((plugin.config.getString("messages.prefix", "") ?: "") + raw)
    }

    fun render(raw: String): String = CoreText.legacy(raw)
}