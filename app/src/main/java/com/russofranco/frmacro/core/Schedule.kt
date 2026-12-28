package com.russofranco.frmacro.core

import java.time.LocalDateTime
import java.time.LocalTime

object Schedule {
    private val names = listOf("L", "M", "X", "J", "V", "S", "D")

    fun parse(text: String): LocalTime {
        val (hour, minute) = (text.split(':') + "0").let { (it[0].trim().toIntOrNull() ?: 0) to (it[1].trim().toIntOrNull() ?: 0) }
        return LocalTime.of(hour.coerceIn(0, 23), minute.coerceIn(0, 59))
    }

    /** Próxima vez (posterior a [now]) que toca un disparador de tiempo; null si nunca. */
    fun next(trigger: Step, now: LocalDateTime): LocalDateTime? = when (trigger.type) {
        "t_interval" -> now.plusMinutes(trigger.long("minutes").coerceAtLeast(1))
        "t_time" -> {
            val time = parse(trigger.text("time"))
            (0L..7L).map { now.toLocalDate().plusDays(it).atTime(time) }
                .firstOrNull { it.isAfter(now) && onDay(trigger.text("days"), it) }
        }
        else -> null
    }

    fun onDay(days: String, at: LocalDateTime) = ('0' + at.dayOfWeek.value) in days

    /** Admite franjas que cruzan la medianoche: el día es el del comienzo. */
    fun inRange(from: String, to: String, days: String, now: LocalDateTime): Boolean {
        val start = parse(from)
        val end = parse(to)
        val time = now.toLocalTime()
        return when {
            start == end -> onDay(days, now)
            start < end -> time >= start && time < end && onDay(days, now)
            time >= start -> onDay(days, now)
            else -> time < end && onDay(days, now.minusDays(1))
        }
    }

    fun daysLabel(days: String): String = when (days) {
        "1234567" -> "todos los días"
        "12345" -> "de lunes a viernes"
        "67" -> "fines de semana"
        "" -> "ningún día"
        else -> days.map { names[it - '1'] }.joinToString(" ")
    }

    fun dayNames() = names
}
