package com.russofranco.frmacro.core

enum class Kind { TEXT, LONG_TEXT, NUMBER, BOOL, CHOICE, POINT, RECT, APP, TIME, DAYS, CONDITION, MACRO, IMAGE }

class Field(
    val key: String,
    val label: String,
    val kind: Kind,
    val default: String = "",
    val options: List<Pair<String, String>> = emptyList(),
    /** Sólo se muestra si otro campo tiene uno de estos valores. */
    val onlyIf: Pair<String, Set<String>>? = null,
    val hint: String = "",
    /** Se muestra al desplegar "Más opciones". */
    val extra: Boolean = false,
) {
    fun extra() = Field(key, label, kind, default, options, onlyIf, hint, true)
}

enum class Role { TRIGGER, CONSTRAINT, ACTION }

class Spec(
    val role: Role,
    val type: String,
    val group: String,
    val label: String,
    val fields: List<Field>,
    val help: String,
    val summary: (Step) -> String,
) {
    fun field(key: String) = fields.firstOrNull { it.key == key }
    fun option(step: Step, key: String): String =
        field(key)?.options?.firstOrNull { it.first == step.text(key) }?.second ?: step.text(key)
}

/**
 * Todo lo que la app sabe hacer. El editor, los resúmenes y los valores por defecto salen de aquí;
 * lo que hace cada tipo está en Actions, Conditions y Triggers.
 */
object Catalog {
    private val specs = LinkedHashMap<String, Spec>()

    /** Lo que más se usa, para mostrarlo primero. */
    private val COMMON = listOf("tap_text", "tap", "autoscroll", "shot", "wait", "open_app", "input", "tap_image", "copy_screen", "repeat", "t_time", "t_text", "t_app", "t_volume", "t_notification")
    fun common(role: Role): List<Spec> = COMMON.mapNotNull { specs[it] }.filter { it.role == role }

    fun find(type: String): Spec? = specs[type]
    fun all(role: Role): List<Spec> = specs.values.filter { it.role == role }

    private val OPS = listOf(
        "eq" to "es igual a", "ne" to "es distinto de", "gt" to "es mayor que", "lt" to "es menor que",
        "ge" to "es mayor o igual que", "le" to "es menor o igual que",
        "contains" to "contiene", "ncontains" to "no contiene", "regex" to "coincide con (regex)",
    )
    val SCROLLS = listOf(
        "down" to "Deslizar: bajar", "right" to "Deslizar: página siguiente (derecha)",
        "up" to "Deslizar: subir", "left" to "Deslizar: página anterior (izquierda)",
        "node" to "Accesibilidad: avanzar la lista", "tap" to "Tocar un punto (botón Siguiente)",
        "edge" to "Tocar borde derecho (lectores)",
    )
    private val TARGETS = listOf("window" to "Ventana de la app", "screen" to "Pantalla completa", "region" to "Región")
    private val ON_OFF = listOf("on" to "Encender", "off" to "Apagar", "toggle" to "Alternar")

    private fun add(role: Role, type: String, group: String, label: String, vararg fields: Field, help: String = "", describe: Spec.(Step) -> String) {
        lateinit var spec: Spec
        spec = Spec(role, type, group, label, fields.toList(), help) { step -> describe(spec, step) }
        specs[type] = spec
    }

    private fun text(key: String, label: String, default: String = "", hint: String = "", onlyIf: Pair<String, Set<String>>? = null) =
        Field(key, label, Kind.TEXT, default, hint = hint, onlyIf = onlyIf)
    private fun long(key: String, label: String, default: String = "", hint: String = "", onlyIf: Pair<String, Set<String>>? = null) =
        Field(key, label, Kind.LONG_TEXT, default, hint = hint, onlyIf = onlyIf)
    private fun number(key: String, label: String, default: Long, onlyIf: Pair<String, Set<String>>? = null) =
        Field(key, label, Kind.NUMBER, default.toString(), onlyIf = onlyIf)
    private fun bool(key: String, label: String, default: Boolean = false, onlyIf: Pair<String, Set<String>>? = null) =
        Field(key, label, Kind.BOOL, default.toString(), onlyIf = onlyIf)
    private fun choice(key: String, label: String, options: List<Pair<String, String>>, onlyIf: Pair<String, Set<String>>? = null) =
        Field(key, label, Kind.CHOICE, options.first().first, options, onlyIf)
    private fun point(key: String, label: String, onlyIf: Pair<String, Set<String>>? = null) =
        Field(key, label, Kind.POINT, hint = "x,y", onlyIf = onlyIf)
    private fun rect(key: String, label: String, onlyIf: Pair<String, Set<String>>? = null) =
        Field(key, label, Kind.RECT, hint = "x,y,ancho,alto", onlyIf = onlyIf)
    private fun app(key: String = "app", label: String = "Aplicación") = Field(key, label, Kind.APP)

    private val image = Field("image", "Imagen que buscar", Kind.IMAGE)
    private val similarity = number("similarity", "Parecido mínimo (0-100)", 80).extra()

    private fun short(text: String) = text.replace('\n', ' ').let { if (it.length > 40) it.take(39) + "…" else it }
    private fun appName(id: String) = if (id.isEmpty()) "cualquier app" else id.substringAfterLast('.')
    private fun duration(ms: Long) = if (ms >= 1000) "${ms / 1000.0} s".replace(".0 s", " s") else "$ms ms"

    private val region = "target" to setOf("region")

    init { triggers(); constraints(); touch(); captures(); texts(); apps(); device(); data(); flow() }

    private fun triggers() {
        val g = "Disparador"
        fun t(type: String, label: String, vararg f: Field, help: String = "", s: Spec.(Step) -> String = { label }) =
            add(Role.TRIGGER, type, g, label, *f, help = help, describe = s)
        t("t_time", "A una hora", Field("time", "Hora", Kind.TIME, "08:00"), Field("days", "Días", Kind.DAYS, "1234567")) {
            "A las ${it.text("time")}, ${Schedule.daysLabel(it.text("days"))}"
        }
        t("t_interval", "Cada cierto tiempo", number("minutes", "Minutos", 30)) { "Cada ${it.text("minutes")} min" }
        t("t_app", "App abierta o cerrada", app(), choice("event", "Cuando", listOf("open" to "se abre", "close" to "se cierra"))) {
            "${option(it, "event").replaceFirstChar(Char::uppercase)} ${appName(it.text("app"))}"
        }
        t("t_notification", "Notificación recibida", app(), text("contains", "Que contenga (opcional)"),
            help = "Requiere el acceso a notificaciones. Deja {notif_app}, {notif_titulo} y {notif_texto}.") {
            "Notificación de ${appName(it.text("app"))}" + it.text("contains").let { c -> if (c.isEmpty()) "" else " con \"${short(c)}\"" }
        }
        t("t_text", "Aparece un texto en pantalla", text("text", "Texto"), app(label = "Sólo en la app (opcional)")) { "Aparece \"${short(it.text("text"))}\"" }
        t("t_volume", "Botón de volumen", choice("key", "Botón", listOf("up" to "Subir", "down" to "Bajar")),
            choice("press", "Pulsación", listOf("double" to "Doble", "long" to "Larga")),
            help = "El volumen sigue funcionando con las pulsaciones normales.") {
            "Volumen ${option(it, "key").lowercase()}: pulsación ${option(it, "press").lowercase()}"
        }
        t("t_shake", "Agitar el móvil")
        t("t_screen", "Pantalla", choice("event", "Cuando", listOf("on" to "se enciende", "off" to "se apaga", "unlock" to "se desbloquea"))) { "La pantalla ${option(it, "event")}" }
        t("t_power", "Cargador", choice("event", "Cuando", listOf("on" to "se conecta", "off" to "se desconecta"))) { "El cargador ${option(it, "event")}" }
        t("t_battery", "Nivel de batería", choice("event", "Cuando", listOf("below" to "baja de", "above" to "sube de")), number("level", "Porcentaje", 20)) { "La batería ${option(it, "event")} ${it.text("level")} %" }
        t("t_wifi", "Wi-Fi", choice("event", "Cuando", listOf("on" to "se conecta", "off" to "se desconecta"))) { "El Wi-Fi ${option(it, "event")}" }
        t("t_headset", "Auriculares", choice("event", "Cuando", listOf("on" to "se conectan", "off" to "se desconectan"))) { "Los auriculares ${option(it, "event")}" }
        t("t_boot", "Al encender el móvil")
    }

    private fun constraints() {
        val g = "Condición"
        fun c(type: String, label: String, vararg f: Field, help: String = "", s: Spec.(Step) -> String) =
            add(Role.CONSTRAINT, type, g, label, *f, help = help, describe = s)
        c("c_compare", "Comparar valores", text("left", "Valor", "{contador}"), choice("op", "Condición", OPS), text("right", "Con", "0"),
            help = "Usa {nombre} para leer una variable.") { "${it.text("left")} ${option(it, "op")} ${it.text("right")}" }
        c("c_text", "Hay un texto en pantalla", text("text", "Texto"), bool("ocr", "Buscar también en imágenes (OCR)")) { "Se ve \"${short(it.text("text"))}\"" }
        c("c_image", "Hay una imagen en pantalla", image, similarity, help = "Marca un icono en la pantalla. Deja su posición en {imagen}, que puedes usar como punto.") { "Se ve la imagen" }
        c("c_app", "App en primer plano", app()) { "Está abierta ${appName(it.text("app"))}" }
        c("c_time", "Franja horaria", Field("from", "Desde", Kind.TIME, "08:00"), Field("to", "Hasta", Kind.TIME, "22:00"), Field("days", "Días", Kind.DAYS, "1234567")) {
            "De ${it.text("from")} a ${it.text("to")}, ${Schedule.daysLabel(it.text("days"))}"
        }
        c("c_battery", "Batería", choice("op", "La batería", OPS.subList(2, 6)), number("level", "Porcentaje", 20)) { "La batería ${option(it, "op")} ${it.text("level")} %" }
        c("c_charging", "Cargando") { "Está cargando" }
        c("c_wifi", "Wi-Fi conectado") { "Hay Wi-Fi" }
        c("c_screen", "Pantalla encendida") { "Pantalla encendida" }
        c("c_unlocked", "Móvil desbloqueado") { "Móvil desbloqueado" }
        c("c_headset", "Auriculares conectados") { "Con auriculares" }
        c("c_pixel", "Color en un punto", point("at", "Punto"), text("color", "Color", "#FFFFFF", "#RRGGBB"), number("tolerance", "Tolerancia (0-255)", 20)) { "En ${it.text("at")} hay ${it.text("color")}" }
    }

    private fun a(group: String, type: String, label: String, vararg f: Field, help: String = "", s: Spec.(Step) -> String = { label }) =
        add(Role.ACTION, type, group, label, *f, help = help, describe = s)

    private fun touch() {
        val g = "Toques y gestos"
        a(g, "tap", "Tocar", point("at", "Punto"), number("times", "Veces", 1), number("gap", "Pausa entre toques (ms)", 100).extra(),
            number("jitter", "Variación aleatoria (px)", 0).extra(), help = "Un punto fijo de la pantalla, que marcas tú.") { "Tocar ${it.text("at")}" + if (it.long("times") > 1) " × ${it.text("times")}" else "" }
        a(g, "long_press", "Mantener pulsado", point("at", "Punto"), number("ms", "Duración (ms)", 800)) { "Mantener ${it.text("at")} ${duration(it.long("ms"))}" }
        a(g, "swipe", "Deslizar", point("from", "Desde"), point("to", "Hasta"), number("ms", "Duración (ms)", 300)) { "Deslizar ${it.text("from")} → ${it.text("to")}" }
        a(g, "path", "Gesto grabado", long("path", "Recorrido (x,y x,y …)"), number("ms", "Duración (ms)", 300)) { "Gesto grabado de ${duration(it.long("ms"))}" }
        a(g, "pinch", "Pellizcar", point("at", "Centro"), choice("dir", "Zoom", listOf("in" to "Acercar", "out" to "Alejar")), number("size", "Amplitud (px)", 400)) { "Pellizcar: ${option(it, "dir").lowercase()}" }
        a(g, "tap_text", "Tocar un texto o botón", text("text", "Texto"), bool("exact", "Coincidencia exacta").extra(), number("timeout", "Esperar hasta (ms)", 5000).extra(),
            bool("ocr", "Buscar también en imágenes (OCR)").extra(), help = "Busca el botón por su texto: funciona aunque cambie de sitio.") { "Tocar \"${short(it.text("text"))}\"" }
        a(g, "tap_image", "Tocar una imagen o icono", image, number("timeout", "Esperar hasta (ms)", 5000).extra(), similarity,
            help = "Marca un icono en la pantalla: FrMacro lo busca y lo toca esté donde esté. Ideal para juegos y botones sin texto. Deja su posición en {imagen}.") { "Tocar la imagen" }
        a(g, "input", "Escribir texto", long("text", "Texto"), bool("append", "Añadir a lo ya escrito"), help = "Toca antes el campo donde quieres escribir.") { "Escribir \"${short(it.text("text"))}\"" }
        a(g, "scroll", "Hacer scroll", choice("method", "Movimiento", SCROLLS), number("percent", "Recorrido (% de la pantalla)", 60).extra(),
            point("at", "Punto", "method" to setOf("tap"))) { option(it, "method") }
        a(g, "key", "Botón del sistema", choice("key", "Botón", listOf("back" to "Atrás", "home" to "Inicio", "recents" to "Recientes",
            "notifications" to "Notificaciones", "quick" to "Ajustes rápidos", "power" to "Menú de apagado", "lock" to "Bloquear pantalla",
            "split" to "Pantalla dividida", "shade" to "Cerrar notificaciones"))) { "Botón: ${option(it, "key")}" }
    }

    private fun captures() {
        val g = "Capturas"
        val target = choice("target", "Qué capturar", TARGETS)
        val area = rect("rect", "Región", region)
        a(g, "shot", "Captura de pantalla", target, area, help = "Una sola captura, de la ventana, la pantalla o una región.") { "Capturar: ${option(it, "target").lowercase()}" }
        a(g, "autoscroll", "Scroll automático con capturas", choice("method", "Movimiento", SCROLLS), point("at", "Punto a tocar", "method" to setOf("tap")),
            bool("end", "Detenerse al llegar al final", true), bool("pdf", "Reunirlas también en un PDF"), target, area,
            number("percent", "Recorrido (% de la pantalla)", 70).extra(), number("delay", "Espera tras cada paso (ms)", 700).extra(),
            number("max", "Máximo de capturas (0 = sin límite)", 300).extra(),
            help = "Avanza sola y guarda una captura por cada cambio.") {
            "Capturas con scroll: ${option(it, "method").lowercase()}" + if (it.bool("end")) ", hasta el final" else ""
        }
        a(g, "longshot", "Captura larga", target, area, bool("pdf", "Guardar también en PDF"), number("percent", "Recorrido (% de la zona)", 55).extra(),
            number("delay", "Espera tras cada paso (ms)", 500).extra(), number("max", "Máximo de tramos", 60).extra(), help = "Baja hasta el final y lo une todo en una sola imagen.") { "Captura larga: ${option(it, "target").lowercase()}" }
    }

    private fun texts() {
        val g = "Copiar texto"
        val to = choice("to", "Guardar en", listOf("clip" to "El portapapeles", "var" to "Una variable", "file" to "Un archivo"))
        val name = text("var", "Variable", "texto", onlyIf = "to" to setOf("var"))
        val file = text("file", "Archivo", "textos.txt", onlyIf = "to" to setOf("file"))
        a(g, "copy_screen", "Copiar todo el texto", choice("source", "Leer de", listOf("nodes" to "La app", "ocr" to "La imagen (OCR)")), to, name, file) { "Copiar el texto de la pantalla" }
        a(g, "copy_scroll", "Copiar texto hasta el final", to, name, file,
            number("delay", "Espera tras cada paso (ms)", 500).extra(), number("max", "Máximo de pasos", 100).extra(),
            help = "Hace scroll y reúne todo el texto, sin repetir.") { "Copiar todo el texto haciendo scroll" }
        a(g, "read_region", "Leer una región (OCR)", rect("rect", "Región"), text("var", "Variable", "texto")) { "Leer región en {${it.text("var")}}" }
        a(g, "read_qr", "Leer códigos QR y de barras", text("var", "Variable", "codigo")) { "Leer códigos en {${it.text("var")}}" }
        a(g, "clip", "Poner en el portapapeles", long("text", "Texto")) { "Copiar \"${short(it.text("text"))}\"" }
    }

    private fun apps() {
        val g = "Apps y conexión"
        a(g, "open_app", "Abrir una app", app(), help = "Abre la aplicación que elijas.") { "Abrir ${appName(it.text("app"))}" }
        a(g, "open_url", "Abrir un enlace", text("url", "Dirección", "https://", "También tel:, geo:, mailto:…")) { "Abrir ${short(it.text("url"))}" }
        a(g, "share", "Compartir texto", long("text", "Texto")) { "Compartir \"${short(it.text("text"))}\"" }
        a(g, "http", "Petición web (HTTP)", choice("method", "Método", listOf("GET" to "GET", "POST" to "POST", "PUT" to "PUT", "DELETE" to "DELETE")), text("url", "Dirección", "https://"),
            long("headers", "Cabeceras (Nombre: valor)").extra(), long("body", "Contenido", onlyIf = "method" to setOf("POST", "PUT")),
            text("path", "Extraer del JSON (opcional)", hint = "datos.lista[0].nombre").extra(), text("var", "Guardar en la variable", "respuesta"),
            help = "Deja también {http_estado}.") { "${it.text("method")} ${short(it.text("url"))}" }
    }

    private fun device() {
        val g = "Móvil"
        a(g, "toast", "Mostrar un mensaje", text("text", "Texto")) { "Mensaje \"${short(it.text("text"))}\"" }
        a(g, "notify", "Crear una notificación", text("title", "Título", "FrMacro"), long("text", "Texto")) { "Notificar \"${short(it.text("text"))}\"" }
        a(g, "speak", "Leer en voz alta", long("text", "Texto")) { "Decir \"${short(it.text("text"))}\"" }
        a(g, "vibrate", "Vibrar", number("ms", "Duración (ms)", 400)) { "Vibrar ${duration(it.long("ms"))}" }
        a(g, "torch", "Linterna", choice("mode", "Acción", ON_OFF)) { "Linterna: ${option(it, "mode").lowercase()}" }
        a(g, "volume", "Volumen", choice("stream", "Sonido", listOf("music" to "Multimedia", "ring" to "Llamadas", "alarm" to "Alarma")), number("level", "Porcentaje", 50)) { "Volumen de ${option(it, "stream").lowercase()} al ${it.text("level")} %" }
        a(g, "brightness", "Brillo", number("level", "Porcentaje", 50), help = "La primera vez pide permiso para modificar ajustes.") { "Brillo al ${it.text("level")} %" }
        a(g, "media", "Control de música", choice("key", "Acción", listOf("toggle" to "Reproducir / pausar", "next" to "Siguiente", "prev" to "Anterior", "stop" to "Detener"))) { "Música: ${option(it, "key").lowercase()}" }
        a(g, "ringer", "Modo de sonido", choice("mode", "Modo", listOf("normal" to "Sonido", "vibrate" to "Vibración"))) { "Modo ${option(it, "mode").lowercase()}" }
    }

    private fun data() {
        val g = "Variables y datos"
        a(g, "set", "Guardar una variable", text("var", "Nombre", "contador"), choice("mode", "Valor", listOf("text" to "Texto", "calc" to "Operación", "random" to "Número al azar")),
            text("value", "Contenido", "0", "{contador} + 1", "mode" to setOf("text", "calc")),
            number("min", "Mínimo", 1, "mode" to setOf("random")), number("max", "Máximo", 100, "mode" to setOf("random"))) {
            if (it.text("mode") == "random") "{${it.text("var")}} = azar ${it.text("min")}-${it.text("max")}" else "{${it.text("var")}} = ${short(it.text("value"))}"
        }
        a(g, "extract", "Extraer parte de un texto", text("text", "Texto", "{texto}"), text("regex", "Patrón (regex)", "\\d+"), text("var", "Guardar en", "resultado"),
            help = "Guarda el primer grupo entre paréntesis o, si no hay, toda la coincidencia.") { "Extraer ${short(it.text("regex"))} en {${it.text("var")}}" }
        a(g, "write", "Escribir en un archivo", text("file", "Archivo", "registro.txt"), long("text", "Texto", "{fecha} {hora}"), bool("append", "Añadir al final", true), help = "Se guarda en Documentos/FrMacro.") { "Escribir en ${it.text("file")}" }
        a(g, "log", "Anotar en el registro", text("text", "Texto")) { "Anotar \"${short(it.text("text"))}\"" }
    }

    private fun flow() {
        val g = "Control"
        val cond = Field("cond", "Condición", Kind.CONDITION)
        val not = bool("not", "Al revés (si NO se cumple)")
        fun condition(it: Step) = (if (it.bool("not")) "NO " else "") + (it.condition()?.summary() ?: "(sin condición)")
        a(g, "wait", "Esperar", number("ms", "Milisegundos", 1000), number("random", "Más un tiempo al azar de hasta (ms)", 0).extra(), help = "1000 ms = 1 segundo.") { "Esperar ${duration(it.long("ms"))}" + if (it.long("random") > 0) " a ${duration(it.long("ms") + it.long("random"))}" else "" }
        a(g, "wait_for", "Esperar a que se cumpla", cond, not, number("timeout", "Como máximo (ms)", 10000), help = "Deja {cumplido} con si o no.") { "Esperar a: ${condition(it)}" }
        a(g, "if", "Si…", cond, not) { "Si ${condition(it)}" }
        a(g, "else", "Si no")
        a(g, "endif", "Fin del Si")
        a(g, "repeat", "Repetir", number("times", "Veces (0 = sin fin)", 10), number("seconds", "Durante un máximo de segundos (0 = sin límite)", 0), help = "Repite los pasos que pongas entre este y «Fin de repetir». Deja {ciclo} con el número de vuelta.") {
            (if (it.text("times") == "0") "Repetir sin fin" else "Repetir ${it.text("times")} veces") + if (it.long("seconds") > 0) ", ${it.text("seconds")} s como máximo" else ""
        }
        a(g, "while", "Mientras…", cond, not) { "Mientras ${condition(it)}" }
        a(g, "endrepeat", "Fin de repetir")
        a(g, "break", "Salir del bucle")
        a(g, "run_macro", "Ejecutar otra macro", Field("macro", "Macro", Kind.MACRO))
        a(g, "enable_macro", "Activar o desactivar una macro", Field("macro", "Macro", Kind.MACRO), choice("mode", "Acción", ON_OFF))
        a(g, "stop", "Terminar la macro")
    }
}
