package app.zipt.core

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Format {
    private val units = arrayOf("B", "KB", "MB", "GB", "TB", "PB")
    private val locale = Locale.forLanguageTag("pt-BR")

    fun bytes(value: Long): String {
        if (value < 0) return "—"
        if (value < 1024) return "$value B"
        var v = value.toDouble()
        var i = 0
        while (v >= 1024 && i < units.lastIndex) {
            v /= 1024
            i++
        }
        val pattern = if (v >= 100) "%.0f %s" else if (v >= 10) "%.1f %s" else "%.2f %s"
        return String.format(locale, pattern, v, units[i])
    }

    fun speed(bytesPerSecond: Long): String = bytes(bytesPerSecond) + "/s"

    fun percent(progress: Float): String {
        val p = (progress * 100).coerceIn(0f, 100f)
        return if (p >= 100f || p == 0f) "${p.toInt()}%" else String.format(locale, "%.1f%%", p)
    }

    fun date(millis: Long): String = SimpleDateFormat("dd/MM/yyyy HH:mm", locale).format(Date(millis))

    fun count(n: Int, singular: String, plural: String) = "${String.format(locale, "%,d", n)} ${if (n == 1) singular else plural}"

    /** Ex.: "Economia de 63%" para razão 0,37. */
    fun saving(ratio: Float): String {
        val pct = ((1f - ratio) * 100).toInt()
        return if (pct > 0) "$pct% menor" else "sem redução"
    }
}
