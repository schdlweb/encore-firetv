package app.encore.tv.addon

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit

/**
 * How long until an episode airs: "in 3 days", "Tomorrow", "in 5 hours". Date-only air dates
 * (midnight UTC) count whole days on the calendar day they name, and never show a time.
 */
data class AirCountdown(val lead: String, val number: String?, val unit: String) {
    companion object {
        private fun isDateOnly(t: Instant) = t.atOffset(ZoneOffset.UTC).toLocalTime().toSecondOfDay() == 0

        private fun day(t: Instant, zone: ZoneId): LocalDate =
            if (isDateOnly(t)) t.atOffset(ZoneOffset.UTC).toLocalDate() else t.atZone(zone).toLocalDate()

        fun until(date: Instant, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): AirCountdown {
            val days = ChronoUnit.DAYS.between(now.atZone(zone).toLocalDate(), day(date, zone))
            fun count(n: Long, unit: String) = AirCountdown("Next episode in", "$n", if (n == 1L) unit else unit + "s")
            if (!isDateOnly(date)) {
                val s = Duration.between(now, date).seconds
                if (s < 3600) return count(maxOf(1, (s + 59) / 60), "minute")
                // Later today, or overnight: hours read better than "tomorrow" at 1 AM.
                if (days == 0L || s < 12 * 3600) return count((s + 3599) / 3600, "hour")
            }
            return when {
                days <= 0 -> AirCountdown("Next episode", null, "Today")
                days == 1L -> AirCountdown("Next episode", null, "Tomorrow")
                else -> count(days, "day")
            }
        }

        /** "Sunday, December 14 at 9:00 AM", or without the time for a date-only air date. */
        fun at(date: Instant, zone: ZoneId = ZoneId.systemDefault()): String {
            val d = DateTimeFormatter.ofPattern("EEEE, MMMM d").format(day(date, zone))
            return if (isDateOnly(date)) d
            else d + " at " + DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).format(date.atZone(zone))
        }

        private val generic = Regex("""^(episode|ep\.?)\s*\d+$""", RegexOption.IGNORE_CASE)

        /** "S3 · E12 · The Banquet"; a generic name ("Episode 12") is left off. */
        fun episodeLine(v: Video): String {
            val s = v.season
            val number = when {
                v.episode == null -> null
                s != null && s > 0 -> "S$s · E${v.episode}"
                else -> "Episode ${v.episode}"
            }
            return listOfNotNull(number, v.title.trim().takeIf { it.isNotEmpty() && !generic.matches(it) }).joinToString(" · ")
        }
    }
}
