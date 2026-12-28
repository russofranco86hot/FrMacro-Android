package com.russofranco.frmacro.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import com.russofranco.frmacro.Store
import com.russofranco.frmacro.core.Macro
import com.russofranco.frmacro.core.Schedule
import com.russofranco.frmacro.core.Step
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.sqrt

/** Vigila lo que ocurre en el móvil y lanza las macros que corresponda. Funciona en el hilo principal. */
class Triggers(private val service: FrService) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = HandlerThread("textos").apply { start() }
    private val background = Handler(worker.looper)
    private val alarms = service.getSystemService(AlarmManager::class.java)
    private val connectivity = service.getSystemService(ConnectivityManager::class.java)
    private val audio = service.getSystemService(AudioManager::class.java)
    private val sensors = service.getSystemService(SensorManager::class.java)

    private val due = HashMap<String, Pair<Step, LocalDateTime>>()
    private val shown = HashSet<String>() // Disparadores de texto que ya están en pantalla
    private var startedAt = 0L
    private var battery = -1
    private var shaking = false
    private var headsetOn = false

    @Volatile var currentApp = ""
        private set
    @Volatile var wifi = false
        private set

    private fun fire(type: String, data: Map<String, String> = emptyMap(), matches: (Step) -> Boolean = { true }) {
        for (macro in Store.macros) if (macro.enabled && macro.triggers.any { it.type == type && matches(it) }) service.runner.start(macro, data)
    }

    private fun uses(type: String) = Store.macros.any { m -> m.enabled && m.triggers.any { it.type == type } }

    // Los cambios de estado que Android comunica nada más empezar a escuchar no cuentan
    private val settled get() = SystemClock.elapsedRealtime() - startedAt > 3000

    fun start() {
        startedAt = SystemClock.elapsedRealtime()
        val filter = IntentFilter().apply {
            listOf(Intent.ACTION_SCREEN_ON, Intent.ACTION_SCREEN_OFF, Intent.ACTION_USER_PRESENT, Intent.ACTION_POWER_CONNECTED,
                Intent.ACTION_POWER_DISCONNECTED, Intent.ACTION_BATTERY_CHANGED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED).forEach { addAction(it) }
        }
        service.registerReceiver(receiver, filter)
        connectivity.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), network, main)
        headsetOn = headset()
        audio.registerAudioDeviceCallback(devices, main)
        Store.listeners += storeChanged
        update()

        // Android reinicia el servicio en otras ocasiones: sólo cuenta si el móvil se ha encendido de nuevo
        val prefs = service.getSharedPreferences("estado", Context.MODE_PRIVATE)
        val boot = Settings.Global.getInt(service.contentResolver, Settings.Global.BOOT_COUNT, 0)
        val before = prefs.getInt("boot", -1)
        prefs.edit().putInt("boot", boot).apply()
        if (before != -1 && before != boot) fire("t_boot")
    }

    fun stop() {
        Store.listeners -= storeChanged
        service.unregisterReceiver(receiver)
        connectivity.unregisterNetworkCallback(network)
        audio.unregisterAudioDeviceCallback(devices)
        sensors.unregisterListener(shake)
        alarms.cancel(alarmIntent())
        main.removeCallbacksAndMessages(null)
        worker.quit()
    }

    private val storeChanged: () -> Unit = { main.removeCallbacks(updater); main.post(updater) }
    private val updater = Runnable { update() }

    private fun update() {
        schedule()
        val wanted = uses("t_shake")
        if (wanted && !shaking) sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sensors.registerListener(shake, it, SensorManager.SENSOR_DELAY_UI) }
        if (!wanted && shaking) sensors.unregisterListener(shake)
        shaking = wanted
    }

    // ---------- Hora ----------

    private fun schedule() {
        val now = LocalDateTime.now()
        val current = HashSet<String>()
        for (macro in Store.macros) if (macro.enabled) for (trigger in macro.triggers) {
            val key = macro.id + trigger.toJson()
            val next = due[key]?.second ?: Schedule.next(trigger, now) ?: continue
            current += key
            due[key] = trigger to next
        }
        due.keys.retainAll(current)
        val first = due.values.minOfOrNull { it.second }
        if (first == null) return alarms.cancel(alarmIntent())
        val at = first.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        if (Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, alarmIntent())
        else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, alarmIntent())
    }

    private fun alarmIntent() = PendingIntent.getBroadcast(service, 1, Intent(service, AlarmReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    fun onAlarm() {
        val now = LocalDateTime.now()
        val ready = due.filterValues { !it.second.isAfter(now) }.keys.toSet()
        for (macro: Macro in Store.macros) if (macro.enabled && macro.triggers.any { macro.id + it.toJson() in ready }) service.runner.start(macro)
        due.keys.removeAll(ready)
        schedule()
    }

    // ---------- Pantalla ----------

    fun onEvent(event: AccessibilityEvent) {
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            main.removeCallbacks(appCheck)
            main.postDelayed(appCheck, 120)
        }
        if (uses("t_text") && !background.hasCallbacks(textCheck)) background.postDelayed(textCheck, 400)
    }

    private val appCheck = Runnable {
        val app = service.screen.appWindow()?.root?.packageName?.toString() ?: return@Runnable
        if (app == currentApp) return@Runnable
        val before = currentApp
        currentApp = app
        if (before.isNotEmpty()) fire("t_app") { it.text("event") == "close" && it.text("app") in setOf("", before) }
        fire("t_app") { it.text("event") == "open" && it.text("app") in setOf("", app) }
    }

    private val textCheck = Runnable {
        val app = service.screen.appWindow()?.root?.packageName?.toString()
        if (app == null || app == service.packageName) return@Runnable // El editor muestra los textos buscados
        for (macro in Store.macros) if (macro.enabled) for (trigger in macro.triggers) {
            if (trigger.type != "t_text") continue
            val wanted = trigger.text("app")
            val key = macro.id + trigger.toJson()
            val visible = (wanted.isEmpty() || wanted == app) && service.texts.find(trigger.text("text"), false, false) != null
            if (!visible) shown -= key else if (shown.add(key)) main.post { service.runner.start(macro) }
        }
    }

    // ---------- Botones de volumen ----------

    private var lastPress = 0L
    private var lastKey = 0

    fun onKey(event: KeyEvent) {
        val key = when (event.keyCode) { KeyEvent.KEYCODE_VOLUME_UP -> "up"; KeyEvent.KEYCODE_VOLUME_DOWN -> "down"; else -> return }
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            main.postDelayed({ press(key, "long") }, key, 700)
            if (lastKey == event.keyCode && event.eventTime - lastPress < 400) { press(key, "double"); lastPress = 0 } else lastPress = event.eventTime
            lastKey = event.keyCode
        } else if (event.action == KeyEvent.ACTION_UP) main.removeCallbacksAndMessages(key)
    }

    private fun press(key: String, press: String) = fire("t_volume") { it.text("key") == key && it.text("press") == press }

    // ---------- Sistema ----------

    fun onNotification(app: String, title: String, text: String) {
        val data = mapOf("notif_app" to app, "notif_titulo" to title, "notif_texto" to text)
        main.post {
            fire("t_notification", data) {
                it.text("app") in setOf("", app) && (title + "\n" + text).contains(it.text("contains"), ignoreCase = true)
            }
        }
    }

    private fun event(type: String, name: String) = fire(type) { it.text("event") == name }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_ON -> event("t_screen", "on")
                Intent.ACTION_SCREEN_OFF -> event("t_screen", "off")
                Intent.ACTION_USER_PRESENT -> event("t_screen", "unlock")
                Intent.ACTION_POWER_CONNECTED -> event("t_power", "on")
                Intent.ACTION_POWER_DISCONNECTED -> event("t_power", "off")
                Intent.ACTION_BATTERY_CHANGED -> {
                    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 / intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
                    val before = battery
                    battery = level
                    if (before != -1 && before != level) fire("t_battery") {
                        val limit = it.int("level")
                        if (it.text("event") == "below") before >= limit && level < limit else before <= limit && level > limit
                    }
                }
                Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> { due.values.removeAll { it.first.type == "t_time" }; schedule() }
            }
        }
    }

    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { if (!wifi) { wifi = true; if (settled) event("t_wifi", "on") } }
        override fun onLost(network: Network) { if (wifi) { wifi = false; if (settled) event("t_wifi", "off") } }
    }

    fun headset(): Boolean = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
        it.type in setOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET)
    }

    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>?) = changed()
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>?) = changed()
        private fun changed() {
            val now = headset()
            if (now != headsetOn) { headsetOn = now; event("t_headset", if (now) "on" else "off") }
        }
    }

    private val shake = object : SensorEventListener {
        private var count = 0
        private var last = 0L
        private var fired = 0L
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        override fun onSensorChanged(event: SensorEvent) {
            val (x, y, z) = event.values
            if (sqrt(x * x + y * y + z * z) < 2.2f * SensorManager.GRAVITY_EARTH) return
            val now = SystemClock.elapsedRealtime()
            count = if (now - last < 500) count + 1 else 1
            last = now
            if (count >= 4 && now - fired > 2000) { fired = now; count = 0; fire("t_shake") }
        }
    }
}
