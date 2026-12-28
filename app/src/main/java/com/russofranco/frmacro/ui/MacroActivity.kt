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
            section(this, Role.TRIGGER, "CUÁNDO", "Sin disparador, la macro se lanza a mano.", "+ Disparador")
            section(this, Role.CONSTRAINT, "SÓLO SI", "Sin condiciones, se ejecuta siempre.", "+ Condición")
            section(this, Role.ACTION, "HACER", "Añade lo que debe hacer.", "+ Acción")
            Blocks.problem(macro.actions)?.let { put(label("⚠ $it", 14f, Colors.red, true)) }
            put(toggle("Detener si una acción falla", macro.stopOnError) { macro.stopOnError = it }, 16)
        }
        page(null, content, column(12).apply {
            put(buttons(button("Listo") { finish() }, button("▶ Probar", Colors.green) { test() }), 0)
        }, keepScroll = true)
    }

    private fun test() {
        save()
        val service = FrService.instance ?: return AlertDialog.Builder(this).setMessage("Activa primero FrMacro en Accesibilidad").setPositiveButton("Vale", null).show().let { }
        moveTaskToBack(true)
        window.decorView.postDelayed({ service.runner.start(Macro.fromJson(macro.toJson()), manual = true) }, 700)
    }

    private fun section(box: LinearLayout, role: Role, title: String, empty: String, add: String) {
        val steps = steps(role)
        box.put(label(title, 13f, Colors.accent, true), 20)
        if (steps.isEmpty()) box.put(label(empty, 14f, Colors.dim), 4)
        val indents = Blocks.indents(steps)
        steps.forEachIndexed { i, step ->
            val card = card { edit(role, i, step) }
            card.setPadding(dp(12), dp(4), dp(4), dp(4))
            card.addView(row().apply {
                fill(label(step.summary(), 15f))
                if (steps.size > 1) {
                    addView(small("↑", "Subir") { move(steps, i, i - 1) })
                    addView(small("↓", "Bajar") { move(steps, i, i + 1) })
                }
                addView(small("⋮", "Más") { more(steps, i) })
            })
            box.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6); marginStart = dp(18) * indents[i] })
        }
        box.put(button(add) { startActivityForResult(Intent(this, StepActivity::class.java).putExtra("role", role.name).putExtra("index", steps.size), 1) })
    }

    private fun small(text: String, description: String, action: () -> Unit) =
        button(text, Colors.card, action).apply { minWidth = dp(42); setPadding(0, 0, 0, 0); contentDescription = description }

    private fun move(steps: MutableList<Step>, from: Int, to: Int) {
        if (to !in steps.indices) return
        steps.add(to, steps.removeAt(from))
        show()
    }

    private fun more(steps: MutableList<Step>, i: Int) {
        AlertDialog.Builder(this).setItems(arrayOf("Duplicar", "Borrar")) { _, option ->
            if (option == 0) steps.add(i + 1, steps[i].copy()) else steps.removeAt(i)
            show()
        }.show()
    }

    private fun edit(role: Role, index: Int, step: Step) {
        if (step.spec?.fields?.isEmpty() == true) return
        startActivityForResult(Intent(this, StepActivity::class.java).putExtra("role", role.name).putExtra("index", index).putExtra("step", step.toJson().toString()), 1)
    }

    @Deprecated("API de la plataforma")
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        if (result != RESULT_OK || data == null) return
        val steps = steps(Role.valueOf(data.getStringExtra("role")!!))
        val step = Step.fromJson(JSONObject(data.getStringExtra("step")!!))
        val index = data.getIntExtra("index", steps.size)
        if (index < steps.size) steps[index] = step
        else {
            steps += step
            // Los bloques se añaden ya cerrados
            when (step.type) { "if" -> steps += Step("endif"); "repeat", "while" -> steps += Step("endrepeat") }
        }
        save()
        show()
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
            for ((group, specs) in Catalog.all(role).filter { (it.label + it.help + it.group).contains(query, true) }.groupBy { it.group }) {
                if (role == Role.ACTION) list.put(label(group.uppercase(), 13f, Colors.accent, true), 18)
                specs.forEach { spec ->
                    list.put(button(spec.label, Colors.card) {
                        step = Step(spec.type)
                        if (spec.fields.isEmpty()) finishWith() else form()
                    }.apply { gravity = android.view.Gravity.CENTER_VERTICAL }, 6)
                }
            }
        }
        fill("")
        page(null, column(12).apply { put(input("", "Buscar…") { fill(it) }, 0); put(list, 4) })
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
        setResult(RESULT_OK, Intent().putExtra("role", role.name).putExtra("index", intent.getIntExtra("index", 0)).putExtra("step", step!!.toJson().toString()))
        finish()
    }
}
