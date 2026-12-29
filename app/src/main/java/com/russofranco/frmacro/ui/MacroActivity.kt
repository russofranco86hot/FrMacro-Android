package com.russofranco.frmacro.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import com.russofranco.frmacro.Store
import com.russofranco.frmacro.core.Blocks
import com.russofranco.frmacro.core.Kind
import com.russofranco.frmacro.core.Macro
import com.russofranco.frmacro.core.Role
import com.russofranco.frmacro.core.Catalog
import com.russofranco.frmacro.core.Spec
import com.russofranco.frmacro.core.Step
import com.russofranco.frmacro.service.FrService
import org.json.JSONObject

/** Editor de una macro. Los cambios se guardan solos. */
class MacroActivity : Activity() {
    private lateinit var macro: Macro

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val id = state?.getString("id") ?: intent.getStringExtra("id")
        macro = Store.macros.firstOrNull { it.id == id }?.let { Macro.fromJson(it.toJson()) } ?: Macro()
        show()
    }

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putString("id", macro.id) }

    override fun onPause() { save(); super.onPause() }

    private val history = ArrayDeque<String>()

    /** Hace un cambio que se podrá deshacer. */
    private fun change(action: () -> Unit) {
        history.addLast(macro.toJson().toString())
        if (history.size > 50) history.removeFirst()
        action()
        save()
        show()
    }

    private fun undo() {
        macro = Macro.fromJson(JSONObject(history.removeLastOrNull() ?: return))
        save()
        show()
    }

    private fun save() {
        val stored = Store.macros.firstOrNull { it.id == macro.id }
        // Una macro nueva que se queda vacía no se guarda
        if (stored == null && macro.actions.isEmpty() && macro.triggers.isEmpty()) return
        if (stored?.toJson().toString() != macro.toJson().toString()) Store.save(macro)
    }

    private fun steps(role: Role) = when (role) { Role.TRIGGER -> macro.triggers; Role.CONSTRAINT -> macro.constraints; Role.ACTION -> macro.actions }

    private fun show() {
        val content = column(12).apply {
            put(input(macro.name, "Nombre") { macro.name = it }.apply { textSize = 19f }, 0)
            section(this, Role.TRIGGER, "1 · CUÁNDO", "Nada: se lanza a mano. Añade algo si quieres que se lance sola.", "+ Que se lance sola cuando…")
            section(this, Role.CONSTRAINT, "2 · SÓLO SI (opcional)", "", "+ Condición")
            section(this, Role.ACTION, "3 · HACER", "Lo que hará, paso a paso.", "+ Acción")
            Blocks.problem(macro.actions)?.let { put(label("⚠ $it", 14f, Colors.red, true)) }
            put(toggle("★ Favorita (sale en el botón flotante)", macro.favorite) { macro.favorite = it }, 16)
            put(toggle("Detener si una acción falla", macro.stopOnError) { macro.stopOnError = it }, 0)
            if (macro.actions.any { it.type == "wait" }) {
                put(label("Velocidad de las esperas", 13f, Colors.dim), 8)
                put(buttons(*listOf(50 to "½×", 100 to "1×", 200 to "2×", 400 to "4×").map { (value, name) ->
                    button(name, if (macro.speed == value) Colors.accent else Colors.field) { change { macro.speed = value } }
                }.toTypedArray()), 4)
            }
        }
        page(null, content, column(12).apply {
            put(buttons(button("Listo") { finish() },
                button("↶ Deshacer") { undo() }.apply { alpha = if (history.isEmpty()) .4f else 1f; textSize = 14f; setPadding(0, paddingTop, 0, paddingBottom) },
                button("▶ Probar", Colors.green) { test() }), 0)
        }, keepScroll = true)
    }

    private fun test() = tryOut { it.start(Macro.fromJson(macro.toJson()), manual = true) }

    private fun tryOut(action: (com.russofranco.frmacro.service.Runner) -> Unit) {
        save()
        val service = FrService.instance ?: return AlertDialog.Builder(this).setMessage("Activa primero FrMacro en Accesibilidad").setPositiveButton("Vale", null).show().let { }
        moveTaskToBack(true)
        window.decorView.postDelayed({ action(service.runner) }, 700)
    }

    private fun section(box: LinearLayout, role: Role, title: String, empty: String, add: String) {
        val steps = steps(role)
        box.put(label(title, 13f, Colors.accent, true), 20)
        if (steps.isEmpty() && empty.isNotEmpty()) box.put(label(empty, 14f, Colors.dim), 4)
        val indents = Blocks.indents(steps)
        steps.forEachIndexed { i, step ->
            val card = card { edit(role, i, step) }
            card.setPadding(dp(12), dp(4), dp(4), dp(4))
            card.addView(row().apply {
                fill(label(step.summary() + if (step.off) "  (desactivada)" else "", 15f).apply { if (step.off) alpha = .45f })
                if (steps.size > 1) {
                    addView(small("↑", "Subir") { move(steps, i, i - 1) })
                    addView(small("↓", "Bajar") { move(steps, i, i + 1) })
                }
                addView(small("⋮", "Más") { more(role, steps, i) })
            })
            box.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6); marginStart = dp(18) * indents[i] })
        }
        box.put(button(add) { insert(role, steps.size) })
    }

    private fun small(text: String, description: String, action: () -> Unit) =
        button(text, Colors.card, action).apply { minWidth = dp(42); setPadding(0, 0, 0, 0); contentDescription = description }

    private fun move(steps: MutableList<Step>, from: Int, to: Int) {
        if (to !in steps.indices) return
        change { steps.add(to, steps.removeAt(from)) }
    }

    private fun insert(role: Role, index: Int) =
        startActivityForResult(Intent(this, StepActivity::class.java).putExtra("role", role.name).putExtra("index", index).putExtra("insert", true), 1)

    private fun more(role: Role, steps: MutableList<Step>, i: Int) {
        val step = steps[i]
        val options = ArrayList<Pair<String, () -> Unit>>()
        val block = step.type in setOf("if", "else", "endif", "repeat", "while", "endrepeat", "break", "stop", "run_macro")
        if (role == Role.ACTION && !block) options += "Probar sólo este paso" to { tryOut { it.tryStep(step) } }
        if (role == Role.ACTION) options += "Añadir otra debajo" to { insert(role, i + 1) }
        options += "Duplicar" to { change { steps.add(i + 1, step.copy()) } }
        // Desactivar sólo una parte de un bloque lo dejaría descuadrado
        if (role == Role.ACTION && !block) options += (if (step.off) "Volver a activar" else "Desactivar sin borrar") to { change { step.off = !step.off } }
        options += "Borrar" to { change { steps.removeAt(i) } }
        AlertDialog.Builder(this).setItems(options.map { it.first }.toTypedArray()) { _, option -> options[option].second() }.show()
    }

    private fun edit(role: Role, index: Int, step: Step) {
        if (step.spec?.fields?.isEmpty() == true) return
        startActivityForResult(Intent(this, StepActivity::class.java).putExtra("role", role.name).putExtra("index", index).putExtra("step", step.toJson().toString()), 1)
    }

    @Deprecated("API de la plataforma")
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        if (result != RESULT_OK || data == null) return
        val role = Role.valueOf(data.getStringExtra("role")!!)
        val steps = steps(role)
        val step = Step.fromJson(JSONObject(data.getStringExtra("step")!!))
        val index = data.getIntExtra("index", steps.size)
        change {
            if (!data.getBooleanExtra("insert", false)) steps[index] = step
            else {
                steps.add(index, step)
                // Los bloques se añaden ya cerrados
                when (step.type) { "if" -> steps.add(index + 1, Step("endif")); "repeat", "while" -> steps.add(index + 1, Step("endrepeat")) }
                if (macro.name == Macro().name && role == Role.ACTION) macro.name = step.summary().take(40)
            }
        }
    }
}

/** Elige el tipo de un paso y rellena sus datos. */
class StepActivity : Activity() {
    private lateinit var role: Role
    private var step: Step? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        role = Role.valueOf(intent.getStringExtra("role")!!)
        step = (state?.getString("step") ?: intent.getStringExtra("step"))?.let { Step.fromJson(JSONObject(it)) }
        if (step == null) choose() else form()
    }

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); step?.let { out.putString("step", it.toJson().toString()) } }

    private fun choose() {
        val list = column()
        fun fill(query: String) {
            list.removeAllViews()
            fun group(name: String, specs: List<Spec>) {
                if (specs.isEmpty()) return
                list.put(label((ICONS[name] ?: "•") + "  " + name.uppercase(), 13f, Colors.accent, true), 18)
                specs.forEach { spec ->
                    list.put(card {
                        step = Step(spec.type)
                        if (spec.fields.isEmpty()) finishWith() else form()
                    }.apply {
                        put(label(spec.label, 16f), 0)
                        if (spec.help.isNotEmpty()) put(label(spec.help, 13f, Colors.dim), 2)
                    }, 6)
                }
            }
            val plain = TextSearch(query)
            val all = Catalog.all(role).filter { plain.matches(it.label + " " + it.help + " " + it.group) }
            val common = if (query.isBlank()) Catalog.common(role) else emptyList()
            group("Lo más usado", common)
            all.filter { it !in common }.groupBy { if (it.role == Role.TRIGGER && common.isNotEmpty()) "Otros" else it.group }.forEach { (name, specs) -> group(name, specs) }
            if (all.isEmpty()) list.put(label("No hay nada con ese nombre.", 15f, Colors.dim), 20)
        }
        fill("")
        page(null, column(12).apply { 
            put(label(when (role) { Role.TRIGGER -> "¿Cuándo debe lanzarse?"; Role.CONSTRAINT -> "¿Qué se debe cumplir?"; Role.ACTION -> "¿Qué debe hacer?" }, 21f, Colors.accent, true), 0)
            put(input("", "Buscar…") { fill(it) }, 10); put(list, 0)
         })
    }

    private fun form() {
        val current = step!!
        lateinit var form: StepForm
        form = StepForm(this, current) { kind, done ->
            val overlays = FrService.instance?.overlays
            if (overlays == null) AlertDialog.Builder(this).setMessage("Activa primero FrMacro en Accesibilidad").setPositiveButton("Vale", null).show()
            else {
                moveTaskToBack(true)
                val type = current.condition()?.type ?: current.type
                overlays.pickLater(kind, kind == Kind.POINT && type == "c_pixel", done)
            }
        }
        val content = column(12).apply {
            put(label(current.spec!!.label, 21f, Colors.accent, true), 0)
            put(form)
        }
        page(null, content, column(12).apply {
            put(buttons(button("Cancelar") { finish() }, button("Guardar", Colors.accent) { finishWith() }), 0)
        })
    }

    private fun finishWith() {
        setResult(RESULT_OK, Intent().putExtra("role", role.name).putExtra("index", intent.getIntExtra("index", 0)).putExtra("insert", intent.getBooleanExtra("insert", false)).putExtra("step", step!!.toJson().toString()))
        finish()
    }

    private companion object {
        val ICONS = mapOf("Lo más usado" to "★", "Toques y gestos" to "👆", "Capturas" to "📸", "Copiar texto" to "📋", "Apps y conexión" to "🌐",
            "Móvil" to "📱", "Variables y datos" to "🔢", "Control" to "🔀", "Disparador" to "⚡", "Condición" to "❔")
    }
}

/** Búsqueda que no distingue mayúsculas ni tildes. */
class TextSearch(query: String) {
    private val words = simple(query).split(' ').filter { it.isNotEmpty() }
    fun matches(text: String) = simple(text).let { t -> words.all { it in t } }
    private fun simple(text: String) = java.text.Normalizer.normalize(text.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}"), "")
}
