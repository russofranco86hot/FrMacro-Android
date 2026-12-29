package com.russofranco.frmacro.core

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Un disparador, una condición o una acción: un tipo del [Catalog] y sus parámetros. */
class Step(val type: String, val params: JSONObject = JSONObject(), /** Se conserva pero no se ejecuta. */ var off: Boolean = false) {
    val spec: Spec? get() = Catalog.find(type)

    fun text(key: String): String =
        if (params.has(key)) params.get(key).toString() else spec?.field(key)?.default ?: ""

    fun long(key: String): Long = text(key).trim().toDoubleOrNull()?.toLong() ?: 0
    fun int(key: String): Int = long(key).coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
    fun bool(key: String): Boolean = text(key) == "true"

    /** Condición anidada de "Si" y "Mientras". */
    fun condition(): Step? = params.optJSONObject("cond")?.let { fromJson(it) }

    fun set(key: String, value: Any): Step { params.put(key, value); return this }
    fun toJson(): JSONObject = JSONObject().put("type", type).put("params", params).apply { if (off) put("off", true) }
    fun copy(): Step = Step(type, JSONObject(params.toString()), off)
    fun summary(): String = spec?.let { it.summary(this) } ?: type

    companion object {
        fun of(type: String, vararg params: Pair<String, Any>): Step =
            Step(type, JSONObject().apply { params.forEach { put(it.first, it.second) } })

        fun fromJson(json: JSONObject) = Step(json.getString("type"), json.optJSONObject("params") ?: JSONObject(), json.optBoolean("off"))
    }
}

class Macro(
    val id: String = UUID.randomUUID().toString(),
    var name: String = "Macro nueva",
    var enabled: Boolean = true,
    var stopOnError: Boolean = false,
    /** Sale en el panel del botón flotante. */
    var favorite: Boolean = false,
    /** Velocidad de las esperas, en %. */
    var speed: Int = 100,
    val triggers: MutableList<Step> = mutableListOf(),
    val constraints: MutableList<Step> = mutableListOf(),
    val actions: MutableList<Step> = mutableListOf(),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("enabled", enabled).put("stopOnError", stopOnError).put("favorite", favorite).put("speed", speed)
        .put("triggers", array(triggers)).put("constraints", array(constraints)).put("actions", array(actions))

    /** Copia independiente con otro identificador. */
    fun duplicate(newName: String = name): Macro =
        fromJson(toJson().put("id", UUID.randomUUID().toString()).put("name", newName))

    companion object {
        private fun array(steps: List<Step>) = JSONArray().apply { steps.forEach { put(it.toJson()) } }

        private fun steps(json: JSONObject, key: String): MutableList<Step> {
            val array = json.optJSONArray(key) ?: return mutableListOf()
            return (0 until array.length()).map { Step.fromJson(array.getJSONObject(it)) }.toMutableList()
        }

        fun fromJson(json: JSONObject) = Macro(
            json.optString("id").ifEmpty { UUID.randomUUID().toString() },
            json.optString("name", "Macro"),
            json.optBoolean("enabled", true),
            json.optBoolean("stopOnError", false),
            json.optBoolean("favorite", false),
            json.optInt("speed", 100).coerceIn(10, 1000),
            steps(json, "triggers"), steps(json, "constraints"), steps(json, "actions"),
        )

        fun listToJson(macros: List<Macro>): String =
            JSONArray().apply { macros.forEach { put(it.toJson()) } }.toString()

        /** Acepta una lista de macros o una sola. */
        fun listFromJson(text: String): List<Macro> {
            if (text.trimStart().startsWith("{")) return listOf(fromJson(JSONObject(text)))
            val array = JSONArray(text)
            return (0 until array.length()).map { fromJson(array.getJSONObject(it)) }
        }
    }
}
