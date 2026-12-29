package com.russofranco.frmacro.service

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.Notification
import android.app.PendingIntent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import com.russofranco.frmacro.Store
import com.russofranco.frmacro.core.Engine
import com.russofranco.frmacro.core.Macro
import com.russofranco.frmacro.core.Run
import com.russofranco.frmacro.core.Step
import com.russofranco.frmacro.core.StoppedException
import java.util.concurrent.ConcurrentHashMap

fun Context.appIntent(): Intent = packageManager.getLaunchIntentForPackage(packageName)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

/** Vuelve a la app tal como estaba (por ejemplo, con el editor abierto). */
fun Context.returnToApp() {
    val task = getSystemService(ActivityManager::class.java).appTasks.firstOrNull()
    if (task != null) task.moveToFront() else startActivity(appIntent())
}

/** Servicio de accesibilidad: une disparadores, motor, pantalla y controles flotantes. */
class FrService : AccessibilityService() {
    lateinit var screen: Screen private set
    lateinit var texts: Texts private set
    lateinit var overlays: Overlays private set
    lateinit var triggers: Triggers private set
    lateinit var runner: Runner private set
    private lateinit var device: Device

    override fun onServiceConnected() {
        screen = Screen(this)
        texts = Texts(this)
        overlays = Overlays(this)
        triggers = Triggers(this)
        device = Device(this)
        runner = Runner(this, device)
        instance = this
        triggers.start()
        overlays.refresh()
        Store.listeners.forEach { it() }
    }

    fun copy(text: String) = device.copy(text)
    fun share(text: String) = device.share(text)
    fun shareImage(uri: Uri) = device.shareImage(uri)
    fun open(intent: Intent) = device.open(intent)

    override fun onAccessibilityEvent(event: AccessibilityEvent) { if (instance === this) triggers.onEvent(event) }
    override fun onKeyEvent(event: KeyEvent): Boolean { if (instance === this) triggers.onKey(event); return false }
    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean { close(); return super.onUnbind(intent) }
    override fun onDestroy() { close(); super.onDestroy() }

    private fun close() {
        if (instance !== this) return
        instance = null
        runner.stopAll()
        triggers.stop()
        overlays.closeAll()
        device.release()
        Store.listeners.forEach { it() }
    }

    companion object {
        @Volatile var instance: FrService? = null
            private set
    }
}

class Runner(private val service: FrService, host: Device) {
    private val engine = Engine(host)
    private val runs = ConcurrentHashMap<String, Run>()
    private val main = Handler(Looper.getMainLooper())
    private val wake = service.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FrMacro:macro")

    val busy: Boolean get() = runs.isNotEmpty()
    fun isRunning(id: String) = runs.containsKey(id)

    /** @param manual lanzada a mano: no se miran las condiciones. */
    fun start(macro: Macro, data: Map<String, String> = emptyMap(), manual: Boolean = false) {
        val run = Run(macro, data)
        if (runs.putIfAbsent(macro.id, run) != null) return // Ya está en marcha
        Thread({
            try {
                if (manual || engine.allowed(macro, run)) {
                    wake.acquire(60 * 60 * 1000L)
                    changed()
                    if (macro.id != QUICK) Store.log("▶ ${macro.name}")
                    engine.run(run)
                    if (macro.id != QUICK) Store.log("✔ ${macro.name}")
                }
            } catch (e: StoppedException) {
                Store.log("■ ${macro.name}: detenida")
            } catch (e: Throwable) {
                Store.log("✖ ${macro.name}: ${e.message ?: e.javaClass.simpleName}")
                service.overlays.message("${macro.name}: ${e.message ?: "error"}")
            } finally {
                runs.remove(macro.id)
                if (runs.isEmpty() && wake.isHeld) try { wake.release() } catch (e: RuntimeException) { /* ya venció */ }
                changed()
            }
        }, "macro").start()
    }

    /** Una sola acción lanzada desde el botón flotante. */
    fun quick(name: String, vararg steps: Step) {
        // Deja tiempo para que desaparezca el panel
        val wait = Step.of("wait", "ms" to 350)
        start(Macro(id = QUICK, name = name, stopOnError = false, actions = (listOf(wait) + steps).toMutableList()), manual = true)
    }

    /** Prueba un solo paso de una macro. */
    fun tryStep(step: Step) = start(Macro(id = QUICK, name = "Prueba", stopOnError = true, actions = mutableListOf(step.copy().apply { off = false })), manual = true)

    /** Para accesos directos: la pone en marcha o, si ya lo está, la detiene. */
    fun toggle(id: String) {
        if (isRunning(id)) return stop(id)
        val macro = Store.macros.firstOrNull { it.id == id } ?: return service.overlays.message("Esa macro ya no existe")
        start(macro, manual = true)
    }

    fun stop(id: String) { runs[id]?.stop() }
    fun stopAll() = runs.values.forEach { it.stop() }

    private fun changed() { main.post { service.overlays.refresh(); Store.listeners.forEach { it() } } }

    companion object { const val QUICK = "quick" }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) { FrService.instance?.triggers?.onAlarm() }
}

class NotificationListener : NotificationListenerService() {
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val notification = sbn.notification
        if (sbn.packageName == packageName || sbn.isOngoing || notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val extras = notification.extras
        FrService.instance?.triggers?.onNotification(
            sbn.packageName,
            extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty(),
            (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty(),
        )
    }
}

/** Botón de los ajustes rápidos: muestra u oculta el botón flotante. */
class BubbleTile : TileService() {
    override fun onStartListening() = show()

    private fun show() {
        qsTile?.apply { state = if (FrService.instance != null && Store.bubble) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE; updateTile() }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated") // La variante antigua sólo se usa antes de Android 14
    @Suppress("DEPRECATION")
    override fun onClick() {
        val service = FrService.instance
        if (service != null) {
            Store.bubble = !Store.bubble
            service.overlays.refresh()
            return show()
        }
        val settings = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 0, settings, PendingIntent.FLAG_IMMUTABLE))
        else startActivityAndCollapse(settings)
    }
}

/** Botón de los ajustes rápidos que lanza la macro elegida en la app. */
class MacroTile : TileService() {
    private fun macro() = Store.macros.firstOrNull { it.id == Store.tileMacro }

    override fun onStartListening() {
        qsTile?.apply { label = macro()?.name ?: "Macro"; state = if (macro() == null) Tile.STATE_UNAVAILABLE else Tile.STATE_INACTIVE; updateTile() }
    }

    override fun onClick() {
        val service = FrService.instance ?: return
        val macro = macro() ?: return
        service.performGlobalAction(if (Build.VERSION.SDK_INT >= 31) AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE else AccessibilityService.GLOBAL_ACTION_BACK)
        Handler(Looper.getMainLooper()).postDelayed({ service.runner.toggle(macro.id) }, 700)
    }
}
