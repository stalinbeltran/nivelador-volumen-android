package io.github.stalinbeltran.nivelador

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.Visualizer
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * PRUEBA, no es el nivelador. Contesta, en ESTE teléfono, las preguntas de las
 * que depende la app entera:
 *
 *  1. ¿El Visualizer sobre la sesión 0 (la mezcla global) ve el audio, o da ceros?
 *  2. ¿Lo sigue viendo con la app en segundo plano? (el nivelador vive ahí)
 *     Contestada el 2026-12-06 (sí). Desde v0.4.7 esta pantalla suelta el medidor al
 *     salir de ella, así que «segundo plano» ya casi no acumula muestras.
 *  3. ¿Mide la señal ANTES o DESPUÉS del volumen del sistema? (tabla por paso)
 *  4. ¿Cuántos pasos tiene el volumen de música y cuántos dB es cada uno?
 *  5. ¿La app puede mover el volumen del sistema?
 *  6. (v0.1.2) La 3 con señal CONSTANTE: ver Calibracion.kt.
 *
 * Todo sale en un texto de diagnóstico que se copia o se comparte.
 */
class DiagnosticoActivity : Activity() {

    private val periodoMs = 150L
    private val pisoDb = -70.0 // por debajo, se cuenta como silencio y no entra en la tabla por paso

    private lateinit var audio: AudioManager
    private lateinit var cal: Calibracion
    private val reloj = Handler(Looper.getMainLooper())
    private var visualizer: Visualizer? = null
    private var errorVisualizer: String? = null
    private var onda = ByteArray(0)
    private val medida = Visualizer.MeasurementPeakRms()
    private var enPrimerPlano = true
    private var pruebaVolumen = "no hecha (botón «Probar control de volumen»)"
    private val inicio = System.currentTimeMillis()
    private var tics = 0
    // getprop lanza un proceso: se lee UNA vez, no en cada medida.
    private val miui by lazy { getprop("ro.miui.ui.version.name") }
    private val hyperos by lazy { getprop("ro.mi.os.version.name") }

    private class Tramo {
        var muestras = 0
        var conMusica = 0
        var ceroRmsConMusica = 0   // getMeasurementPeakRms en el suelo (-96 dB) con música sonando
        var ceroOndaConMusica = 0  // forma de onda plana con música sonando
        var sumaRmsDb = 0.0
        var nRms = 0
        var minRmsDb = 0.0
        var maxRmsDb = -96.0
    }

    private val primerPlano = Tramo()
    private val segundoPlano = Tramo()

    private class PorPaso {
        var n = 0
        var sumaRmsDb = 0.0
        var sumaOndaDb = 0.0
        var nOnda = 0
    }

    private val porPaso = sortedMapOf<Int, PorPaso>()

    private lateinit var vNivel: TextView
    private lateinit var vBarra: ProgressBar
    private lateinit var vVeredicto: TextView
    private lateinit var vDiag: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        audio = getSystemService(AUDIO_SERVICE) as AudioManager
        cal = Calibracion(audio, getSharedPreferences("nivelador", MODE_PRIVATE))
        cal.restaurarPendiente()?.let { Toast.makeText(this, it, Toast.LENGTH_LONG).show() }
        construirPantalla()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
        }
        reloj.post(tic)
    }

    // El medidor lo lee sólo el último que lo pidió (Medidor.kt): mientras esta pantalla
    // tiene el suyo, el nivelador no mide. Así que se toma al VERLA y se suelta al SALIR
    // de ella, salvo con una calibración en marcha (se suelta en cuanto acaba). Hasta
    // v0.4.6 lo soltaba sólo al destruirse: el 2026-12-13 estuvo 3 h en segundo plano
    // y el nivelador, encendido, no midió nada en todo ese rato.
    private var detenida = false

    override fun onStart() {
        super.onStart()
        detenida = false
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) arrancarVisualizer()
    }

    override fun onStop() {
        detenida = true
        if (!cal.ocupada()) soltarVisualizer()
        super.onStop()
    }

    private fun soltarVisualizer() {
        try { visualizer?.release() } catch (_: Throwable) {}
        visualizer = null
        Medidor.diagnosticoLoTiene = false
    }

    override fun onRequestPermissionsResult(code: Int, permisos: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, permisos, res)
        if (res.firstOrNull() == PackageManager.PERMISSION_GRANTED) arrancarVisualizer()
        else errorVisualizer = "permiso de micrófono DENEGADO: sin él el Visualizer no mide nada"
    }

    override fun onResume() { super.onResume(); enPrimerPlano = true }
    override fun onPause() { super.onPause(); enPrimerPlano = false }

    override fun onDestroy() {
        reloj.removeCallbacksAndMessages(null)
        try { cal.cancelar("se cerró la app") } finally { soltarVisualizer() }
        super.onDestroy()
    }

    private fun arrancarVisualizer() {
        if (visualizer != null) return
        try {
            val v = Visualizer(0)
            v.enabled = false
            val rango = Visualizer.getCaptureSizeRange()
            v.captureSize = rango[1]
            // AS_PLAYED: la forma de onda refleja el volumen real; NORMALIZED la
            // auto-amplifica y no serviría para medir nivel.
            v.scalingMode = Visualizer.SCALING_MODE_AS_PLAYED
            v.measurementMode = Visualizer.MEASUREMENT_MODE_PEAK_RMS
            onda = ByteArray(v.captureSize)
            v.enabled = true
            visualizer = v
            Medidor.diagnosticoLoTiene = true
            errorVisualizer = null
        } catch (e: Throwable) {
            errorVisualizer = "no se pudo crear Visualizer(0): ${e.javaClass.simpleName}: ${e.message}"
        }
    }

    private val tic = object : Runnable {
        override fun run() {
            medir()
            reloj.postDelayed(this, periodoMs)
        }
    }

    private fun medir() {
        if (detenida && visualizer != null && !cal.ocupada()) soltarVisualizer() // acabó la calibración en segundo plano
        val v = visualizer
        val musica = audio.isMusicActive
        val paso = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        if (v == null) {
            vNivel.text = "—"
            vVeredicto.text = if (detenida) "(fuera de esta pantalla no mide: el medidor es del nivelador)"
                else "❌ " + (errorVisualizer ?: "Visualizer sin arrancar")
            vDiag.text = diagnostico()
            return
        }
        var rmsDb = -96.0
        var picoDb = -96.0
        if (v.getMeasurementPeakRms(medida) == Visualizer.SUCCESS) {
            rmsDb = medida.mRms / 100.0
            picoDb = medida.mPeak / 100.0
        }
        var ondaDb: Double? = null
        if (v.getWaveForm(onda) == Visualizer.SUCCESS) {
            var suma = 0.0
            for (b in onda) {
                val x = ((b.toInt() and 0xFF) - 128) / 128.0
                suma += x * x
            }
            val rms = sqrt(suma / onda.size)
            ondaDb = if (rms > 0) 20 * log10(rms) else Double.NEGATIVE_INFINITY
        }

        // El ruido de la calibración también es "música": no entra en las estadísticas.
        val calibrando = cal.ocupada()
        cal.muestra(rmsDb, ondaDb)

        val t = if (enPrimerPlano) primerPlano else segundoPlano
        t.muestras++
        if (musica && !calibrando) {
            t.conMusica++
            if (rmsDb <= -96.0) t.ceroRmsConMusica++
            if (ondaDb == null || ondaDb == Double.NEGATIVE_INFINITY) t.ceroOndaConMusica++
            if (rmsDb > -96.0) {
                t.sumaRmsDb += rmsDb; t.nRms++
                t.minRmsDb = if (t.nRms == 1) rmsDb else min(t.minRmsDb, rmsDb)
                t.maxRmsDb = max(t.maxRmsDb, rmsDb)
            }
            if (rmsDb > pisoDb) {
                val p = porPaso.getOrPut(paso) { PorPaso() }
                p.n++; p.sumaRmsDb += rmsDb
                if (ondaDb != null && ondaDb.isFinite()) { p.sumaOndaDb += ondaDb; p.nOnda++ }
            }
        }

        vNivel.text = String.format(
            Locale.ROOT, "RMS %.1f dBFS · pico %.1f · onda %s · paso %d%s",
            rmsDb, picoDb, ondaDb?.let { if (it.isFinite()) String.format(Locale.ROOT, "%.1f", it) else "plana" } ?: "?",
            paso, if (musica) "" else " · (sin música)",
        )
        vBarra.progress = ((rmsDb + 96) * 10).toInt().coerceIn(0, 960)
        val aviso = if (Estado.vivo.value.corriendo)
            "⚠ Mientras esta pantalla está abierta, el NIVELADOR NO MIDE ni ajusta (el medidor lo tiene ella). Sal con «atrás» al terminar.\n" else ""
        vVeredicto.text = aviso + if (cal.activa) cal.estado() + "\n" + veredicto() else veredicto()
        if (tics++ % 7 == 0) vDiag.text = diagnostico() // ~1 s: el texto entero no cambia más rápido
    }

    private fun veredictoDe(t: Tramo): String {
        if (t.conMusica < 30) return "⏳ faltan muestras con música (${t.conMusica}/30)"
        val ceros = 100.0 * t.ceroRmsConMusica / t.conMusica
        return if (ceros >= 90) String.format(Locale.ROOT, "❌ NO ve el audio (%.0f %% en cero con música)", ceros)
        else String.format(Locale.ROOT, "✅ ve el audio (%.0f %% en cero con música)", ceros)
    }

    private fun veredicto(): String =
        "Primer plano: ${veredictoDe(primerPlano)}\nSegundo plano: ${veredictoDe(segundoPlano)}"

    private fun probarControlDeVolumen() {
        val s = AudioManager.STREAM_MUSIC
        val antes = audio.getStreamVolume(s)
        val minimo = audio.getStreamMinVolume(s)
        // Se prueba BAJANDO un paso (seguro); sólo si ya está en el mínimo, se sube uno.
        val objetivo = if (antes > minimo) antes - 1 else antes + 1
        try {
            Observador.propio(objetivo)
            audio.setStreamVolume(s, objetivo, 0)
        } catch (e: Throwable) {
            pruebaVolumen = "❌ setStreamVolume lanzó ${e.javaClass.simpleName}: ${e.message}"
            return
        }
        reloj.postDelayed({
            val leido = audio.getStreamVolume(s)
            Observador.propio(antes)
            audio.setStreamVolume(s, antes, 0)
            reloj.postDelayed({
                val restaurado = audio.getStreamVolume(s)
                pruebaVolumen = (if (leido == objetivo) "✅" else "❌") +
                    " pedí $antes→$objetivo, leí $leido; restaurado a $restaurado"
            }, 300)
        }, 400)
    }

    private fun getprop(nombre: String): String = try {
        val p = Runtime.getRuntime().exec(arrayOf("getprop", nombre))
        p.inputStream.bufferedReader().readText().trim().ifEmpty { "—" }
    } catch (e: Throwable) { "?" }

    private fun tablaDb(): String {
        val s = AudioManager.STREAM_MUSIC
        val sb = StringBuilder()
        val tipos = listOf(
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER to "altavoz",
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES to "auricular cable",
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP to "bluetooth",
        )
        for ((tipo, nombre) in tipos) {
            sb.append("  $nombre:")
            try {
                for (i in audio.getStreamMinVolume(s)..audio.getStreamMaxVolume(s)) {
                    val db = audio.getStreamVolumeDb(s, i, tipo)
                    sb.append(if (db.isFinite()) String.format(Locale.ROOT, " %d:%.1f", i, db) else " $i:-inf")
                }
            } catch (e: Throwable) {
                sb.append(" ? (${e.javaClass.simpleName})")
            }
            sb.append('\n')
        }
        return sb.toString()
    }

    private fun tramoTexto(t: Tramo): String {
        val media = if (t.nRms > 0) String.format(Locale.ROOT, "%.1f", t.sumaRmsDb / t.nRms) else "—"
        val rango = if (t.nRms > 0) String.format(Locale.ROOT, "%.1f…%.1f", t.minRmsDb, t.maxRmsDb) else "—"
        return "muestras ${t.muestras} · con música ${t.conMusica} · " +
            "RMS en cero ${t.ceroRmsConMusica} · onda plana ${t.ceroOndaConMusica} · " +
            "RMS medio $media dBFS · rango $rango"
    }

    private fun diagnostico(): String {
        val s = AudioManager.STREAM_MUSIC
        val ahora = SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.ROOT)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())
        val v = visualizer
        val salidas = try {
            audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).joinToString(", ") { "${it.type}" }
        } catch (e: Throwable) { "?" }
        val sb = StringBuilder()
        sb.append("=== Nivelador · diagnóstico de la prueba ===\n")
        sb.append("cuándo: $ahora · midiendo desde hace ${(System.currentTimeMillis() - inicio) / 1000} s\n")
        val version = try { packageManager.getPackageInfo(packageName, 0).let { "${it.versionName} (${it.longVersionCode})" } } catch (e: Throwable) { "?" }
        sb.append("app: $version\n")
        sb.append("equipo: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE}) · Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})\n")
        sb.append("MIUI: $miui · HyperOS: $hyperos · build: ${Build.VERSION.INCREMENTAL}\n")
        sb.append("permiso micrófono: ${if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) "concedido" else "NO"}\n")
        sb.append("nivelador: ${if (Estado.vivo.value.corriendo) "EN MARCHA (sin medir mientras esta pantalla esté abierta)" else "parado"}\n")
        sb.append("Visualizer(0): ${if (v != null) "creado · captura ${v.captureSize} · ${v.samplingRate / 1000} Hz · escala AS_PLAYED" else errorVisualizer ?: "—"}\n")
        sb.append("\n-- 1-2. ¿ve el audio? --\n${veredicto()}\n")
        sb.append("primer plano: ${tramoTexto(primerPlano)}\n")
        sb.append("segundo plano: ${tramoTexto(segundoPlano)}  (desde v0.4.7 esta pantalla suelta el medidor al salir: aquí casi no hay muestras)\n")
        sb.append("\n-- 3. nivel medido por paso de volumen (sólo con música y > $pisoDb dB) --\n")
        if (porPaso.isEmpty()) sb.append("  (vacío: cambia el volumen con música sonando)\n")
        for ((paso, p) in porPaso) {
            val onda = if (p.nOnda > 0) String.format(Locale.ROOT, "%.1f", p.sumaOndaDb / p.nOnda) else "—"
            sb.append(String.format(Locale.ROOT, "  paso %2d: RMS %.1f dBFS · onda %s · n=%d\n", paso, p.sumaRmsDb / p.n, onda, p.n))
        }
        sb.append("\n-- 4. pasos del volumen de música --\n")
        sb.append("  mínimo ${audio.getStreamMinVolume(s)} · máximo ${audio.getStreamMaxVolume(s)} · actual ${audio.getStreamVolume(s)}\n")
        sb.append("  salidas conectadas (tipos AudioDeviceInfo): $salidas\n")
        sb.append("  dB por paso (getStreamVolumeDb):\n").append(tablaDb())
        sb.append("\n-- 5. control de volumen --\n  $pruebaVolumen\n")
        sb.append("\n-- 6. calibración con ruido constante --\n  ${cal.resultado}\n")
        return sb.toString()
    }

    private fun construirPantalla() {
        val d = resources.displayMetrics.density
        val pad = (16 * d).toInt()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        col.addView(TextView(this).apply {
            text = "Cómo usarla: pon música en Spotify (o YouTube), vuelve aquí ~10 s, " +
                "sal a la pantalla de inicio ~30 s con la música sonando, vuelve, " +
                "cambia el volumen con los botones físicos (varios pasos, unos segundos en cada uno), " +
                "toca «Probar control de volumen», pausa la música, toca «Calibrar» " +
                "(suena un ruido ~15 s y el volumen baja solo) y comparte el diagnóstico."
            textSize = 14f
        })
        vNivel = TextView(this).apply { textSize = 18f; setTypeface(typeface, Typeface.BOLD); setPadding(0, pad, 0, 0) }
        col.addView(vNivel)
        vBarra = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 960 }
        col.addView(vBarra)
        vVeredicto = TextView(this).apply { textSize = 15f; setPadding(0, pad / 2, 0, pad / 2) }
        col.addView(vVeredicto)
        col.addView(Button(this).apply {
            text = "Calibrar (~15 s · pausa la música antes)"
            setOnClickListener {
                if (cal.activa) {
                    cal.cancelar("la cancelaste tú")
                } else {
                    val motivo = if (visualizer == null) "el medidor no arrancó: sin él no hay nada que calibrar"
                    else cal.iniciar()
                    Toast.makeText(
                        this@DiagnosticoActivity,
                        motivo ?: "Calibrando: sonará un ruido suave y el volumen irá bajando. Toca otra vez para cancelar.",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        })
        col.addView(Button(this).apply {
            text = "Probar control de volumen"
            setOnClickListener { probarControlDeVolumen() }
        })
        col.addView(Button(this).apply {
            text = "Copiar diagnóstico"
            setOnClickListener {
                val cb = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                cb.setPrimaryClip(ClipData.newPlainText("diagnóstico nivelador", diagnostico()))
                Toast.makeText(this@DiagnosticoActivity, "Copiado", Toast.LENGTH_SHORT).show()
            }
        })
        col.addView(Button(this).apply {
            text = "Compartir diagnóstico (Telegram…)"
            setOnClickListener {
                val i = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, diagnostico())
                }
                startActivity(Intent.createChooser(i, "Compartir diagnóstico"))
            }
        })
        vDiag = TextView(this).apply {
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(0, pad, 0, 0)
        }
        col.addView(vDiag)
        setContentView(ScrollView(this).apply { addView(col) })
    }
}
