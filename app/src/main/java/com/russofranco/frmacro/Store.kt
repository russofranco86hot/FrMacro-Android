package com.russofranco.frmacro

import android.content.Context
import android.content.SharedPreferences
import android.util.AtomicFile
import com.russofranco.frmacro.core.Macro
import com.russofranco.frmacro.core.Step
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/** Macros, variables, ajustes y registro. Se puede usar desde cualquier hilo. */
object Store {
    private lateinit var file: AtomicFile
    private lateinit var prefs: SharedPreferences
    private val variables = HashMap<String, String>()
    private val logLines = ArrayDeque<String>()

    @Volatile var macros: List<Macro> = emptyList()
        private set

    /** Se avisa en el hilo que hizo el cambio. */
    val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun load(context: Context) {
        prefs = context.getSharedPreferences("frmacro", Context.MODE_PRIVATE)
        file = AtomicFile(File(context.filesDir, "macros.json"))
        if (file.baseFile.exists()) {
            try {
                macros = Macro.listFromJson(file.readFully().toString(Charsets.UTF_8))
            } catch (e: Exception) {
                // No se sobrescribe a ciegas: se conserva una copia del archivo dañado
                file.baseFile.copyTo(File(context.filesDir, "macros-dañadas.json"), true)
                log("No se pudieron leer las macros: ${e.message}")
            }
        }
        val saved = JSONObject(prefs.getString("variables", "{}")!!)
        for (key in saved.keys()) variables[key] = saved.getString(key)
    }

    @Synchronized fun save(macro: Macro) {
        val copy = Macro.fromJson(macro.toJson())
        update(if (macros.any { it.id == copy.id }) macros.map { if (it.id == copy.id) copy else it } else macros + copy)
    }

    @Synchronized fun delete(id: String) = update(macros.filter { it.id != id })

    @Synchronized fun setEnabled(id: String, enabled: Boolean) {
        macros.firstOrNull { it.id == id }?.let { save(Macro.fromJson(it.toJson()).apply { this.enabled = enabled }) }
    }

    private fun update(list: List<Macro>) {
        macros = list
        val stream = file.startWrite()
        try {
            stream.write(Macro.listToJson(list).toByteArray())
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            log("No se pudieron guardar las macros: ${e.message}")
        }
        listeners.forEach { it() }
    }

    fun variable(name: String): String? = synchronized(variables) { variables[name] }

    fun setVariable(name: String, value: String) {
        synchronized(variables) {
            variables[name] = value
            // El contador de vueltas cambia continuamente y no hace falta conservarlo
            if (name != "ciclo") prefs.edit().putString("variables", JSONObject(variables as Map<*, *>).toString()).apply()
        }
    }

    fun variables(): Map<String, String> = synchronized(variables) { variables.toSortedMap() }

    fun clearVariables() = synchronized(variables) { variables.clear(); prefs.edit().remove("variables").apply() }

    // ---------- Ajustes ----------

    /** Configuración de las acciones del botón flotante: "autoscroll", "longshot" y "shot". */
    fun quickStep(type: String): Step =
        prefs.getString("quick_$type", null)?.let { Step.fromJson(JSONObject(it)) } ?: Step(type)

    fun setQuickStep(step: Step) = prefs.edit().putString("quick_${step.type}", step.toJson().toString()).apply()

    var bubble: Boolean
        get() = prefs.getBoolean("bubble", true)
        set(value) = prefs.edit().putBoolean("bubble", value).apply()
    var bubbleX: Int
        get() = prefs.getInt("bubbleX", 0)
        set(value) = prefs.edit().putInt("bubbleX", value).apply()
    var bubbleY: Int
        get() = prefs.getInt("bubbleY", 500)
        set(value) = prefs.edit().putInt("bubbleY", value).apply()
    var jpeg: Boolean
        get() = prefs.getBoolean("jpeg", false)
        set(value) = prefs.edit().putBoolean("jpeg", value).apply()

    /** Macro que lanza el botón de los ajustes rápidos. */
    var tileMacro: String
        get() = prefs.getString("tile", "")!!
        set(value) = prefs.edit().putString("tile", value).apply()

    /** Últimas opciones del clicker: pausa, vueltas, segundos y variación. */
    var clicker: List<String>
        get() = prefs.getString("clicker", "500,0,0,0")!!.split(',')
        set(value) = prefs.edit().putString("clicker", value.joinToString(",")).apply()

    // ---------- Registro ----------

    fun log(text: String) {
        val time = SimpleDateFormat("dd/MM HH:mm:ss", Locale.getDefault()).format(Date())
        synchronized(logLines) {
            logLines.addFirst("$time  $text")
            while (logLines.size > 300) logLines.removeLast()
        }
        android.util.Log.i("FrMacro", text)
        listeners.forEach { it() }
    }

    fun logText(): String = synchronized(logLines) { logLines.joinToString("\n") }
    fun clearLog() { synchronized(logLines) { logLines.clear() }; listeners.forEach { it() } }
}
