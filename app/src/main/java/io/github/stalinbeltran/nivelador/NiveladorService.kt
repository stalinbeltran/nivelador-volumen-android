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
        const val OLVIDAR_MODELO = "olvidar_modelo"
        // v0.5: la sesión de depuración en línea (micrófono + marcas del usuario)
        const val DEPURAR_ON = "depurar_on"
        const val DEPURAR_OFF = "depurar_off"
        const val MARCA_ALTO = "marca_alto"
        const val MARCA_BAJO = "marca_bajo"
        const val MARCA_BIEN = "marca_bien"
        private const val CANAL = "nivelador"
        private const val NOTIF = 1
        private const val PERIODO_MS = 150L
        private const val SIN_MEDIDA_MS = 5000L
        private const val LATIDO_MS = 15 * 60_000L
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

        /** Prioridad de Android para la música cuando hay varias salidas conectadas: lo
         *  que se conecta (bluetooth, cable, USB) gana al altavoz. Se usa SÓLO cuando
         *  getAudioDevicesForAttributes no dice la ruta: medido el 2026-12-17, con unos
         *  CETW581 conectados devolvía [] y la app suponía el altavoz (curva y f ajenos). */
        private val PRIORIDAD_MEDIA = intArrayOf(
            26 /* TYPE_BLE_HEADSET */, 27 /* TYPE_BLE_SPEAKER */, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_HEARING_AID, AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET,
        )

        /** Salidas donde el medidor NO ve el volumen del sistema (lo aplica el auricular).
         *  Medido el 2026-12-17 en CETW581: bajó 9 dB y el medidor vio 1,4 dB. */
        private val BT_SIN_VOLUMEN = setOf(26, 27, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_HEARING_AID)

        fun deducirSalida(conectadas: List<AudioDeviceInfo>): AudioDeviceInfo? =
            PRIORIDAD_MEDIA.asSequence().mapNotNull { t -> conectadas.firstOrNull { it.type == t } }.firstOrNull()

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
    private var claveSalida = ""          // tipo|producto|id: otra salida aunque sea del mismo tipo
    private var claveF = ""               // donde se recuerda el f detectado de esta salida
    private var tabla = DoubleArray(0)
    private var ultimoTicMs = 0L
    private val ticsRecientes = ArrayDeque<Long>()
    private var tics = 0L
    private var desdeMs = 0L
    private var ultimoAjuste = ""
    private val horaCorta = java.text.SimpleDateFormat("HH:mm:ss", Locale.ROOT)
    private val prefs by lazy { getSharedPreferences("nivelador", MODE_PRIVATE) }
    private var ultimaSalidaMs = 0L
    private var ceroDesdeMs: Long? = null
    private var ultimaNotifMs = 0L
    private var textoNotif = ""
    private var pasoVisto = -1
    private var forzarSalida = false

    // Al conectar o quitar auriculares, Android cambia el paso de volumen: hay que saber
    // que cambió la salida ANTES de que Control lo tome por un cambio a mano.
    private val salidas = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(d: Array<out AudioDeviceInfo>?) { forzarSalida = true; observarSalida("SALIDA_CONECTADA", d) }
        override fun onAudioDevicesRemoved(d: Array<out AudioDeviceInfo>?) { forzarSalida = true; observarSalida("SALIDA_QUITADA", d) }
    }

    // ---- v0.4.10: el registro del objetivo. Sólo observa (ver RegistroObjetivo.kt) ----
    private val recorte = VentanaRecorte()
    private val avisoVolumen = Observador.AvisoDeVolumen { recorte.suceso(SystemClock.elapsedRealtime()) }
    private var escuchoSalidasMs = 0L        // al registrarse, Android avisa enseguida de todo lo ya conectado
    private var latidoMs = 0L
    private var ticAnteriorMs = 0L
    private var huecoMs = 0L                 // el mayor rato sin medir desde el último latido

    private fun observarSalida(que: String, d: Array<out AudioDeviceInfo>?) {
        val nuevas = d?.filter { !it.isSource }?.map { describir(it) } ?: emptyList()
        if (nuevas.isEmpty()) return
        val inicial = SystemClock.uptimeMillis() - escuchoSalidasMs < 1000
        if (!inicial) { Observador.salidaMs = SystemClock.uptimeMillis(); recorte.suceso(SystemClock.elapsedRealtime()) }
        Observador.anotar(this, que, mapOf("cuales" to nuevas, "ya_estaban" to inicial))
    }

    private fun observarObjetivo(origen: String, antes: Double, datos: Map<String, Any?> = emptyMap()) {
        recorte.suceso(SystemClock.elapsedRealtime())
        Observador.anotar(this, "OBJETIVO", mapOf("origen" to origen, "objetivo_antes" to antes, "objetivo" to control.objetivo) + datos)
    }

    /** En cada tic: el latido, y el recorte de la traza cuando toca. */
    private fun observarTic() {
        try {
            val ahora = SystemClock.elapsedRealtime() // cuenta también con el teléfono dormido, y no salta si cambia la hora
            if (ticAnteriorMs > 0) huecoMs = maxOf(huecoMs, ahora - ticAnteriorMs)
            ticAnteriorMs = ahora
            if (latidoMs == 0L) latidoMs = ahora
            if (ahora - latidoMs >= LATIDO_MS) {
                Observador.anotar(this, "LATIDO", mapOf("mayor_hueco_ms" to huecoMs))
                latidoMs = ahora; huecoMs = 0
            }
            guardarRecorte(false)
        } catch (_: Throwable) {}
    }

    private fun guardarRecorte(forzar: Boolean) {
        val ahora = SystemClock.elapsedRealtime()
        val desde = recorte.lista(ahora, forzar) ?: return
        RegistroObjetivo.de(filesDir).recorte(Traza.viva.desde(System.currentTimeMillis() - (ahora - desde)))
    }

    private val registro by lazy { Registro.de(filesDir) }

    private fun anotar(tipo: String, de: Int, a: Int, nivel: Double?, motivo: String) =
        registro.anotar(Ajuste(System.currentTimeMillis(), tipo, de, a, nivel, control.objetivo,
            Calibracion.nombreSalida(tipoSalida), motivo))

    private val control = Control(
        dbDePaso = { p -> tabla.getOrElse(p) { -96.0 } },
        onObjetivo = { db -> alcance.launch { RepoAjustes.objetivo(applicationContext, db) } },
        // f detectado solo: se recuerda para ESTA salida (tipo + producto), y gana a la
        // calibración por tipo hasta que se vuelva a calibrar (Calibracion lo borra).
        onModelo = { f -> if (claveF.isNotEmpty()) prefs.edit().putFloat(claveF, f.toFloat()).apply() },
    )

    /** Olvida el f detectado de la salida actual y vuelve a empezar (botón de «En vivo»). */
    private fun olvidarModelo() {
        if (claveF.isNotEmpty()) prefs.edit().remove(claveF).apply()
        claveSalida = ""
        forzarSalida = true
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        audio = getSystemService(AUDIO_SERVICE) as AudioManager
        // v0.4.9: el f=0 del altavoz se aprendió con el audio en unos auriculares bluetooth
        // que Android no reportaba (ver diagnosticos/2026-12-17-bluetooth-oculto). Se olvida
        // una vez; si el altavoz de verdad no lo ve, se vuelve a detectar en dos bajadas.
        if (!prefs.getBoolean("migr_049_fauto_altavoz", false)) {
            val e = prefs.edit()
            prefs.all.keys.filter { it.startsWith("fauto_${AudioDeviceInfo.TYPE_BUILTIN_SPEAKER}_") }.forEach { e.remove(it) }
            e.putBoolean("migr_049_fauto_altavoz", true).apply()
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CANAL, "Nivelador en marcha", NotificationManager.IMPORTANCE_LOW)
                .apply { setShowBadge(false) }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            SALIR -> { detener(); return START_NOT_STICKY }
            PAUSAR -> { pausado = true; control.reiniciar(); forzarSalida = true; Observador.anotar(this, "PAUSA") }
            REANUDAR -> { pausado = false; control.reiniciar(); forzarSalida = true; Observador.anotar(this, "REANUDA") }
            OLVIDAR_MODELO -> { olvidarModelo(); control.reiniciar() }
            MARCA_ALTO -> Depuracion.marcar(this, "ALTO")
            MARCA_BAJO -> Depuracion.marcar(this, "BAJO")
            MARCA_BIEN -> Depuracion.marcar(this, "BIEN")
            DEPURAR_OFF -> { Depuracion.parar(); primerPlano(false) }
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
                Observador.anotar(this, "NO_ARRANCO", mapOf("error" to Estado.vivo.value.error))
                stopSelf()
                return START_NOT_STICKY
            }
            if (!arrancarMedidor()) {
                Observador.anotar(this, "NO_ARRANCO", mapOf("error" to Estado.vivo.value.error))
                stopSelf(); return START_NOT_STICKY
            }
            enMarcha = true
            desdeMs = System.currentTimeMillis()
            escuchoSalidasMs = SystemClock.uptimeMillis()
            audio.registerAudioDeviceCallback(salidas, reloj)
            avisoVolumen.registrar(this)
            alcance.launch {
                var primera = true
                RepoAjustes.flujo(applicationContext).collect { a ->
                    val antes = control.objetivo
                    control.objetivo = a.objetivoDb
                    // Lo guardado llega al control: del deslizador, o un eco atrasado de un
                    // cambio anterior que pisa al nuevo. El eco normal (igual) no se anota.
                    if (primera) Observador.anotar(this@NiveladorService, "ARRANQUE", Observador.version(this@NiveladorService) +
                        mapOf("objetivo" to a.objetivoDb, "intensidad" to a.intensidad, "paso_max" to a.pasoMax))
                    else if (kotlin.math.abs(a.objetivoDb - antes) > 0.05) observarObjetivo("GUARDADO", antes)
                    primera = false
                    control.intensidad = a.intensidad
                    control.pasoMax = a.pasoMax
                }
            }
            reloj.post(tic)
        }
        // Después del arranque normal: el tipo micrófono sólo se puede pedir con la app
        // delante (Android 14), y DEPURAR_ON llega desde el botón de la pantalla.
        if (intent?.action == DEPURAR_ON && !Depuracion.activa.value) {
            val err = primerPlano(true) ?: Depuracion.arrancar(this)
            if (err != null && !Depuracion.activa.value) Depuracion.arrancar(this) // sin micrófono, pero con marcas
            if (err != null) Depuracion.estado.value = "⚠ sesión SIN micrófono: $err"
        }
        Estado.vivo.update { it.copy(corriendo = true, pausado = pausado, error = null) }
        actualizarNotif(forzar = true)
        return START_STICKY
    }

    /** Vuelve a ponerse en primer plano, con o sin el tipo micrófono. Devuelve el error, si lo hay. */
    private fun primerPlano(conMic: Boolean): String? = try {
        if (Build.VERSION.SDK_INT >= 30) {
            val tipo = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or
                (if (conMic) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
            startForeground(NOTIF, notificacion(textoNotif.ifEmpty { "Nivelador" }), tipo)
        } else startForeground(NOTIF, notificacion(textoNotif.ifEmpty { "Nivelador" })) // startForegroundService lo exige
        null
    } catch (e: Throwable) {
        Log.e(TAG, "startForeground con micrófono=$conMic falló", e)
        if (conMic) try {
            startForeground(NOTIF, notificacion(textoNotif.ifEmpty { "Nivelador" }), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } catch (_: Throwable) {}
        "Android no dejó usar el micrófono en segundo plano: ${e.message}"
    }

    /** Un Visualizer(0) listo para medir. Lanza si Android no lo deja. */
    private fun crearVisualizer(): Visualizer {
        var v: Visualizer? = null
        try {
            v = Visualizer(0)
            v.enabled = false
            v.captureSize = Visualizer.getCaptureSizeRange()[1]
            v.measurementMode = Visualizer.MEASUREMENT_MODE_PEAK_RMS
            v.enabled = true
            return v
        } catch (e: Throwable) {
            // Si falló a medio configurar, el Visualizer ya existe: se libera aquí o queda
            // huérfano sobre la sesión 0 hasta que lo recoja el GC.
            try { v?.release() } catch (_: Throwable) {}
            throw e
        }
    }

    /** Suelta el Visualizer y crea otro: el nuevo es el último, y recupera el control. */
    private fun recrearMedidor(codigo: Int) {
        try { visualizer?.release() } catch (_: Throwable) {}
        visualizer = null
        val texto = try {
            visualizer = crearVisualizer()
            "el medidor fallaba (código $codigo: otra app o pantalla lo tenía): lo recreé y lo recupero"
        } catch (e: Throwable) {
            Log.e(TAG, "no pude recrear el Visualizer", e)
            "el medidor fallaba (código $codigo) y NO pude recrearlo: ${e.message}"
        }
        val p = audio.getStreamVolume(S)
        anotar("MEDIDOR", p, p, null, texto)
        eventoPendiente = "MEDIDOR"
        notaMedidor = texto
    }

    private var notaMedidor = ""
    private val recuperacion = Recuperacion()

    private fun arrancarMedidor(): Boolean {
        return try {
            visualizer = crearVisualizer()
            true
        } catch (e: Throwable) {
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

    private fun describir(d: AudioDeviceInfo) =
        "${Calibracion.nombreSalida(d.type)} · ${d.productName ?: "?"} · id ${d.id}"

    @SuppressLint("WrongConstant") // tipoCurva sólo toma valores de CON_CURVA
    private fun revisarSalida(ahora: Long, forzar: Boolean = false) {
        if (!forzar && ahora - ultimaSalidaMs < 2000 && tabla.isNotEmpty()) return
        ultimaSalidaMs = ahora
        var tipo = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        var elegida: AudioDeviceInfo? = null
        var rutas = listOf<String>()
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
                val l = audio.getAudioDevicesForAttributes(attrs)
                rutas = l.map { describir(it) }
                elegida = l.firstOrNull()
                elegida?.let { tipo = it.type }
            } catch (_: Throwable) {}
        }
        val dispositivos = try {
            audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
        } catch (_: Throwable) { emptyList() }
        val conectadas = dispositivos.map { describir(it) }
        // Android no dijo la ruta: no se supone el altavoz si hay algo conectado que gana.
        var deducida = false
        if (elegida == null) deducirSalida(dispositivos)?.let { elegida = it; tipo = it.type; deducida = true }
        val producto = elegida?.productName?.toString() ?: ""
        val clave = "$tipo|$producto|${elegida?.id ?: -1}"
        Estado.vivo.update { it.copy(rutasMedia = rutas, salidasConectadas = conectadas) }
        if (clave == claveSalida && tabla.isNotEmpty()) return
        val antes = if (claveSalida.isEmpty()) null else Estado.vivo.value.salidaDetalle
        claveSalida = clave
        tipoSalida = tipo
        val max = audio.getStreamMaxVolume(S)
        // Salida sin curva propia: se usa la del altavoz (la única medida, 2026-12-06)
        // en vez de inventar una; la calibración de esa salida corrige f si hace falta.
        val tipoCurva = if (tipo in CON_CURVA) tipo else AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        val altavoz = doubleArrayOf(-96.0, -60.0, -50.0, -41.0, -38.0, -33.0, -29.5, -25.5,
            -22.5, -19.0, -15.0, -11.6, -9.2, -6.5, -3.0, 0.0)
        val fuentes = sortedSetOf<String>()
        tabla = DoubleArray(max + 1) { p ->
            val db = try { audio.getStreamVolumeDb(S, p, tipoCurva).toDouble() } catch (_: Throwable) { Double.NaN }
            when {
                db.isFinite() -> db.also { fuentes += "Android (getStreamVolumeDb)" }
                p == 0 -> -96.0
                max == 15 -> altavoz[p].also { fuentes += "curva medida del Redmi (Android no la dio)" }
                else -> (-60.0 + 60.0 * p / max).also { fuentes += "LINEAL INVENTADA (Android no la dio)" }
            }
        }
        // f: cuánto del volumen ve el medidor en ESTA salida. Gana lo detectado solo para
        // este dispositivo; si no, la calibración del tipo; si no, 1 (el altavoz del Redmi).
        claveF = "fauto_${tipo}_$producto"
        val auto = if (prefs.contains(claveF)) prefs.getFloat(claveF, 1f).toDouble() else null
        val cal = Calibracion.fGuardado(prefs, tipo)
        val (f, fuente) = when {
            auto != null -> auto to "detectado solo en este dispositivo"
            cal != null -> cal to "calibrado (para todo «${Calibracion.nombreSalida(tipo)}»)"
            tipo in BT_SIN_VOLUMEN -> 0.0 to "supuesto: en bluetooth el medidor no ve el volumen (medido 2026-12-17)"
            else -> 1.0 to "supuesto, sin calibrar (lo medido en el altavoz)"
        }
        control.f = f
        control.reiniciar() // otra salida, otros niveles: no se mezclan
        val detalle = elegida?.let { describir(it) + if (deducida) " (DEDUCIDA: Android no dijo la ruta; es lo conectado que gana al altavoz)" else "" }
            ?: "altavoz (SUPUESTO: Android no dijo a dónde va el audio)"
        Estado.vivo.update {
            it.copy(salida = Calibracion.nombreSalida(tipo), f = f, fFuente = fuente, salidaDetalle = detalle,
                salidaSupuesta = elegida == null || deducida, tablaDb = tabla.toList(), tablaFuente = fuentes.joinToString(" + "),
                pasoMaxSistema = max)
        }
        val texto = String.format(Locale.ROOT, "%s → %s · f=%.2f (%s)", antes ?: "arranque", detalle, f, fuente)
        if (antes != null) {
            Observador.salidaMs = SystemClock.uptimeMillis()
            Observador.anotar(this, "SALIDA_ADOPTADA", mapOf("salida_antes" to antes, "salida" to detalle, "f" to f, "f_fuente" to fuente, "tabla_db" to tabla.toList()))
        }
        if (antes != null) anotar("SALIDA", audio.getStreamVolume(S), audio.getStreamVolume(S), null, texto)
        eventoPendiente = "SALIDA"
        Log.i(TAG, texto)
    }

    private var eventoPendiente: String? = null

    private fun medir() {
        val v = visualizer // null si no se pudo recrear: se sigue anotando, y se reintenta
        val ahora = SystemClock.uptimeMillis()
        val paso = audio.getStreamVolume(S)
        // Un paso que cambia puede ser una salida nueva: se mira antes de decidir nada.
        revisarSalida(ahora, forzar = forzarSalida || (pasoVisto >= 0 && paso != pasoVisto))
        forzarSalida = false
        val pasoPrevio = pasoVisto
        pasoVisto = paso
        // Para el registro: lo que el control sabía ANTES de decidir en este tic.
        val objetivoAntes = control.objetivo
        val nivelAntes = control.nivelActual
        val edadNivelS = if (control.nivelMedidoMs < 0) null else (ahora - control.nivelMedidoMs) / 1000.0
        if (pasoPrevio >= 0 && paso != pasoPrevio) {
            recorte.suceso(SystemClock.elapsedRealtime())
            Observador.anotar(this, "PASO_AJENO", mapOf("de" to pasoPrevio, "a" to paso, "nivel" to nivelAntes, "nivel_edad_s" to edadNivelS))
        }
        val musica = audio.isMusicActive
        val codigo = if (v == null) Visualizer.ERROR_NO_INIT
            else try { v.getMeasurementPeakRms(medida) } catch (_: Throwable) { Visualizer.ERROR }
        val leido = codigo == Visualizer.SUCCESS
        val medido = if (leido) medida.mRms / 100.0 else -96.0
        val ticMs = if (ultimoTicMs == 0L) PERIODO_MS else ahora - ultimoTicMs
        ultimoTicMs = ahora
        tics++
        ticsRecientes.addLast(ticMs)
        while (ticsRecientes.size > 66) ticsRecientes.removeFirst()
        var evento: String? = eventoPendiente
        eventoPendiente = null
        Depuracion.marcaPendiente?.let { evento = it; Depuracion.marcaPendiente = null }

        // ¿Mide de verdad? Con música sonando, un cero sostenido es que no.
        if (musica && medido <= -96.0) { if (ceroDesdeMs == null) ceroDesdeMs = ahora } else ceroDesdeMs = null
        val midiendo = leido && (ceroDesdeMs?.let { ahora - it < SIN_MEDIDA_MS } ?: true)
        val diagnostico = Medidor.diagnosticoLoTiene
        if (leido) notaMedidor = ""

        var motivo = "en pausa (A/B: sin nivelar)"
        var contenido: Double? = null
        var salida: Double? = null
        if (!leido) {
            // Sin medida no hay nada que decidir: un error NO es silencio (hasta v0.4.6 lo
            // era, y el nivelador se quedaba quieto con aspecto de activo).
            motivo = if (diagnostico) "⚠ la pantalla Diagnóstico tiene el medidor: ciérrala para nivelar"
                else "⚠ el medidor falla (código $codigo): no puedo nivelar"
            if (recuperacion.tic(ahora, false, diagnostico)) recrearMedidor(codigo)
        } else if (!pausado) {
            recuperacion.tic(ahora, true, diagnostico)
            val d = control.paso(ahora, medido, musica, paso)
            motivo = d.motivo; contenido = d.contenidoDb; salida = d.salidaDb
            if (control.objetivo != objetivoAntes || d.evento == Control.Evento.MANUAL) observarObjetivo(
                if (d.evento == Control.Evento.MANUAL) "PASO_AJENO" else d.evento.name, objetivoAntes,
                mapOf("a" to paso, "nivel" to nivelAntes, "nivel_edad_s" to edadNivelS, "medido" to medido, "musica" to musica, "motivo" to d.motivo))
            // MANUAL: sin "nivel" (lo de entonces es el objetivo nuevo, que ya va en su
            // columna). MODELO sin paso: se anota aquí; con paso, al aplicarlo.
            if (d.evento != Control.Evento.NINGUNO) evento = d.evento.name
            when (d.evento) {
                Control.Evento.MANUAL -> {
                    anotar("MANUAL", if (pasoPrevio >= 0) pasoPrevio else paso, paso, null, d.motivo)
                    ultimoAjuste = "✋ ${if (pasoPrevio >= 0) pasoPrevio else paso} → $paso a las ${horaCorta.format(java.util.Date())} (tú)"
                }
                Control.Evento.MODELO -> if (d.paso == null) anotar("MODELO", paso, paso, null, d.motivo)
                else -> {}
            }
            d.paso?.let { pedido ->
                try {
                    Observador.propio(pedido)
                    audio.setStreamVolume(S, pedido, 0)
                    pasoVisto = pedido
                    anotar(d.evento.name, paso, pedido, d.salidaDb, d.motivo) // sólo si se pidió de verdad
                    ultimoAjuste = "${if (pedido < paso) "↓" else "↑"} $paso → $pedido a las ${horaCorta.format(java.util.Date())} (${d.motivo})"
                } catch (e: Throwable) {
                    motivo = "el sistema no dejó cambiar el volumen: ${e.message}"
                    anotar("NO_APLICADO", paso, paso, d.salidaDb, motivo)
                    evento = "NO_APLICADO"
                }
                // ¿Se aplicó? (el aviso de volumen seguro con auriculares puede impedirlo).
                // Si no, Control no debe tomarlo después por un cambio a mano.
                reloj.postDelayed({
                    val real = audio.getStreamVolume(S)
                    if (enMarcha && real != pedido) {
                        recorte.suceso(SystemClock.elapsedRealtime())
                        Observador.anotar(this, "NO_APLICADO", mapOf("de" to pedido, "a" to real))
                        control.noAplicado(real)
                        pasoVisto = real
                        // Subiendo en auriculares, lo normal es el límite de volumen seguro de
                        // Android (medido 2026-12-13/17: «pedí 15 y el sistema dejó 11»). La app
                        // no puede saltárselo: sólo tú, aceptando su aviso.
                        val seguro = pedido > real && tipoSalida != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                        val texto = "pedí $pedido y el sistema dejó $real" +
                            if (seguro) " · límite de volumen seguro de Android: sube a mano con los botones y acepta su aviso" else ""
                        anotar("NO_APLICADO", pedido, real, null, texto)
                        ultimoAjuste = "⛔ $texto (${horaCorta.format(java.util.Date())})"
                        Log.w(TAG, "pedí el paso $pedido y quedó $real")
                    }
                }, 400)
            }
        }
        if (leido && !midiendo) motivo = "⚠ con música, el medidor lleva más de ${SIN_MEDIDA_MS / 1000} s sin señal · $motivo"
        val pasoAhora = audio.getStreamVolume(S)
        Traza.viva.anotar(Muestra(System.currentTimeMillis(), medido, contenido, salida, control.objetivo,
            control.bandaBaja, control.bandaAlta, pasoAhora, musica, control.f, Estado.vivo.value.salida,
            ticMs, evento, motivo, Depuracion.mic?.nivelDb))
        observarTic()
        val bajo = control.bajoDesde()
        Estado.vivo.update {
            it.copy(
                corriendo = true, pausado = pausado, medidoDb = medido, contenidoDb = contenido,
                salidaDb = salida, paso = pasoAhora, motivo = motivo, midiendo = midiendo,
                f = control.f, musicaActiva = musica, visualizerCodigo = codigo, ticMs = ticMs,
                ticMaxMs = ticsRecientes.maxOrNull() ?: ticMs, tics = tics, desdeMs = desdeMs,
                objetivoDb = control.objetivo, bandaBaja = control.bandaBaja, bandaAlta = control.bandaAlta,
                intensidad = control.intensidad, pasoMin = control.pasoMin, pasoMax = control.pasoMax,
                comprobando = control.comprobandoTexto(ahora), ultimaComprobacion = control.ultimaComprobacion,
                cambiosDeModelo = control.cambiosDeModelo, esperandoSubirMs = bajo?.let { b -> ahora - b },
                ultimoAjuste = ultimoAjuste, diagnosticoTieneMedidor = diagnostico,
                recuperacionesMedidor = recuperacion.intentos, notaMedidor = notaMedidor,
            )
        }
        actualizarNotif()
    }

    private fun actualizarNotif(forzar: Boolean = false) {
        val ahora = SystemClock.uptimeMillis()
        if (!forzar && ahora - ultimaNotifMs < 1000) return
        ultimaNotifMs = ahora
        val e = Estado.vivo.value
        val mic = if (Depuracion.activa.value) "🐞 " + (Depuracion.mic?.nivelDb?.let { String.format(Locale.ROOT, "mic %.0f · ", it) } ?: "sin mic · ") else ""
        val texto = mic + when {
            pausado -> "En pausa · paso ${e.paso}"
            e.diagnosticoTieneMedidor -> "⚠ Diagnóstico abierto: tiene el medidor y no nivelo. Ciérralo"
            !e.midiendo -> "⚠ el medidor no recibe señal · paso ${e.paso}"
            e.salidaDb != null -> String.format(Locale.ROOT, "Nivel %.0f dB · objetivo %.0f · paso %d · %s%s", e.salidaDb, control.objetivo, e.paso,
                e.salida, if (control.f < Control.F_VE) " (f=0)" else "")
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
        val b = Notification.Builder(this, CANAL)
            .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
            .setContentTitle("Nivelador")
            .setContentText(texto)
            .setContentIntent(abrir)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        // En depuración los tres botones son para el usuario: decir «alto», «bajo» y mandar.
        // Pausar y Salir siguen en la app.
        if (Depuracion.activa.value) {
            b.addAction(Notification.Action.Builder(null, "🔊 ALTO", PendingIntent.getService(this, 3, intent(this, MARCA_ALTO), flags)).build())
            b.addAction(Notification.Action.Builder(null, "🔉 BAJO", PendingIntent.getService(this, 4, intent(this, MARCA_BAJO), flags)).build())
            b.addAction(Notification.Action.Builder(null, "📤 Enviar",
                PendingIntent.getActivity(this, 5, Intent(this, EnviarActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), flags)).build())
        } else {
            b.addAction(Notification.Action.Builder(null, if (pausado) "Reanudar" else "Pausar", pPausa).build())
            b.addAction(Notification.Action.Builder(null, "Salir", pSalir).build())
        }
        return b.build()
    }

    /** Fin del registro: lo que quede a medias y la parada. Sin esta línea, a la app la mataron. */
    private fun observarParada(como: String) {
        if (!enMarcha) return
        try { guardarRecorte(true) } catch (_: Throwable) {}
        Observador.anotar(this, "PARADA", mapOf("como" to como, "objetivo" to control.objetivo))
        avisoVolumen.quitar(this)
    }

    private fun detener() {
        observarParada("salir")
        enMarcha = false
        Depuracion.parar()
        try { audio.unregisterAudioDeviceCallback(salidas) } catch (_: Throwable) {}
        reloj.removeCallbacksAndMessages(null)
        try { visualizer?.release() } catch (_: Throwable) {}
        visualizer = null
        Estado.vivo.update { Vivo() }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        observarParada("onDestroy")
        enMarcha = false
        Depuracion.parar()
        try { audio.unregisterAudioDeviceCallback(salidas) } catch (_: Throwable) {}
        reloj.removeCallbacksAndMessages(null)
        try { visualizer?.release() } catch (_: Throwable) {}
        alcance.cancel()
        Estado.vivo.update { it.copy(corriendo = false) }
        super.onDestroy()
    }
}
