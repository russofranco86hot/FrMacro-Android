package com.russofranco.frmacro.ui

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import com.russofranco.frmacro.Store
import com.russofranco.frmacro.core.Macro
import com.russofranco.frmacro.core.Step
import com.russofranco.frmacro.core.Templates
import com.russofranco.frmacro.service.FrService
import java.util.UUID

class MainActivity : Activity() {
    private var tab = 0
    private var shown = ""
    private val main = Handler(Looper.getMainLooper())
    private val redraw = Runnable { if (!isDestroyed && state() != shown) show(true) }
    private val refresh: () -> Unit = { main.removeCallbacks(redraw); main.postDelayed(redraw, 250) }

    // Redibujar cancela el toque en curso: sólo se hace si cambió algo de lo que se ve
    private fun state(): String = "$tab ${FrService.instance != null} " + when (tab) {
        0 -> Store.macros.joinToString { it.toJson().toString() + (FrService.instance?.runner?.isRunning(it.id) == true) }
        3 -> Store.logText()
        else -> ""
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        // Tras instalar, el icono puede abrir una segunda pantalla inicial encima de la que ya había
        if (!isTaskRoot && intent.hasCategory(Intent.CATEGORY_LAUNCHER)) return finish()
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
    }

    override fun onResume() { super.onResume(); Store.listeners += refresh; show(true) }
    override fun onPause() { Store.listeners -= refresh; main.removeCallbacks(redraw); super.onPause() }

    private fun show(keepScroll: Boolean = false) {
        shown = state()
        val names = listOf("Macros", "Ajustes", "Variables", "Registro")
        val header = column(12).apply {
            put(label("⚡ FrMacro", 24f, Colors.accent, true), 0)
            put(buttons(*names.mapIndexed { i, name ->
                button(name, if (i == tab) Colors.accent else Colors.card) { tab = i; show() }.apply { textSize = 13f; setPadding(0, paddingTop, 0, paddingBottom) }
            }.toTypedArray()), 10)
        }
        val content = column(12).apply {
            setPadding(paddingLeft, 0, paddingRight, paddingBottom)
            if (FrService.instance == null) put(accessibilityCard())
            when (tab) { 0 -> macros(this); 1 -> settings(this); 2 -> variables(this); else -> log(this) }
        }
        page(header, content, keepScroll = keepScroll)
    }

    private fun accessibilityCard(): View = card().apply {
        put(label("Falta activar FrMacro", 17f, Colors.red, true), 0)
        put(label("1. Pulsa «Abrir Accesibilidad», entra en FrMacro y actívalo.\n\n2. Si aparece «Ajuste restringido»: pulsa «Información de la app», abre el menú ⋮ de arriba a la derecha, elige «Permitir ajustes restringidos» y repite el paso 1.", 14f), 6)
        put(buttons(
            button("Abrir Accesibilidad", Colors.accent) { open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
            button("Información de la app") { open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }), 12)
    }

    private fun open(intent: Intent) = try { startActivity(intent) } catch (e: Exception) { toast("Este móvil no tiene esa pantalla de ajustes") }
    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    // ---------- Macros ----------

    private fun macros(box: LinearLayout) {
        box.put(buttons(
            button("+ Nueva macro", Colors.accent) { startActivity(Intent(this, MacroActivity::class.java)) },
            button("Plantillas") { templates() }))
        if (Store.macros.isEmpty()) box.put(label("Aún no hay macros. Crea una, usa una plantilla, o grábala desde el botón flotante ⚡.", 15f, Colors.dim), 20)
        for (macro in Store.macros) {
            val running = FrService.instance?.runner?.isRunning(macro.id) == true
            box.put(card { edit(macro.id) }.apply {
                put(row().apply {
                    fill(label(macro.name, 17f, bold = true))
                    addView(toggle("", macro.enabled) { Store.setEnabled(macro.id, it) }.apply { contentDescription = "Activar ${macro.name}" })
                }, 0)
                val triggers = macro.triggers.joinToString(" · ") { it.summary() }.ifEmpty { "Se lanza a mano" }
                put(label("$triggers\n${macro.actions.size} acciones", 13f, Colors.dim), 2)
                put(buttons(
                    if (running) button("■ Detener", Colors.red) { FrService.instance?.runner?.stop(macro.id) }
                    else button("▶ Ejecutar", Colors.green) { run(macro) },
                    button("Más…") { more(macro) }), 10)
            })
        }
    }

    private fun edit(id: String) = startActivity(Intent(this, MacroActivity::class.java).putExtra("id", id))

    private fun run(macro: Macro) {
        val service = FrService.instance ?: return toast("Activa primero FrMacro en Accesibilidad")
        moveTaskToBack(true) // Las macros actúan sobre la app que quede delante
        window.decorView.postDelayed({ service.runner.start(macro, manual = true) }, 700)
    }

    private fun more(macro: Macro) {
        AlertDialog.Builder(this).setTitle(macro.name).setItems(arrayOf("Editar", "Duplicar", "Compartir", "Borrar")) { _, i ->
            when (i) {
                0 -> edit(macro.id)
                1 -> Store.save(macro.duplicate(macro.name + " (copia)"))
                2 -> startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, macro.toJson().toString(2)), macro.name))
                else -> AlertDialog.Builder(this).setMessage("¿Borrar \"${macro.name}\"?").setNegativeButton("No", null)
                    .setPositiveButton("Borrar") { _, _ -> Store.delete(macro.id) }.show()
            }
        }.show()
    }

    private fun templates() {
        AlertDialog.Builder(this).setTitle("Plantillas").setItems(Templates.all.map { it.name }.toTypedArray()) { _, i ->
            val copy = Templates.all[i].duplicate()
            Store.save(copy)
            edit(copy.id)
        }.show()
    }

    // ---------- Ajustes ----------

    private fun settings(box: LinearLayout) {
        box.put(card().apply {
            put(toggle("Mostrar el botón flotante ⚡", Store.bubble) { Store.bubble = it; FrService.instance?.overlays?.refresh() }, 0)
            put(toggle("Guardar en JPEG (ocupa menos)", Store.jpeg) { Store.jpeg = it })
        })
        box.put(card().apply {
            put(label("Permisos", 16f, bold = true), 0)
            put(button("Accesibilidad") { open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) })
            put(button("Leer notificaciones (para ese disparador)") { open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) })
            put(button("Modificar ajustes (para el brillo)") { open(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName"))) })
            put(button("Quitar el ahorro de batería") { open(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) })
        })
        box.put(card().apply {
            put(label("Copia de seguridad", 16f, bold = true), 0)
            put(buttons(
                button("Exportar") { startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/json").addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE, "FrMacro.json"), 1) },
                button("Importar") { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE), 2) }))
        })
        box.put(label("Versión " + packageManager.getPackageInfo(packageName, 0).versionName, 13f, Colors.dim), 16)
    }

    @Deprecated("API de la plataforma")
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        val uri = data?.data ?: return
        if (result != RESULT_OK) return
        try {
            if (request == 1) {
                contentResolver.openOutputStream(uri, "wt")!!.use { it.write(Macro.listToJson(Store.macros).toByteArray()) }
                toast("${Store.macros.size} macros exportadas")
            } else import(contentResolver.openInputStream(uri)!!.use { it.readBytes().toString(Charsets.UTF_8) })
        } catch (e: Exception) {
            toast("No se pudo: ${e.message}")
        }
    }

    private fun import(original: String) {
        var text = original
        // Si una macro ya existe se importa como copia, conservando las llamadas entre macros
        for (macro in Macro.listFromJson(original)) if (Store.macros.any { it.id == macro.id }) text = text.replace(macro.id, UUID.randomUUID().toString())
        val macros = Macro.listFromJson(text)
        // Desactivadas: conviene revisar lo que hacen antes de que se lancen solas
        macros.forEach { it.enabled = false; Store.save(it) }
        toast("${macros.size} macros importadas. Actívalas tras revisarlas.")
    }

    // ---------- Variables y registro ----------

    private fun variables(box: LinearLayout) {
        val variables = Store.variables()
        box.put(label("Se usan escribiendo {nombre} en cualquier campo. Siempre disponibles: {fecha} {hora} {bateria} {app} {macro}", 14f, Colors.dim))
        for ((name, value) in variables) box.put(card().apply {
            put(label("{$name}", 14f, Colors.accent, true), 0)
            put(label(if (value.length > 500) value.take(500) + "…" else value).apply { setTextIsSelectable(true) }, 2)
        })
        if (variables.isNotEmpty()) box.put(button("Borrar todas") { Store.clearVariables(); show() }, 16)
    }

    private fun log(box: LinearLayout) {
        box.put(button("Vaciar") { Store.clearLog() })
        box.put(label(Store.logText().ifEmpty { "Aquí aparecerá lo que hagan las macros." }, 13f).apply { setTextIsSelectable(true) }, 12)
    }
}
