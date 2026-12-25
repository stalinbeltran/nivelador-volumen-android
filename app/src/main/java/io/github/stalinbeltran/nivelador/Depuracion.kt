package io.github.stalinbeltran.nivelador

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import androidx.core.content.FileProvider
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.GZIPOutputStream

/**
 * El micrófono, durante una sesión de depuración: mide lo que SUENA DE VERDAD en la
 * habitación (el Visualizer mide la señal digital, no el altavoz) y guarda los últimos
 * 40 s para recortar un clip alrededor de cada marca.
 *
 * Sin calibrar: sus dB son relativos (dBFS del micrófono), sirven para comparar un
 * momento con otro, no para dar dB SPL.
 */
class Microfono(private val ctx: Context) {
    val tasa = 16_000
    val anillo = AnilloAudio(tasa, 40)
    @Volatile var nivelDb: Double? = null; private set
    @Volatile var picoDb: Double? = null; private set
    @Volatile var fuente = ""; private set
    @Volatile var error: String? = null; private set
    @Volatile var silenciado: Boolean? = null; private set  // Android silencia al que graba si otro tiene prioridad
    @Volatile private var corriendo = false
    val activo get() = corriendo

    @SuppressLint("MissingPermission") // lo comprueba quien llama (y AudioRecord falla sin él)
    fun arrancar(): String? {
        if (corriendo) return null
        val audio = ctx.getSystemService(AudioManager::class.java)
        val sinProcesar = audio.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        val src = if (sinProcesar) MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.MIC
        val min = AudioRecord.getMinBufferSize(tasa, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try {
            AudioRecord(src, tasa, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, tasa))
        } catch (e: Throwable) { return "no pude abrir el micrófono: ${e.message}" }
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); return "el micrófono no se inicializó (¿lo usa otra app?)" }
        fuente = if (sinProcesar) "UNPROCESSED (sin procesado del teléfono)" else "MIC (con el procesado del teléfono: puede llevar control de ganancia)"
        try { rec.startRecording() } catch (e: Throwable) { rec.release(); return "no pude grabar: ${e.message}" }
        corriendo = true
        error = null
        Thread {
            val bloque = ShortArray(tasa * 150 / 1000)
            var ultimaMirada = 0L
            try {
                while (corriendo) {
                    val n = rec.read(bloque, 0, bloque.size)
                    if (n > 0) {
                        val ahora = System.currentTimeMillis()
                        anillo.escribir(bloque, n, ahora)
                        nivelDb = AnilloAudio.nivelDb(bloque, n)
                        picoDb = AnilloAudio.picoDb(bloque, n)
                        if (Build.VERSION.SDK_INT >= 29 && ahora - ultimaMirada > 2000) {
                            ultimaMirada = ahora
                            silenciado = try {
                                audio.activeRecordingConfigurations.firstOrNull { it.clientAudioSessionId == rec.audioSessionId }?.isClientSilenced
                            } catch (_: Throwable) { null }
                        }
                    } else if (n < 0) { error = "AudioRecord.read devolvió $n"; Thread.sleep(150) }
                }
            } catch (e: Throwable) {
                error = "el micrófono se cortó: ${e.message}"
            } finally {
                corriendo = false
                try { rec.stop() } catch (_: Throwable) {}
                try { rec.release() } catch (_: Throwable) {}
                nivelDb = null; picoDb = null
            }
        }.apply { name = "nivelador-microfono"; isDaemon = true; start() }
        return null
    }

    fun parar() { corriendo = false }
}

/** Lo que el usuario dijo en un momento: «está ALTO», «está BAJO», «está bien». */
class Marca(val ms: Long, val tipo: String, val vivo: Vivo, val micDb: Double?) {
    @Volatile var clip: ShortArray? = null
}

/**
 * La sesión de depuración en línea (v0.5): marcas del usuario + micrófono + todo el estado,
 * en UN json que la app sube sola (GitHub) o comparte (Telegram).
 */
object Depuracion {
    const val FORMATO = "nivelador-depuracion/1"
    private const val ANTES_MS = 15_000L
    private const val DESPUES_MS = 5_000L
    private const val CLIPS_MAX = 4      // en cada json: los de las marcas más recientes
    const val REPO_DEFECTO = "stalinbeltran/nivelador-trazas"

    val activa = MutableStateFlow(false)
    /** Lo último que pasó (subidas, errores), para la pantalla y la notificación. */
    val estado = MutableStateFlow("")
    val numMarcas = MutableStateFlow(0)

    @Volatile var mic: Microfono? = null; private set
    @Volatile var inicioMs = 0L; private set
    @Volatile var notaMic = ""; private set
    /** El servicio la consume en su siguiente tic: así la marca queda en la traza. */
    @Volatile var marcaPendiente: String? = null

    private val marcas = mutableListOf<Marca>()
    private val principal = Handler(Looper.getMainLooper())
    private val hora = SimpleDateFormat("HH:mm:ss", Locale.ROOT)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("depuracion", Context.MODE_PRIVATE)
    fun repo(ctx: Context): String = prefs(ctx).getString("repo", REPO_DEFECTO) ?: REPO_DEFECTO
    fun token(ctx: Context): String = prefs(ctx).getString("token", "") ?: ""
    fun conGithub(ctx: Context) = token(ctx).isNotBlank() && repo(ctx).contains('/')
    fun guardarGithub(ctx: Context, repo: String, token: String) =
        prefs(ctx).edit().putString("repo", repo.trim()).putString("token", token.trim()).apply()

    /** Lo llama el servicio (ya en primer plano con tipo micrófono). */
    fun arrancar(ctx: Context): String? {
        if (activa.value) return null
        synchronized(marcas) { marcas.clear() }
        numMarcas.value = 0
        inicioMs = System.currentTimeMillis()
        val m = Microfono(ctx.applicationContext)
        val err = m.arrancar()
        notaMic = err ?: "grabando · ${m.fuente}"
        mic = if (err == null) m else null
        activa.value = true
        estado.value = if (err == null) "🎙 sesión de depuración en marcha" else "⚠ sesión SIN micrófono: $err"
        return err
    }

    fun parar() {
        mic?.parar(); mic = null
        activa.value = false
        estado.value = "sesión de depuración parada"
    }

    fun marcar(ctx: Context, tipo: String) {
        val app = ctx.applicationContext
        if (!activa.value) { estado.value = "⚠ marca «$tipo» sin sesión de depuración: enciéndela"; return }
        val ahora = System.currentTimeMillis()
        val v = Estado.vivo.value
        val m = Marca(ahora, tipo, v, mic?.nivelDb)
        val n = synchronized(marcas) { marcas += m; marcas.size }
        numMarcas.value = n
        marcaPendiente = "MARCA_$tipo"
        Registro.de(app.filesDir).anotar(Ajuste(ahora, "MARCA_$tipo", v.paso, v.paso, v.salidaDb, v.objetivoDb ?: 0.0,
            v.salida, "el usuario dice: $tipo"))
        estado.value = "${icono(tipo)} marca $n «$tipo» a las ${hora.format(Date(ahora))}" +
            if (conGithub(app)) " · se sube en 5 s" else " · sin GitHub: «Enviar» la manda por Telegram"
        principal.postDelayed({
            m.clip = mic?.anillo?.recorte(ahora - ANTES_MS, ahora + DESPUES_MS)
            if (conGithub(app)) subir(app, "marca${n}-${tipo.lowercase(Locale.ROOT)}")
        }, DESPUES_MS + 500)
    }

    fun icono(tipo: String) = when (tipo) { "ALTO" -> "🔊"; "BAJO" -> "🔉"; else -> "👌" }

    // ---------------------------------------------------------------- el json

    private fun gzB64(texto: String): String {
        val o = ByteArrayOutputStream()
        GZIPOutputStream(o).use { it.write(texto.toByteArray()) }
        return Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP)
    }

    private fun iso(ms: Long): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.ROOT).format(Date(ms))

    private fun vivoJson(v: Vivo) = JSONObject().apply {
        put("corriendo", v.corriendo); put("pausado", v.pausado); put("medido_db", v.medidoDb); put("contenido_db", v.contenidoDb)
        put("oyes_db", v.salidaDb); put("paso", v.paso); put("motivo", v.motivo); put("midiendo", v.midiendo)
        put("salida", v.salida); put("salida_detalle", v.salidaDetalle); put("salida_supuesta", v.salidaSupuesta)
        put("rutas_media", JSONArray(v.rutasMedia)); put("salidas_conectadas", JSONArray(v.salidasConectadas))
        put("f", v.f); put("f_fuente", v.fFuente); put("tabla_db", JSONArray(v.tablaDb)); put("tabla_fuente", v.tablaFuente)
        put("musica_activa", v.musicaActiva); put("visualizer_codigo", v.visualizerCodigo); put("tic_ms", v.ticMs)
        put("tic_max_ms", v.ticMaxMs); put("objetivo_db", v.objetivoDb); put("banda_baja", v.bandaBaja); put("banda_alta", v.bandaAlta)
        put("intensidad", v.intensidad); put("paso_min", v.pasoMin); put("paso_max", v.pasoMax); put("paso_max_sistema", v.pasoMaxSistema)
        put("comprobando", v.comprobando); put("ultima_comprobacion", v.ultimaComprobacion); put("cambios_de_modelo", v.cambiosDeModelo)
        put("ultimo_ajuste", v.ultimoAjuste); put("diagnostico_tiene_medidor", v.diagnosticoTieneMedidor)
        put("recuperaciones_medidor", v.recuperacionesMedidor); put("nota_medidor", v.notaMedidor); put("error", v.error)
    }

    /** Todo lo que pasa en el audio del teléfono ahora (lo que podría estar «ocurriendo además»). */
    private fun audioJson(ctx: Context) = JSONObject().apply {
        val a = ctx.getSystemService(AudioManager::class.java)
        put("modo", a.mode); put("ringer", a.ringerMode); put("musica_activa", a.isMusicActive)
        put("no_molestar_filtro", try { ctx.getSystemService(NotificationManager::class.java).currentInterruptionFilter } catch (_: Throwable) { -1 })
        val vols = JSONObject()
        for ((n, s) in listOf("musica" to AudioManager.STREAM_MUSIC, "timbre" to AudioManager.STREAM_RING,
            "notificacion" to AudioManager.STREAM_NOTIFICATION, "alarma" to AudioManager.STREAM_ALARM,
            "sistema" to AudioManager.STREAM_SYSTEM, "llamada" to AudioManager.STREAM_VOICE_CALL)) {
            vols.put(n, JSONObject().put("paso", a.getStreamVolume(s)).put("max", a.getStreamMaxVolume(s))
                .put("silenciado", try { a.isStreamMute(s) } catch (_: Throwable) { null }))
        }
        put("volumenes", vols)
        put("reproducciones", JSONArray().apply {
            try {
                for (c in a.activePlaybackConfigurations) put(JSONObject()
                    .put("uso", c.audioAttributes.usage).put("contenido", c.audioAttributes.contentType)
                    .put("salida", if (Build.VERSION.SDK_INT >= 34) c.audioDeviceInfo?.let { "${Calibracion.nombreSalida(it.type)} · ${it.productName}" } else null))
            } catch (_: Throwable) {}
        })
        put("grabaciones", JSONArray().apply {
            try {
                for (c in a.activeRecordingConfigurations) put(JSONObject().put("fuente", c.clientAudioSource)
                    .put("silenciada", if (Build.VERSION.SDK_INT >= 29) c.isClientSilenced else null))
            } catch (_: Throwable) {}
        })
    }

    /** El json entero. Se construye fuera del hilo principal (comprime la traza). */
    fun json(ctx: Context, motivo: String): String {
        val ahora = System.currentTimeMillis()
        val o = JSONObject()
        o.put("formato", FORMATO)
        o.put("creado", iso(ahora)); o.put("zona", TimeZone.getDefault().id); o.put("motivo", motivo)
        val pi = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0) } catch (_: Throwable) { null }
        o.put("app", JSONObject().put("version", pi?.versionName).put("version_code", if (Build.VERSION.SDK_INT >= 28) pi?.longVersionCode else null))
        o.put("telefono", JSONObject().put("fabricante", Build.MANUFACTURER).put("modelo", Build.MODEL)
            .put("android", Build.VERSION.RELEASE).put("sdk", Build.VERSION.SDK_INT).put("build", Build.DISPLAY))
        val m = mic
        o.put("sesion", JSONObject().put("activa", activa.value).put("inicio", if (inicioMs > 0) iso(inicioMs) else null)
            .put("microfono", notaMic).put("microfono_activo", m?.activo ?: false).put("microfono_error", m?.error)
            .put("microfono_silenciado", m?.silenciado).put("microfono_nivel_db", m?.nivelDb)
            .put("microfono_tasa_hz", m?.tasa).put("con_github", conGithub(ctx)))
        o.put("estado", vivoJson(Estado.vivo.value))
        o.put("audio", try { audioJson(ctx) } catch (e: Throwable) { JSONObject().put("error", e.message) })
        // Las preferencias del nivelador (f calibrado y detectado, última calibración…).
        // Las de la depuración NO: llevan el token.
        o.put("preferencias", JSONObject().apply {
            for ((k, v) in ctx.getSharedPreferences("nivelador", Context.MODE_PRIVATE).all) put(k, v?.toString())
        })
        val lista = synchronized(marcas) { marcas.toList() }
        val conClip = lista.filter { it.clip != null }.takeLast(CLIPS_MAX).toSet()
        o.put("marcas", JSONArray().apply {
            lista.forEachIndexed { i, mk ->
                val j = JSONObject().put("n", i + 1).put("hora", iso(mk.ms)).put("tipo", mk.tipo)
                    .put("paso", mk.vivo.paso).put("objetivo_db", mk.vivo.objetivoDb).put("oyes_db", mk.vivo.salidaDb)
                    .put("medido_db", mk.vivo.medidoDb).put("contenido_db", mk.vivo.contenidoDb).put("f", mk.vivo.f)
                    .put("salida", mk.vivo.salida).put("motivo", mk.vivo.motivo).put("microfono_db", mk.micDb)
                val c = mk.clip
                if (c != null && mk in conClip) {
                    j.put("clip_desde_ms", -ANTES_MS).put("clip_hasta_ms", DESPUES_MS).put("clip_tasa_hz", m?.tasa ?: 16_000)
                    j.put("clip_wav_b64", Base64.encodeToString(AnilloAudio.wav(c, m?.tasa ?: 16_000), Base64.NO_WRAP))
                } else if (c != null) j.put("clip", "omitido: sólo van los $CLIPS_MAX más recientes (está en un json anterior)")
                else j.put("clip", if (m == null) "sin micrófono" else "todavía no (se recorta 5 s después de la marca)")
                put(j)
            }
        })
        val traza = Traza.viva.desde(0)
        o.put("traza_filas", traza.size)
        o.put("traza_csv_gz_b64", gzB64(Traza.csv(traza)))
        val hist = File(ctx.filesDir, "ajustes.tsv")
        o.put("historial_tsv_gz_b64", if (hist.exists()) gzB64("ms\ttipo\tde\ta\tnivel_db\tobjetivo_db\tsalida\tmotivo\n" + hist.readText()) else null)
        // El registro siempre encendido (RegistroObjetivo): sucesos y recortes, jsonl.
        o.put("registro_objetivo_gz_b64", try {
            val b = ByteArrayOutputStream()
            RegistroObjetivo.de(ctx.applicationContext.filesDir).comprimirEn(b)
            Base64.encodeToString(b.toByteArray(), Base64.NO_WRAP)
        } catch (e: Throwable) { o.put("registro_objetivo_error", e.toString()); null })
        return o.toString()
    }

    private fun nombre(motivo: String) =
        "nivelador-" + SimpleDateFormat("yyyy-MM-dd-HHmmss", Locale.ROOT).format(Date()) + "-" + motivo + ".json"

    // ---------------------------------------------------------------- subir y compartir

    /** Sube el json a GitHub en un hilo. Nunca lanza: lo que pase va a `estado`. */
    fun subir(ctx: Context, motivo: String, alTerminar: ((String?) -> Unit)? = null) {
        val app = ctx.applicationContext
        Thread {
            val r = try {
                val cuerpo = json(app, motivo)
                val dia = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date())
                val ruta = "sesiones/$dia/${nombre(motivo)}"
                subirGithub(repo(app), token(app), ruta, cuerpo.toByteArray())
                estado.value = "☁️ subido ${hora.format(Date())}: $ruta (${cuerpo.length / 1024} KB)"
                null
            } catch (e: Throwable) {
                val t = "❌ no pude subir a GitHub (${e.message}). Usa «Enviar por Telegram»"
                estado.value = t
                t
            }
            alTerminar?.let { cb -> principal.post { cb(r) } }
        }.apply { name = "nivelador-subir" }.start()
    }

    private fun subirGithub(repo: String, token: String, ruta: String, datos: ByteArray): String {
        val c = URL("https://api.github.com/repos/$repo/contents/$ruta").openConnection() as HttpURLConnection
        try {
            c.requestMethod = "PUT"
            c.doOutput = true
            c.connectTimeout = 20_000; c.readTimeout = 120_000
            c.setRequestProperty("Authorization", "Bearer $token")
            c.setRequestProperty("Accept", "application/vnd.github+json")
            c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            c.setRequestProperty("User-Agent", "nivelador-android")
            c.setRequestProperty("Content-Type", "application/json")
            val cuerpo = JSONObject().put("message", "depuración: ${ruta.substringAfterLast('/')}")
                .put("content", Base64.encodeToString(datos, Base64.NO_WRAP)).toString().toByteArray()
            c.setFixedLengthStreamingMode(cuerpo.size)
            c.outputStream.use { it.write(cuerpo) }
            val codigo = c.responseCode
            if (codigo !in 200..299) {
                val err = try { c.errorStream?.bufferedReader()?.readText()?.take(200) } catch (_: Throwable) { null }
                throw RuntimeException("HTTP $codigo ${err ?: ""}".trim())
            }
            return ruta
        } finally { c.disconnect() }
    }

    /**
     * Escribe el json en cache/compartir/ y abre «compartir», directo a Telegram si está
     * instalado. `ctx` tiene que ser una Activity (Android no deja abrir pantallas desde
     * un servicio). Lo pesado va en un hilo.
     */
    fun compartir(ctx: Context, motivo: String, alTerminar: (() -> Unit)? = null) {
        Thread {
            try {
                val dir = File(ctx.cacheDir, "compartir").apply { mkdirs() }
                val n = nombre(motivo)
                dir.listFiles()?.filter { it.name != n }?.forEach { it.delete() }
                val f = File(dir, n)
                f.writeText(json(ctx, motivo))
                val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.archivos", f)
                val i = Intent(Intent.ACTION_SEND).setType("application/json").putExtra(Intent.EXTRA_STREAM, uri)
                    .putExtra(Intent.EXTRA_SUBJECT, n).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                val telegram = listOf("org.telegram.messenger", "org.telegram.messenger.web", "org.thunderdog.challegram")
                    .firstOrNull { p -> try { ctx.packageManager.getPackageInfo(p, 0); true } catch (_: Throwable) { false } }
                principal.post {
                    try {
                        if (telegram != null) ctx.startActivity(Intent(i).setPackage(telegram))
                        else ctx.startActivity(Intent.createChooser(i, "Enviar la sesión"))
                    } catch (_: Throwable) { ctx.startActivity(Intent.createChooser(i, "Enviar la sesión")) }
                    estado.value = "📤 json listo (${f.length() / 1024} KB): elige el tema de Telegram del bot"
                    alTerminar?.invoke()
                }
            } catch (e: Throwable) {
                estado.value = "❌ no pude preparar el json: ${e.message}"
                principal.post { alTerminar?.invoke() }
            }
        }.apply { name = "nivelador-compartir" }.start()
    }
}
