package dev.kn.economies.text

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale

internal object BalanceFormat {
    private val suffixes = listOf("M", "B", "T", "Qa", "Qi", "Sx", "Sp", "Oc", "No")
    fun compact(value: BigDecimal): String {
        var scaled = value
        var suffix = -1
        if (scaled.abs() >= BigDecimal("1000000")) {
            scaled = scaled.movePointLeft(6)
            suffix = 0
            while (suffix < suffixes.lastIndex && scaled.abs().setScale(2, RoundingMode.DOWN) >= BigDecimal(1000)) {
                scaled = scaled.movePointLeft(3)
                suffix++
            }
            scaled = scaled.setScale(2, RoundingMode.DOWN)
        }
        val format = DecimalFormat("#,##0.####", DecimalFormatSymbols(Locale.forLanguageTag("pt-BR")))
        return format.format(scaled) + suffixes.getOrElse(suffix) { "" }
    }
}
