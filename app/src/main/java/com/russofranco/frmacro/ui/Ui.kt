package com.russofranco.frmacro.ui

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import com.russofranco.frmacro.core.Catalog
import com.russofranco.frmacro.core.Field
import com.russofranco.frmacro.core.Kind
import com.russofranco.frmacro.core.Role
import com.russofranco.frmacro.core.Schedule
import com.russofranco.frmacro.core.Step
import com.russofranco.frmacro.Store
import com.russofranco.frmacro.service.decodePicture

object Colors {
    val background = Color.parseColor("#0B0D10")
    val card = Color.parseColor("#191D23")
    val field = Color.parseColor("#2A3038")
    val text = Color.parseColor("#EAF2F5")
    val dim = Color.parseColor("#9FB0B8")
    val accent = Color.parseColor("#00E5FF")
    val green = Color.parseColor("#39FF14")
    val red = Color.parseColor("#FF6B81")
}

fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

fun shape(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = radius.toFloat() }

private fun pressable(color: Int, radius: Int) =
    RippleDrawable(ColorStateList.valueOf(Color.argb(60, 255, 255, 255)), shape(color, radius), shape(Color.WHITE, radius))

fun Context.label(text: CharSequence, size: Float = 15f, color: Int = Colors.text, bold: Boolean = false) = TextView(this).apply {
    this.text = text
    textSize = size
    setTextColor(color)
    if (bold) typeface = Typeface.DEFAULT_BOLD
}

fun Context.button(text: CharSequence, color: Int = Colors.field, onClick: () -> Unit) = label(text).apply {
    gravity = Gravity.CENTER
    minHeight = dp(46)
    setPadding(dp(14), dp(8), dp(14), dp(8))
    background = pressable(color, dp(12))
    if (color == Colors.accent || color == Colors.green || color == Colors.red) { setTextColor(Colors.background); typeface = Typeface.DEFAULT_BOLD }
    setOnClickListener { onClick() }
}

fun Context.column(padding: Int = 0) = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; dp(padding).let { setPadding(it, it, it, it) } }
fun Context.row() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }

fun Context.card(onClick: (() -> Unit)? = null) = column(12).apply {
    background = if (onClick == null) shape(Colors.card, dp(14)) else pressable(Colors.card, dp(14))
    onClick?.let { action -> setOnClickListener { action() } }
}

/** Añade con ancho completo y separación superior. */
fun LinearLayout.put(view: View, top: Int = 8) = view.also {
    addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(top) })
}

/** Reparte el ancho a partes iguales. */
fun Context.buttons(vararg views: View) = row().apply {
    views.forEachIndexed { i, view -> addView(view, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { if (i > 0) marginStart = dp(8) }) }
}

fun LinearLayout.fill(view: View) = view.also { addView(it, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)) }

fun Context.input(value: String, hint: String = "", type: Int = InputType.TYPE_CLASS_TEXT, onChange: (String) -> Unit) = EditText(this).apply {
    inputType = type
    setText(value)
    this.hint = hint
    setTextColor(Colors.text)
    setHintTextColor(Colors.dim)
    textSize = 16f
    background = shape(Colors.field, dp(10))
    setPadding(dp(12), dp(10), dp(12), dp(10))
    addTextChangedListener(object : android.text.TextWatcher {
        override fun afterTextChanged(s: android.text.Editable) = onChange(s.toString())
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
    })
}

fun Context.toggle(text: String, value: Boolean, onChange: (Boolean) -> Unit) = Switch(this).apply {
    this.text = text
    textSize = 15f
    setTextColor(Colors.text)
    minHeight = dp(44)
    isChecked = value
    setOnCheckedChangeListener { _, checked -> onChange(checked) }
}

private val scrollId = View.generateViewId()

/**
 * Pantalla con contenido desplazable que respeta las barras del sistema y el teclado.
 * @param keepScroll al redibujar la misma pantalla, conserva la posición de la lista
 */
fun Activity.page(header: View?, content: View, footer: View? = null, keepScroll: Boolean = false) {
    val position = if (keepScroll) findViewById<View>(scrollId)?.scrollY ?: 0 else 0
    val root = column()
    header?.let { root.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
    val scroll = ScrollView(this).apply { id = scrollId; isFillViewport = true; addView(content) }
    root.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    footer?.let { root.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
    root.setOnApplyWindowInsetsListener { view, insets ->
        val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime() or WindowInsets.Type.displayCutout())
        view.setPadding(i.left, i.top, i.right, i.bottom)
        WindowInsets.CONSUMED
    }
    setContentView(root)
    if (position > 0) scroll.post { scroll.scrollTo(0, position) }
}

/**
 * Formulario de un paso, generado a partir de su [Step.spec]. Todo se despliega en el sitio,
 * sin ventanas emergentes, para que también funcione en los paneles flotantes.
 * @param pick pide elegir un punto o una zona en la pantalla; devuelve el valor y el color del punto
 */
class StepForm(context: Context, private val step: Step, private val pick: (Kind, (String, String?) -> Unit) -> Unit) : LinearLayout(context) {
    init { orientation = VERTICAL; build() }

    fun build() {
        removeAllViews()
        val spec = step.spec ?: return
        if (spec.help.isNotEmpty()) put(context.label(spec.help, 13f, Colors.dim))
        val (extra, main) = spec.fields.filter { field -> field.onlyIf?.let { (key, values) -> step.text(key) in values } != false }.partition { it.extra }
        main.forEach { put(it) }
        if (extra.isEmpty()) return
        if (more) extra.forEach { put(it) }
        put(context.button(if (more) "Menos opciones  ▴" else "Más opciones  ▾", Colors.background) { more = !more; build() }.apply { setTextColor(Colors.accent); textSize = 14f }, 8)
    }

    private var more = false

    private fun put(field: Field) {
        if (field.kind != Kind.BOOL) put(context.label(field.label, 13f, Colors.dim), 12)
        put(editor(field), 4)
    }

    /** Campo de texto con un botón para insertar variables sin tener que recordarlas. */
    private fun withVariables(input: EditText): View = context.column().apply {
        val list = context.column()
        put(context.row().apply {
            fill(input)
            addView(context.button("{ }") {
                if (list.childCount > 0) list.removeAllViews()
                else {
                    list.put(context.label("Insertar un dato:", 13f, Colors.dim), 6)
                    val names = BUILT_IN + Store.variables().keys.filter { name -> BUILT_IN.none { it.first == name } }.map { it to "variable" }
                    names.forEach { (name, meaning) ->
                        list.put(context.button("{$name}  ·  $meaning", Colors.card) {
                            val at = input.selectionStart.coerceAtLeast(0)
                            input.text.replace(at, input.selectionEnd.coerceAtLeast(at), "{$name}")
                            list.removeAllViews()
                        }.apply { gravity = Gravity.CENTER_VERTICAL; textSize = 14f }, 4)
                    }
                }
            }.apply { contentDescription = "Insertar un dato" }, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = context.dp(8) })
        }, 0)
        put(list, 0)
    }

    private fun editor(field: Field): View {
        val value = step.text(field.key)
        val set: (String) -> Unit = { step.set(field.key, it) }
        return when (field.kind) {
            Kind.TIME -> if (context is Activity) context.button(value.ifEmpty { "Elegir hora" }) {
                val (hour, minute) = value.split(':').mapNotNull { it.trim().toIntOrNull() }.let { if (it.size == 2) it else listOf(8, 0) }
                android.app.TimePickerDialog(context, { _, h, m -> set("%02d:%02d".format(java.util.Locale.ROOT, h, m)); build() }, hour.coerceIn(0, 23), minute.coerceIn(0, 59), true).show()
            }.apply { textSize = 20f } else context.input(value, "HH:MM", onChange = set)
            Kind.TEXT -> context.input(value, field.hint, onChange = set).let { if (field.key in PLAIN || step.spec?.role == Role.TRIGGER) it else withVariables(it) }
            Kind.LONG_TEXT -> withVariables(context.input(value, field.hint, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE, set).apply { minLines = 2; maxLines = 8 })
            Kind.IMAGE -> context.row().apply {
                val bitmap = decodePicture(value)
                fill(if (bitmap == null) context.label("Ninguna todavía", 14f, Colors.dim) else android.widget.ImageView(context).apply {
                    setImageBitmap(bitmap); adjustViewBounds = true; maxHeight = context.dp(90); contentDescription = "Imagen elegida"
                    scaleType = android.widget.ImageView.ScaleType.FIT_START
                })
                addView(context.button("◎ Marcar") { pick(field.kind) { result, _ -> set(result); build() } })
            }
            // Teclado normal: también se admiten variables como {ciclo}
            Kind.NUMBER -> context.input(value, onChange = set)
            Kind.BOOL -> context.toggle(field.label, step.bool(field.key)) { set(it.toString()) }
            Kind.CHOICE -> expandable(field.options.firstOrNull { it.first == value }?.second ?: value, { field.options }) { set(it); build() }
            Kind.POINT, Kind.RECT -> context.row().apply {
                fill(context.input(value, field.hint, onChange = set))
                addView(context.button("◎ Elegir") {
                    pick(field.kind) { result, color ->
                        set(result)
                        if (step.type == "c_pixel" && color != null) step.set("color", color)
                        build()
                    }
                }, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = context.dp(8) })
            }
            Kind.APP -> {
                val name = if (value.isEmpty()) "Elegir app…" else appLabel(value)
                expandable(name, { listOf("" to "(ninguna / cualquiera)") + apps() }, true) { set(it); build() }
            }
            Kind.MACRO -> expandable(Store.macros.firstOrNull { it.id == value }?.name ?: "Elegir macro…", { Store.macros.map { it.id to it.name } }) { set(it); build() }
            Kind.DAYS -> context.row().apply {
                Schedule.dayNames().forEachIndexed { i, name ->
                    val day = '1' + i
                    val on = day in value
                    fill(context.button(name, if (on) Colors.accent else Colors.field) {
                        set((if (on) value.filter { it != day } else value + day).toList().sorted().joinToString("")); build()
                    }.apply { setPadding(0, paddingTop, 0, paddingBottom) })
                }
            }
            Kind.CONDITION -> condition(field)
        }
    }

    private fun condition(field: Field): View = context.card().apply {
        val current = step.condition()
        put(expandable(current?.spec?.label ?: "Elegir condición…", { Catalog.all(Role.CONSTRAINT).map { it.type to it.label } }) {
            step.set(field.key, Step(it).toJson()); this@StepForm.build()
        }, 0)
        if (current != null) {
            // Los parámetros se editan directamente sobre el JSON guardado en este paso
            step.set(field.key, current.toJson())
            put(StepForm(context, current, pick))
        }
    }

    private fun expandable(text: String, options: () -> List<Pair<String, String>>, filter: Boolean = false, onPick: (String) -> Unit): View {
        val box = context.column()
        val list = context.column()
        fun show(query: String) {
            list.removeAllViews()
            for ((id, name) in options()) if (query.isEmpty() || name.contains(query, true)) list.put(context.button(name, Colors.card) { onPick(id) }.apply { gravity = Gravity.CENTER_VERTICAL }, 4)
        }
        box.put(context.button("$text   ▾") {
            if (box.childCount > 1) box.removeViews(1, box.childCount - 1)
            else {
                if (filter) box.put(context.input("", "Buscar…") { show(it) }, 4)
                show("")
                box.put(list, 0)
            }
        }.apply { gravity = Gravity.CENTER_VERTICAL }, 0)
        return box
    }

    private fun apps(): List<Pair<String, String>> {
        val launcher = android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_LAUNCHER)
        val manager = context.packageManager
        return cachedApps ?: manager.queryIntentActivities(launcher, 0)
            .map { it.activityInfo.packageName to it.loadLabel(manager).toString() }.distinctBy { it.first }.sortedBy { it.second.lowercase() }.also { cachedApps = it }
    }

    private fun appLabel(id: String) = try {
        context.packageManager.getApplicationInfo(id, 0).loadLabel(context.packageManager).toString()
    } catch (e: android.content.pm.PackageManager.NameNotFoundException) { id }

    private companion object {
        var cachedApps: List<Pair<String, String>>? = null
        val PLAIN = setOf("var", "regex", "color", "path") // Aquí no se esperan variables
        val BUILT_IN = listOf("fecha" to "la fecha de hoy", "hora" to "la hora", "bateria" to "% de batería", "app" to "app abierta", "macro" to "nombre de la macro", "ciclo" to "número de vuelta")
    }
}
