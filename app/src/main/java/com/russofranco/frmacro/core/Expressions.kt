package com.russofranco.frmacro.core

import org.json.JSONArray
import org.json.JSONObject

object Expressions {
    private val variable = Regex("\\{([^{}]+)\\}")

    /** Sustituye {nombre} por su valor. Lo que no existe se deja tal cual. */
    fun fill(text: String, lookup: (String) -> String?): String =
        variable.replace(text) { m -> lookup(m.groupValues[1].trim()) ?: m.value }

    /** Compara como números si ambos lados lo son; si no, como texto sin distinguir mayúsculas. */
    fun compare(left: String, op: String, right: String): Boolean {
        val a = left.trim().toDoubleOrNull()
        val b = right.trim().toDoubleOrNull()
        val order = if (a != null && b != null) a.compareTo(b) else left.compareTo(right, ignoreCase = true)
        return when (op) {
            "eq" -> order == 0
            "ne" -> order != 0
            "gt" -> order > 0
            "lt" -> order < 0
            "ge" -> order >= 0
            "le" -> order <= 0
            "contains" -> left.contains(right, ignoreCase = true)
            "ncontains" -> !left.contains(right, ignoreCase = true)
            "regex" -> Regex(right).containsMatchIn(left)
            else -> false
        }
    }

    /** Calcula + - * / % y paréntesis. */
    fun calculate(expression: String): String {
        val value = Parser(expression).parse()
        return if (value == Math.rint(value) && Math.abs(value) < 1e15) value.toLong().toString() else value.toString()
    }

    /** Lee una ruta como "datos.lista[0].nombre" de un JSON. */
    fun json(text: String, path: String): String {
        var node: Any = if (text.trimStart().startsWith("[")) JSONArray(text) else JSONObject(text)
        for (part in path.replace("[", ".[").split('.').filter { it.isNotEmpty() }) {
            node = if (part.startsWith("[")) (node as JSONArray).get(part.trim('[', ']').toInt())
            else (node as JSONObject).get(part)
        }
        return node.toString()
    }

    private class Parser(private val s: String) {
        private var i = 0

        fun parse(): Double {
            val value = sum()
            skip()
            require(i == s.length) { "No entiendo \"${s.substring(i)}\" en la operación" }
            return value
        }

        private fun skip() { while (i < s.length && s[i].isWhitespace()) i++ }
        private fun next(vararg options: Char): Char? {
            skip()
            return if (i < s.length && s[i] in options) s[i++] else null
        }

        private fun sum(): Double {
            var value = product()
            while (true) value = when (next('+', '-')) {
                '+' -> value + product()
                '-' -> value - product()
                else -> return value
            }
        }

        private fun product(): Double {
            var value = factor()
            while (true) value = when (next('*', '/', '%')) {
                '*' -> value * factor()
                '/' -> value / nonZero(factor())
                '%' -> value % nonZero(factor())
                else -> return value
            }
        }

        private fun nonZero(value: Double) = value.also { require(it != 0.0) { "División por cero" } }

        private fun factor(): Double {
            if (next('-') != null) return -factor()
            if (next('(') != null) {
                val value = sum()
                require(next(')') != null) { "Falta un paréntesis" }
                return value
            }
            skip()
            val start = i
            while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
            return s.substring(start, i).toDoubleOrNull() ?: throw IllegalArgumentException("Falta un número en \"$s\"")
        }
    }
}
