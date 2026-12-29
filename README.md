# FrMacro para Android

Automatiza el móvil: macros con disparadores, condiciones y acciones, clicker, capturas automáticas con scroll, capturas largas y copia de texto desde cualquier app. Android 11 o posterior.

## Instalar

1. En el móvil, con tu sesión de GitHub iniciada, abre **Releases** en este repositorio y descarga `FrMacro.apk` de la versión más reciente.
2. Ábrelo y permite instalar desde esa fuente si Android lo pide.
3. Abre FrMacro y pulsa **Abrir Accesibilidad** → **FrMacro** → activar.
   - Si aparece **«Ajuste restringido»** (normal en apps que no vienen de Play Store): pulsa **Información de la app** en FrMacro → menú **⋮** arriba a la derecha → **Permitir ajustes restringidos**, y repite el paso.
   - Con la **Protección avanzada** de Android activada, el sistema no permite la accesibilidad a apps de automatización como esta. Hay que desactivar esa protección o no se podrá usar FrMacro.
4. Aparecerá el botón flotante **⚡**. En *Ajustes* están los permisos opcionales y conviene pulsar **Quitar el ahorro de batería**.

Las versiones nuevas se instalan encima y conservan tus macros.

## Por dónde empezar

En **Inicio** elige lo que quieres hacer (capturar con scroll, captura larga, copiar texto, clicker, grabar). FrMacro se aparta, abres la app que quieras y pulsas **Empezar**.

## Botón flotante ⚡

Se arrastra a cualquier borde. Mientras algo se ejecuta se convierte en **■**: tócalo para detenerlo todo.

| Opción | Qué hace |
|---|---|
| Ventana / Región / Pantalla | Captura al momento |
| Scroll automático | Avanza sola la app que tengas delante y guarda una captura por cada cambio, hasta el final si así lo eliges |
| Captura larga | Baja hasta el final y lo une todo en una sola imagen |
| Copiar: Elegir | Marca todos los textos de la pantalla: toca o arrastra sobre los que quieras, aunque la app no deje copiar |
| Copiar: De imagen | Lo mismo reconociendo el texto de fotos, vídeos o juegos (OCR en el propio móvil) |
| Copiar: Todo / Hasta el final | Copia todo lo visible, o todo el contenido haciendo scroll |
| QR | Lee códigos QR y de barras de la pantalla |
| ★ Favoritas | Tus macros marcadas como favoritas, a un toque |
| Clicker | Toca los puntos en orden, elige la pausa y las vueltas |
| Grabar macro | Usa el móvil con normalidad: anota toques, deslizamientos y pausas |

**Movimientos del scroll automático:** bajar, subir, página siguiente o anterior (deslizando), avanzar la lista por accesibilidad, tocar un punto (un botón «Siguiente») o tocar el borde derecho (lectores de libros).

Tras una captura puedes **verla, editarla** (recortar, tapar datos, señalar), **enviarla o borrarla**. El scroll automático y la captura larga también pueden crear un **PDF**.

Las imágenes van a *Imágenes/FrMacro*; los textos y PDF, a *Documentos/FrMacro*.

## Macros

- **Cuándo:** hora y días, intervalo, app abierta o cerrada, notificación, texto que aparece en pantalla, botón de volumen (doble o larga), agitar, pantalla, cargador, batería, Wi-Fi, auriculares, encendido del móvil.
- **Sólo si:** comparar variables, texto en pantalla, app abierta, franja horaria, batería, cargando, Wi-Fi, pantalla, bloqueo, auriculares, color de un punto.
- **Hacer:** toques y gestos, tocar un botón por su texto **o por su imagen** (iconos y juegos), escribir, botones del sistema, capturas, copiar y leer texto, abrir apps y enlaces, peticiones web, notificar, hablar, vibrar, linterna, volumen, brillo, música, archivos y variables.
- **Sin miedo a equivocarte:** deshacer, probar un solo paso, desactivar pasos sin borrarlos y cambiar la velocidad de lo grabado.
- **Lanzarlas:** desde la app, el botón flotante, un icono en la pantalla de inicio o un botón de los ajustes rápidos.
- **Control:** Si / Si no, Repetir, Mientras, Esperar a que se cumpla, ejecutar otra macro.
- **Variables:** escribe `{nombre}` en cualquier campo. Siempre disponibles: `{fecha}` `{hora}` `{bateria}` `{app}` `{macro}`.

Se pueden exportar e importar. Las importadas y las plantillas llegan **desactivadas** para que las revises antes.

## Límites de Android

- Las apps que bloquean las capturas (bancos, vídeo con protección) no se pueden capturar.
- Android permite unas 3 capturas por segundo como máximo.
- La búsqueda de imágenes necesita que el icono tenga el mismo tamaño que cuando lo marcaste.
- Al grabar, los gestos con dos dedos no se anotan; para eso está la acción *Pellizcar*.
- La grabadora repite cada gesto cuando levantas el dedo, por eso la app responde con un ligero retraso.

## Para desarrollar

```bash
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

- `core/`: motor, unión de imágenes, detección del final y catálogo de tipos. Sin Android, con pruebas.
- `service/`: servicio de accesibilidad, disparadores, acciones y controles flotantes.
- `demo/` y `prueba/`: app de ejemplo y prueba completa en emulador (Android 11 y 17), que también se ejecuta en cada subida.
- `ui/`: pantallas. Los formularios se generan desde `core/Catalog.kt`: para añadir una acción basta describirla ahí y programarla en `service/Device.kt`.

Cada subida a `main` compila, prueba y publica un APK con GitHub Actions. La clave de firma está en un borrador de release llamado «Clave de firma (no borrar)»: si se borra, habrá que desinstalar la app para poder instalar las versiones siguientes.
