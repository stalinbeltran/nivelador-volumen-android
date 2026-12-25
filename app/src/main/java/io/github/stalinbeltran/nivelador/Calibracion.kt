package io.github.stalinbeltran.nivelador

import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.SystemClock
import java.util.Locale
import java.util.Random
import kotlin.math.pow

/**
 * Calibración (v0.1.2): ¿el Visualizer mide la señal ANTES o DESPUÉS del volumen
 * del sistema?
 *
 * Con música real no se puede saber, porque el pasaje cambia a la vez que el
 * volumen (diagnóstico del 2026-12-06). Aquí la señal es CONSTANTE: la app
 * reproduce su propio ruido a -24 dBFS y recorre ella misma los pasos de volumen.
 * Si lo medido baja lo mismo que la curva del sistema, mide DESPUÉS; si no se
 * mueve, mide ANTES.
 *
 * Seguridad: sólo recorre pasos IGUALES O MÁS BAJOS que el actual (nunca sube el
 * volumen por encima de lo que el usuario tenía) y lo restaura siempre al acabar,
 * se cancele o no.
 *
 * Y si el proceso muere a mitad (lo matan, se cuelga), el volumen original queda
 * apuntado en disco y se restaura al abrir la app otra vez (restaurarPendiente).
 *
 * Avanza con las muestras que le pasa MainActivity cada ~150 ms: no tiene reloj
 * propio, así que no puede seguir corriendo si la medida se para.
 */
class Calibracion(private val audio: AudioManager, private val prefs: SharedPreferences) {

    companion object {
        const val RUIDO_DBFS = -24.0
        private const val FONDO_MS = 1200L    // antes de sonar: ¿qué mide el silencio?
        private const val ASENTAR_MS = 600L   // tras cambiar de paso, se descarta
        private const val MEDIR_MS = 1200L    // lo que se promedia en cada paso
        private const val PASOS_MAX = 7
        private const val S = AudioManager.STREAM_MUSIC
        private const val FONDO_MAX_DB = -80.0 // si el "silencio" mide más, suena otra cosa
        private const val CLAVE = "calibracion_paso_original"
        private const val PUNTOS_MIN = 4
        private const val RANGO_MIN_DB = 6.0
        private const val R2_MIN = 0.9
        const val PASO_MIN_INICIO = 8
        const val ULTIMA = "ultima_calibracion" // el resultado, para el json de depuración

        /** f de una salida, si se calibró: lo que usa el nivelador para compensar. */
        fun fGuardado(prefs: SharedPreferences, tipo: Int): Double? =
            if (prefs.contains("f_$tipo")) prefs.getFloat("f_$tipo", 1f).toDouble() else null

        fun nombreSalida(tipo: Int) = when (tipo) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "altavoz"
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET -> "auricular cable"
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "bluetooth"
            AudioDeviceInfo.TYPE_USB_HEADSET -> "auricular USB"
            else -> "tipo $tipo"
        }
    }

    private class Punto(val paso: Int) {
        var n = 0; var sumaRms = 0.0
        var nOnda = 0; var sumaOnda = 0.0
        val rms get() = if (n > 0) sumaRms / n else Double.NaN
        val onda get() = if (nOnda > 0) sumaOnda / nOnda else Double.NaN
    }

    private var track: AudioTrack? = null
    private var pasoOriginal = -1
    private var pasos = listOf<Int>()
    private var indice = -1               // -1 = midiendo el fondo
    private var desde = 0L
    private val fondo = Punto(-1)
    private val puntos = mutableListOf<Punto>()
    private var dispositivo = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER

    var activa = false
        private set
    var resultado = "no hecha (botón «Calibrar»)"
        private set
    private var finMs = 0L

    /** Activa, o acaba de terminar: unos tics después aún puede sonar el ruido. */
    fun ocupada(): Boolean = activa || SystemClock.uptimeMillis() - finMs < 1500

    /** Si una calibración anterior murió sin restaurar, restaura. Devuelve qué hizo. */
    fun restaurarPendiente(): String? {
        val paso = prefs.getInt(CLAVE, -1)
        if (paso < 0) return null
        val ok = fijarVolumen(paso)
        prefs.edit().remove(CLAVE).apply()
        return if (ok) "La calibración anterior se cortó: volumen restaurado a $paso"
        else "La calibración anterior se cortó y NO pude restaurar el volumen a $paso"
    }

    private fun fijarVolumen(paso: Int): Boolean = try {
        Observador.propio(paso)
        audio.setStreamVolume(S, paso, 0); true
    } catch (_: Throwable) { false }

    /** Devuelve null si arrancó, o el motivo por el que se niega. */
    fun iniciar(): String? {
        if (activa) return "ya está calibrando"
        if (audio.isMusicActive) return "pausa la música antes: la calibración necesita silencio"
        val actual = audio.getStreamVolume(S)
        // Hasta v0.4.7 el mensaje decía «8 o más» y el código dejaba desde 4: con el paso 4
        // el ruido sale a −24 + (−38) ≈ −62 dB y en los pasos siguientes a −74…−84, o sea
        // que la calibración corría SIN que se oyera nada (2026-12-17).
        if (actual < PASO_MIN_INICIO) return "sube el volumen a $PASO_MIN_INICIO o más: la calibración sólo BAJA desde el paso actual (ahora $actual) y con menos no se oye"
        pasoOriginal = actual
        prefs.edit().putInt(CLAVE, actual).commit() // en disco ANTES de tocar nada
        val minimo = maxOf(1, audio.getStreamMinVolume(S), actual - (PASOS_MAX - 1))
        pasos = (actual downTo minimo).toList()
        dispositivoSupuesto = false
        dispositivo = dispositivoActivo()
        puntos.clear()
        fondo.n = 0; fondo.sumaRms = 0.0; fondo.nOnda = 0; fondo.sumaOnda = 0.0
        indice = -1
        desde = SystemClock.uptimeMillis()
        activa = true
        resultado = "en curso…"
        return null
    }

    fun estado(): String = when {
        !activa -> ""
        indice < 0 -> "Calibrando: midiendo el silencio…"
        else -> String.format(Locale.ROOT, "Calibrando: paso %d (%d/%d) · ruido a %d dBFS → sale a ≈ %.0f dB · %s",
            pasos[indice], indice + 1, pasos.size, RUIDO_DBFS.toInt(), RUIDO_DBFS + volDb(pasos[indice]), reproductor())
    }

    /** Una medida del Visualizer. Hace avanzar la calibración. */
    fun muestra(rmsDb: Double, ondaDb: Double?) {
        if (!activa) return
        val ahora = SystemClock.uptimeMillis()
        val t = ahora - desde
        // Sólo tras asentar: setStreamVolume puede tardar en reflejarse.
        if (indice >= 0 && t >= ASENTAR_MS && audio.getStreamVolume(S) != pasos[indice]) {
            cancelar("alguien cambió el volumen a mano durante la calibración")
            return
        }
        if (indice < 0 && t >= FONDO_MS && fondo.n > 0 && fondo.rms > FONDO_MAX_DB) {
            cancelar(String.format(Locale.ROOT, "suena otra cosa (el silencio mide %.1f dBFS): pausa todo el audio", fondo.rms))
            return
        }
        val p = if (indice < 0) fondo else puntos[indice]
        val asentar = if (indice < 0) 0L else ASENTAR_MS
        val dura = if (indice < 0) FONDO_MS else ASENTAR_MS + MEDIR_MS
        if (t >= asentar && t < dura) {
            p.n++; p.sumaRms += rmsDb
            if (ondaDb != null && ondaDb.isFinite()) { p.nOnda++; p.sumaOnda += ondaDb }
        }
        if (t >= dura) siguiente(ahora)
    }

    private fun siguiente(ahora: Long) {
        indice++
        if (indice == 0) {
            val error = arrancarRuido()
            if (error != null) { cancelar(error); return }
        }
        if (indice == 1) notaReproductor = reproductor() // ya lleva un paso sonando
        if (indice >= pasos.size) { terminar(); return }
        if (!fijarVolumen(pasos[indice])) { cancelar("el sistema no dejó cambiar el volumen (¿No molestar?)"); return }
        puntos.add(Punto(pasos[indice]))
        desde = ahora
    }

    fun cancelar(motivo: String) {
        if (!activa) return
        parar()
        resultado = "❌ cancelada: $motivo (volumen restaurado a $pasoOriginal)"
        guardarResultado()
    }

    private fun guardarResultado() = prefs.edit()
        .putString(ULTIMA, java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(java.util.Date()) + " · " + resultado).apply()

    /** ¿Está sonando de verdad el ruido? Estado del AudioTrack y a dónde lo manda Android. */
    private fun reproductor(): String {
        val t = track ?: return "sin reproductor"
        return try {
            val estado = when (t.playState) { AudioTrack.PLAYSTATE_PLAYING -> "sonando"; AudioTrack.PLAYSTATE_PAUSED -> "en pausa"; else -> "PARADO" }
            val dev = t.routedDevice?.let { nombreDispositivo(it.type) } ?: "salida desconocida"
            "$estado por $dev · cabeza ${t.playbackHeadPosition}"
        } catch (e: Throwable) { "reproductor: ${e.message}" }
    }
    private var notaReproductor = ""

    // Nunca lanza: es el camino de salida, y si fallara dejaría el volumen bajado.
    private fun parar() {
        activa = false
        finMs = SystemClock.uptimeMillis()
        try { track?.stop() } catch (_: Throwable) {}
        try { track?.release() } catch (_: Throwable) {}
        track = null
        if (pasoOriginal >= 0 && fijarVolumen(pasoOriginal)) prefs.edit().remove(CLAVE).apply()
    }

    private fun arrancarRuido(): String? = try {
        val n = 48000 // 1 s en bucle
        val amp = 10.0.pow(RUIDO_DBFS / 20.0)
        val rnd = Random(1)
        val pcm = ShortArray(n) { (rnd.nextGaussian() * amp * 32767).toInt().coerceIn(-32768, 32767).toShort() }
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(48000)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(n * 2)
            .build()
        t.write(pcm, 0, n)
        t.setLoopPoints(0, n, -1)
        t.play()
        track = t
        null
    } catch (e: Throwable) {
        "no pude reproducir el ruido: ${e.javaClass.simpleName}: ${e.message}"
    }

    private fun dispositivoActivo(): Int {
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
                audio.getAudioDevicesForAttributes(attrs).firstOrNull()?.let { return it.type }
            } catch (_: Throwable) {}
        }
        dispositivoSupuesto = true
        return AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
    }
    private var dispositivoSupuesto = false

    private fun nombreDispositivo(tipo: Int) = nombreSalida(tipo)

    private fun volDb(paso: Int): Double = try {
        audio.getStreamVolumeDb(S, paso, dispositivo).toDouble()
    } catch (_: Throwable) { Double.NaN }

    /** Recta medido = a + b·volDb (mínimos cuadrados): pendiente b y R². */
    private fun recta(xy: List<Pair<Double, Double>>): Pair<Double, Double> {
        val mx = xy.sumOf { it.first } / xy.size
        val my = xy.sumOf { it.second } / xy.size
        val sxx = xy.sumOf { (it.first - mx) * (it.first - mx) }
        val syy = xy.sumOf { (it.second - my) * (it.second - my) }
        val sxy = xy.sumOf { (it.first - mx) * (it.second - my) }
        val b = sxy / sxx
        val r2 = if (syy < 1e-9) 1.0 else (sxy * sxy) / (sxx * syy)
        return b to r2
    }

    private fun veredicto(xy: List<Pair<Double, Double>>, que: String): String {
        if (xy.size < PUNTOS_MIN) return "❓ $que: sólo ${xy.size} paso(s) por encima del suelo; hacen falta $PUNTOS_MIN"
        val rango = xy.maxOf { it.first } - xy.minOf { it.first }
        if (rango < RANGO_MIN_DB) return String.format(Locale.ROOT, "❓ %s: los pasos medidos sólo cubren %.1f dB; hacen falta %.0f (sube el volumen antes)", que, rango, RANGO_MIN_DB)
        val (b, r2) = recta(xy)
        val dato = String.format(Locale.ROOT, "pendiente %.2f, R² %.2f, %d pasos", b, r2, xy.size)
        return when {
            b > 0.7 -> "📉 $que mide DESPUÉS del volumen ($dato)"
            b < 0.3 -> "➖ $que mide ANTES del volumen ($dato)"
            else -> "⚠ $que: MIXTO ($dato)"
        }
    }

    private fun terminar() {
        parar()
        val sb = StringBuilder()
        sb.append("salida: ${nombreDispositivo(dispositivo)}${if (dispositivoSupuesto) " (SUPUESTA: Android < 13 no lo dice)" else ""} · ruido ${RUIDO_DBFS.toInt()} dBFS · pasos ${pasos.first()}→${pasos.last()} · restaurado a $pasoOriginal\n")
        sb.append(String.format(Locale.ROOT, "  silencio antes de sonar: RMS %.1f dBFS (n=%d)\n", fondo.rms, fondo.n))
        sb.append(String.format(Locale.ROOT, "  el ruido salió a ≈ %.0f dB en el paso %d y ≈ %.0f dB en el %d · reproductor: %s\n",
            RUIDO_DBFS + volDb(pasos.first()), pasos.first(), RUIDO_DBFS + volDb(pasos.last()), pasos.last(), notaReproductor))
        sb.append("  paso · dB sistema · RMS medido · onda · medido−(ruido+dB sistema)\n")
        val xyRms = mutableListOf<Pair<Double, Double>>()
        val xyOnda = mutableListOf<Pair<Double, Double>>()
        for (p in puntos) {
            val v = volDb(p.paso)
            val desv = p.rms - (RUIDO_DBFS + v)
            sb.append(String.format(Locale.ROOT, "  %2d · %6.1f · %6.1f · %6.1f · %+.1f  (n=%d)\n", p.paso, v, p.rms, p.onda, desv, p.n))
            if (v.isFinite() && p.rms.isFinite() && p.rms > -90) xyRms.add(v to p.rms)
            if (v.isFinite() && p.onda.isFinite() && p.onda > -90) xyOnda.add(v to p.onda)
        }
        sb.append("  ").append(veredicto(xyRms, "RMS (getMeasurementPeakRms)")).append('\n')
        sb.append("  ").append(veredicto(xyOnda, "forma de onda")).append('\n')
        sb.append("  (los pasos con lectura ≤ -90 dBFS no entran en la recta: están en el suelo del medidor)\n")
        // Si la medida es clara, el nivelador la usa para esta salida (f = pendiente).
        if (xyRms.size >= PUNTOS_MIN && xyRms.maxOf { it.first } - xyRms.minOf { it.first } >= RANGO_MIN_DB) {
            val (b, r2) = recta(xyRms)
            if (r2 >= R2_MIN && !dispositivoSupuesto) {
                val f = b.coerceIn(0.0, 1.0)
                // Lo detectado solo (NiveladorService, "fauto_<tipo>_<producto>") gana a la
                // calibración; una calibración nueva lo borra para ese tipo, o no se usaría.
                val e = prefs.edit().putFloat("f_$dispositivo", f.toFloat())
                prefs.all.keys.filter { it.startsWith("fauto_${dispositivo}_") }.forEach { e.remove(it) }
                e.apply()
                sb.append(String.format(Locale.ROOT, "  ✅ guardado para el nivelador: f = %.2f en %s\n", f, nombreDispositivo(dispositivo)))
            } else {
                sb.append("  ⚠ NO guardado para el nivelador: medida poco clara (R² < $R2_MIN) o salida supuesta\n")
            }
        }
        resultado = sb.toString().trimEnd()
        guardarResultado()
    }
}
