package com.russofranco.frmacro.core

object Templates {
    private fun macro(name: String, triggers: List<Step>, vararg actions: Step, constraints: List<Step> = emptyList()) =
        // Desactivadas hasta que el usuario las revise
        Macro(name = name, enabled = false, triggers = triggers.toMutableList(), constraints = constraints.toMutableList(), actions = actions.toMutableList())

    private fun cond(type: String, condition: Step) = Step.of(type, "cond" to condition.toJson())

    val all = listOf(
        macro("Capturar páginas hasta el final (deslizar a la derecha)", emptyList(), Step.of("autoscroll", "method" to "right")),
        macro("Guardar un libro o presentación en PDF", emptyList(), Step.of("autoscroll", "method" to "right", "pdf" to true)),
        macro("Capturar una página larga al agitar", listOf(Step("t_shake")), Step("longshot")),
        macro("Copiar todo el texto con doble Volumen −", listOf(Step.of("t_volume", "key" to "down", "press" to "double")), Step("copy_screen")),
        macro("Pulsar un botón en cuanto aparezca", listOf(Step.of("t_text", "text" to "Omitir")), Step.of("tap_text", "text" to "Omitir")),
        macro("Aceptar un aviso que sale a veces (cada 10 s)", emptyList(), Step.of("repeat", "times" to 0), cond("if", Step.of("c_text", "text" to "Aceptar")),
            Step.of("tap_text", "text" to "Aceptar"), Step("endif"), Step.of("wait", "ms" to 10000), Step("endrepeat")),
        macro("Silenciar el móvil por la noche", listOf(Step.of("t_time", "time" to "23:00")), Step.of("ringer", "mode" to "vibrate"), Step.of("volume", "stream" to "music", "level" to 0)),
        macro("Abrir la música al conectar los auriculares", listOf(Step.of("t_headset", "event" to "on")), Step.of("volume", "stream" to "music", "level" to 40), Step.of("media", "key" to "toggle")),
        macro("Leer notificaciones en voz alta con auriculares", listOf(Step("t_notification")),
            Step.of("speak", "text" to "{notif_titulo}: {notif_texto}"), constraints = listOf(Step("c_headset"))),
        macro("Captura cada 5 minutos", listOf(Step.of("t_interval", "minutes" to 5)), Step.of("shot", "target" to "screen"), constraints = listOf(Step("c_unlocked"))),
        macro("Aviso de batería baja", listOf(Step.of("t_battery", "event" to "below", "level" to 20)), Step.of("vibrate", "ms" to 800), Step.of("speak", "text" to "Batería al {bateria} por ciento")),
        macro("Tocar hasta que aparezca un texto", emptyList(), Step.of("repeat", "times" to 100), Step.of("tap", "at" to "500,1000"), Step.of("wait", "ms" to 500),
            cond("if", Step.of("c_text", "text" to "Listo")), Step("break"), Step("endif"), Step("endrepeat"), Step.of("vibrate", "ms" to 400)),
    )
}
