package io.github.stalinbeltran.nivelador

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.Visualizer
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * El nivelador en marcha: mide la mezcla global con el Visualizer (sesión 0) cada
 * 150 ms, le pasa la medida a Control y aplica el paso que devuelva.
 *
 * Servicio en primer plano de tipo mediaPlayback con notificación persistente.
 * ⚠ En Android 15 este tipo NO puede arrancarse al encender el teléfono (decisión
 * del 2026-12-06: no hay arranque automático; se enciende desde la app o el atajo).
 *
 * No toma wakelock: con música sonando el sistema no se suspende, y sin música no
 * hay nada que nivelar.
 */
class NiveladorService : Service() {

    companion object {
        const val ARRANCAR = "arrancar"
        const val PAUSAR = "pausar"
        const val REANUDAR = "reanudar"
        const val SALIR = "salir"
        private const val CANAL = "nivelador"
        private const val NOTIF = 1
        private const val PERIODO_MS = 150L
        private const val SIN_MEDIDA_MS = 5000L
        private const val S = AudioManager.STREAM_MUSIC
        private const val TAG = "Nivelador"

        /** Salidas para las que getStreamVolumeDb da curva. Otra (p. ej. BLE) lanzaría. */
        private val CON_CURVA = setOf(
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY,
            AudioDeviceInfo.TYPE_DOCK, AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_LINE_DIGITAL,
        )

        fun intent(ctx: Context, accion: String) = Intent(ctx, NiveladorService::class.java).setAction(accion)

        /** Arranca en primer plano. Devuelve el error si Android no lo deja. */
        fun arrancar(ctx: Context): String? = try {
            ctx.startForegroundService(intent(ctx, ARRANCAR)); null
        } catch (e: Exception) {
            Log.e(TAG, "no pude arrancar el servicio", e)
            "${e.javaClass.simpleName}: ${e.message}"
        }
    }

    private lateinit var audio: AudioManager
    private val reloj = Handler(Looper.getMainLooper())
    private val alcance = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var visualizer: Visualizer? = null
    private val medida = Visualizer.MeasurementPeakRms()
    private var pausado = false
    private var enMarcha = false

    private var tipoSalida = -1
    private var tabla = DoubleArray(0)
    private var ultimaSalidaMs = 0L
    private var ceroDesdeMs: Long? = null
    private var ultimaNotifMs = 0L
    private var textoNotif = ""
    private var pasoVisto = -1
    private var forzarSalida = false

    // Al conectar o quitar auriculares, Android cambia el paso de volumen: hay que saber
    // que cambió la salida ANTES de que Control lo tome por un cambio a mano.
    private val salidas = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(d: Array<out AudioDeviceInfo>?) { forzarSalida = true }
        override fun onAudioDevicesRemoved(d: Array<out AudioDeviceInfo>?) { forzarSalida = true }
    }

    private val registro by lazy { Registro.de(filesDir) }

    private fun anotar(tipo: String, de: Int, a: Int, nivel: Double?, motivo: String) =
        registro.anotar(Ajuste(System.currentTimeMillis(), tipo, de, a, nivel, control.objetivo,
            Calibracion.nombreSalida(tipoSalida), motivo))

    private val control = Control(
        dbDePaso = { p -> tabla.getOrElse(p) { -96.0 } },
        onObjetivo = { db -> alcance.launch { RepoAjustes.objetivo(applicationContext, db) } },
    )

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        audio = getSystemService(AUDIO_SERVICE) as AudioManager
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CANAL, "Nivelador en marcha", NotificationManager.IMPORTANCE_LOW)
                .apply { setShowBadge(false) }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            SALIR -> { detener(); return START_NOT_STICKY }
            PAUSAR -> { pausado = true; control.reiniciar(); forzarSalida = true }
            REANUDAR -> { pausado = false; control.reiniciar(); forzarSalida = true }
        }
        if (!enMarcha) {
            try {
                if (Build.VERSION.SDK_INT >= 29) {
                    startForeground(NOTIF, notificacion("Arrancando…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
                } else {
                    startForeground(NOTIF, notificacion("Arrancando…"))
                }
            } catch (e: Exception) {
                Log.e(TAG, "startForeground falló", e)
                Estado.vivo.update { it.copy(corriendo = false, error = "Android no dejó arrancar: ${e.message}") }
                stopSelf()
                return START_NOT_STICKY
            }
            if (!arrancarMedidor()) { stopSelf(); return START_NOT_STICKY }
            enMarcha = true
            audio.registerAudioDeviceCallback(salidas, reloj)
            alcance.launch {
                RepoAjustes.flujo(applicationContext).collect { a ->
                    control.objetivo = a.objetivoDb
                    control.intensidad = a.intensidad
                    control.pasoMax = a.pasoMax
                }
            }
            reloj.post(tic)
        }
        Estado.vivo.update { it.copy(corriendo = true, pausado = pausado, error = null) }
        actualizarNotif(forzar = true)
        return START_STICKY
    }

    private fun arrancarMedidor(): Boolean {
        var v: Visualizer? = null
        return try {
            v = Visualizer(0)
            v.enabled = false
            v.captureSize = Visualizer.getCaptureSizeRange()[1]
            v.measurementMode = Visualizer.MEASUREMENT_MODE_PEAK_RMS
            v.enabled = true
            visualizer = v
            true
        } catch (e: Throwable) {
            // Si falló a medio configurar, el Visualizer ya existe: se libera aquí o queda
            // huérfano sobre la sesión 0 hasta que lo recoja el GC.
            try { v?.release() } catch (_: Throwable) {}
            Log.e(TAG, "Visualizer(0) falló", e)
            Estado.vivo.update {
                it.copy(corriendo = false, error = "no pude crear el medidor (¿permiso de micrófono?): ${e.message}")
            }
            false
        }
    }

    private val tic = object : Runnable {
        override fun run() {
            try { medir() } catch (e: Throwable) { Log.e(TAG, "error midiendo", e) }
            if (enMarcha) reloj.postDelayed(this, PERIODO_MS)
        }
    }

    @SuppressLint("WrongConstant") // tipoCurva sólo toma valores de CON_CURVA
    private fun revisarSalida(ahora: Long, forzar: Boolean = false) {
        if (!forzar && ahora - ultimaSalidaMs < 2000 && tabla.isNotEmpty()) return
        ultimaSalidaMs = ahora
        var tipo = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
                audio.getAudioDevicesForAttributes(attrs).firstOrNull()?.let { tipo = it.type }
            } catch (_: Throwable) {}
        }
        if (tipo == tipoSalida && tabla.isNotEmpty()) return
        tipoSalida = tipo
        val max = audio.getStreamMaxVolume(S)
        // Salida sin curva propia: se usa la del altavoz (la única medida, 2026-12-06)
        // en vez de inventar una; la calibración de esa salida corrige f si hace falta.
        val tipoCurva = if (tipo in CON_CURVA) tipo else AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        val altavoz = doubleArrayOf(-96.0, -60.0, -50.0, -41.0, -38.0, -33.0, -29.5, -25.5,
            -22.5, -19.0, -15.0, -11.6, -9.2, -6.5, -3.0, 0.0)
        tabla = DoubleArray(max + 1) { p ->
            val db = try { audio.getStreamVolumeDb(S, p, tipoCurva).toDouble() } catch (_: Throwable) { Double.NaN }
            when {
                db.isFinite() -> db
                p == 0 -> -96.0
                max == 15 -> altavoz[p]       // la curva medida del Redmi
                else -> -60.0 + 60.0 * p / max // último recurso: lineal en dB, y se dice en el diagnóstico
            }
        }
        // f: cuánto del volumen ve el medidor en ESTA salida. Lo mide la calibración;
        // sin calibrar se supone 1, que es lo medido en el altavoz del Redmi.
        control.f = Calibracion.fGuardado(getSharedPreferences("nivelador", MODE_PRIVATE), tipo) ?: 1.0
        control.reiniciar() // otra salida, otros niveles: no se mezclan
        Estado.vivo.update { it.copy(salida = Calibracion.nombreSalida(tipo), f = control.f) }
    }

    private fun medir() {
        val v = visualizer ?: return
        val ahora = SystemClock.uptimeMillis()
        val paso = audio.getStreamVolume(S)
        // Un paso que cambia puede ser una salida nueva: se mira antes de decidir nada.
        revisarSalida(ahora, forzar = forzarSalida || (pasoVisto >= 0 && paso != pasoVisto))
        forzarSalida = false
        val pasoPrevio = pasoVisto
        pasoVisto = paso
        val musica = audio.isMusicActive
        val medido = if (v.getMeasurementPeakRms(medida) == Visualizer.SUCCESS) medida.mRms / 100.0 else -96.0

        // ¿Mide de verdad? Con música sonando, un cero sostenido es que no.
        if (musica && medido <= -96.0) { if (ceroDesdeMs == null) ceroDesdeMs = ahora } else ceroDesdeMs = null
        val midiendo = ceroDesdeMs?.let { ahora - it < SIN_MEDIDA_MS } ?: true

        var motivo = "en pausa (A/B: sin nivelar)"
        var contenido: Double? = null
        var salida: Double? = null
        if (!pausado) {
            val d = control.paso(ahora, medido, musica, paso)
            motivo = d.motivo; contenido = d.contenidoDb; salida = d.salidaDb
            // MANUAL: sin "nivel" (lo de entonces es el objetivo nuevo, que ya va en su
            // columna). CIEGO sin paso: se anota aquí; con paso, al aplicarlo.
            when (d.evento) {
                Control.Evento.MANUAL -> anotar("MANUAL", if (pasoPrevio >= 0) pasoPrevio else paso, paso, null, d.motivo)
                Control.Evento.CIEGO -> if (d.paso == null) anotar("CIEGO", paso, paso, null, d.motivo)
                else -> {}
            }
            d.paso?.let { pedido ->
                try {
                    audio.setStreamVolume(S, pedido, 0)
                    pasoVisto = pedido
                    anotar(d.evento.name, paso, pedido, d.salidaDb, d.motivo) // sólo si se pidió de verdad
                } catch (e: Throwable) {
                    motivo = "el sistema no dejó cambiar el volumen: ${e.message}"
                    anotar("NO_APLICADO", paso, paso, d.salidaDb, motivo)
                }
                // ¿Se aplicó? (el aviso de volumen seguro con auriculares puede impedirlo).
                // Si no, Control no debe tomarlo después por un cambio a mano.
                reloj.postDelayed({
                    val real = audio.getStreamVolume(S)
                    if (enMarcha && real != pedido) {
                        control.noAplicado(real)
                        pasoVisto = real
                        anotar("NO_APLICADO", pedido, real, null, "pedí $pedido y el sistema dejó $real")
                        Log.w(TAG, "pedí el paso $pedido y quedó $real")
                    }
                }, 400)
            }
        }
        Estado.vivo.update {
            it.copy(
                corriendo = true, pausado = pausado, medidoDb = medido, contenidoDb = contenido,
                salidaDb = salida, paso = audio.getStreamVolume(S), motivo = motivo, midiendo = midiendo,
            )
        }
        actualizarNotif()
    }

    private fun actualizarNotif(forzar: Boolean = false) {
        val ahora = SystemClock.uptimeMillis()
        if (!forzar && ahora - ultimaNotifMs < 1000) return
        ultimaNotifMs = ahora
        val e = Estado.vivo.value
        val texto = when {
            pausado -> "En pausa · paso ${e.paso}"
            control.ciego -> "⚠ No ve el volumen en esta salida: calibra (Diagnóstico)"
            !e.midiendo -> "⚠ el medidor no recibe señal · paso ${e.paso}"
            e.salidaDb != null -> String.format(Locale.ROOT, "Nivel %.0f dB · objetivo %.0f · paso %d", e.salidaDb, control.objetivo, e.paso)
            else -> "Esperando música · paso ${e.paso}"
        }
        if (!forzar && texto == textoNotif) return
        textoNotif = texto
        getSystemService(NotificationManager::class.java).notify(NOTIF, notificacion(texto))
    }

    private fun notificacion(texto: String): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val abrir = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flags)
        val pausa = if (pausado) REANUDAR else PAUSAR
        val pPausa = PendingIntent.getService(this, 1, intent(this, pausa), flags)
        val pSalir = PendingIntent.getService(this, 2, intent(this, SALIR), flags)
        return Notification.Builder(this, CANAL)
            .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
            .setContentTitle("Nivelador")
            .setContentText(texto)
            .setContentIntent(abrir)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, if (pausado) "Reanudar" else "Pausar", pPausa).build())
            .addAction(Notification.Action.Builder(null, "Salir", pSalir).build())
            .build()
    }

    private fun detener() {
        enMarcha = false
        try { audio.unregisterAudioDeviceCallback(salidas) } catch (_: Throwable) {}
        reloj.removeCallbacksAndMessages(null)
        try { visualizer?.release() } catch (_: Throwable) {}
        visualizer = null
        Estado.vivo.update { Vivo() }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        enMarcha = false
        try { audio.unregisterAudioDeviceCallback(salidas) } catch (_: Throwable) {}
        reloj.removeCallbacksAndMessages(null)
        try { visualizer?.release() } catch (_: Throwable) {}
        alcance.cancel()
        Estado.vivo.update { it.copy(corriendo = false) }
        super.onDestroy()
    }
}
