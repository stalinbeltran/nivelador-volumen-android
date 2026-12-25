package io.github.stalinbeltran.nivelador

import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * v0.4.10: el registro SIEMPRE encendido de por qué cambia el objetivo. Sólo observa: no
 * decide nada, y un fallo suyo no puede llegar al nivelador. El porqué, qué se espera ver
 * y cómo leerlo: diagnosticos/2026-12-25-objetivo-baja-solo/README.md.
 *
 * Una línea JSON por suceso, en `registro-objetivo/`:
 *   sucesos-AAAA-MM-DD.jsonl    lo que pasó, con su contexto. No se borra nunca.
 *   recortes-AAAA-MM-DD.jsonl   la traza (150 ms) alrededor de cada suceso. Al pasar de
 *                               TOPE se borran los días más viejos.
 * Sobrevive a cerrar la app, a actualizarla y a reiniciar; NO a desinstalarla.
 *
 * Sin nada de Android, para probarlo en la JVM (RegistroObjetivoTest).
 */
class RegistroObjetivo(
    private val dir: File,
    private val tope: Long = 10L * 1024 * 1024,
    private val topeDia: Long = 2L * 1024 * 1024,   // un suceso en bucle no puede llenar el teléfono
) {
    companion object {
        const val CARPETA = "registro-objetivo"
        @Volatile private var unico: RegistroObjetivo? = null
        fun de(filesDir: File): RegistroObjetivo = unico ?: synchronized(this) {
            unico ?: RegistroObjetivo(File(filesDir, CARPETA)).also { unico = it }
        }

        /** JSON a mano: el org.json de Android no existe en los tests de la JVM. */
        fun json(v: Any?): String = when (v) {
            null -> "null"
            is Boolean, is Int, is Long -> v.toString()
            is Number -> v.toDouble().let { if (it.isFinite()) String.format(Locale.ROOT, "%.2f", it) else "null" }
            is Map<*, *> -> v.entries.joinToString(",", "{", "}") { json(it.key.toString()) + ":" + json(it.value) }
            is Iterable<*> -> v.joinToString(",", "[", "]") { json(it) }
            else -> buildString {
                append('"')
                for (c in v.toString()) when {
                    c == '"' || c == '\\' -> append('\\').append(c)
                    c < ' ' -> append(String.format(Locale.ROOT, "\\u%04x", c.code))
                    else -> append(c)
                }
                append('"')
            }
        }
    }

    private val hilo = Executors.newSingleThreadExecutor { r -> Thread(r, "nivelador-registro").apply { isDaemon = true } }
    private val _resumen = MutableStateFlow("")
    /** Para la pantalla: que se vea que está guardando. */
    val resumen: StateFlow<String> get() = _resumen
    private var cuantos = -1
    private var primerDia = ""

    private fun dia(ms: Long) = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date(ms))
    private fun hora(ms: Long) = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.ROOT).format(Date(ms))
    private fun ficheros(que: String) = (dir.listFiles() ?: emptyArray()).filter { it.name.startsWith("$que-") }.sortedBy { it.name }

    private fun enHilo(f: () -> Unit) { try { hilo.execute { try { f() } catch (_: Throwable) {} } } catch (_: Throwable) {} }

    fun suceso(ms: Long, tipo: String, datos: Map<String, Any?>) = enHilo {
        contar()
        dir.mkdirs()
        val f = File(dir, "sucesos-${dia(ms)}.jsonl")
        if (f.length() > topeDia) return@enHilo
        f.appendText(json(linkedMapOf<String, Any?>("ms" to ms, "hora" to hora(ms), "suceso" to tipo) + datos) + "\n")
        if (f.length() > topeDia) f.appendText(json(linkedMapOf("ms" to ms, "hora" to hora(ms), "suceso" to "TOPE_DEL_DIA")) + "\n")
        cuantos++
        if (primerDia.isEmpty()) primerDia = dia(ms)
        publicar()
    }

    /** Las filas de la traza alrededor de uno o varios sucesos seguidos. */
    fun recorte(filas: List<Muestra>) = enHilo {
        if (filas.isEmpty()) return@enHilo
        dir.mkdirs()
        val t0 = filas.first().ms
        val linea = json(linkedMapOf("ms" to t0, "hora" to hora(t0), "suceso" to "RECORTE",
            "columnas" to listOf("dt_ms", "medido", "nivel", "objetivo", "paso", "musica", "f", "evento"),
            "filas" to filas.map { listOf(it.ms - t0, it.medidoDb, it.contenidoDb, it.objetivoDb, it.paso, if (it.musica) 1 else 0, it.f, it.evento) }))
        val f = File(dir, "recortes-${dia(t0)}.jsonl")
        f.appendText(linea + "\n")
        var total = (dir.listFiles() ?: emptyArray()).sumOf { it.length() }
        for (viejo in ficheros("recortes")) {
            if (total <= tope || viejo == f) break
            total -= viejo.length(); viejo.delete()
        }
        if (total > tope && f.length() > tope) f.delete()
    }

    private fun contar() {
        if (cuantos >= 0) return
        val l = ficheros("sucesos")
        cuantos = l.sumOf { f -> f.useLines { it.count() } }
        primerDia = l.firstOrNull()?.name?.removePrefix("sucesos-")?.removeSuffix(".jsonl") ?: ""
    }

    private fun publicar() { _resumen.value = if (cuantos <= 0) "todavía sin sucesos" else "$cuantos sucesos desde el $primerDia" }

    /** Lee lo que haya (al abrir la pantalla). */
    fun cargar() = enHilo { contar(); publicar() }

    /** Todo, sucesos y recortes, comprimido. Espera a lo encolado; no llamar en el hilo principal. */
    fun comprimirEn(salida: OutputStream) {
        hilo.submit {
            GZIPOutputStream(salida).use { gz ->
                for (f in ficheros("sucesos") + ficheros("recortes")) f.inputStream().use { it.copyTo(gz) }
            }
        }.get(60, TimeUnit.SECONDS)
    }
}

/**
 * Cuándo guardar un recorte: desde `antes` del primer suceso hasta `despues` del último,
 * juntando los seguidos (mantener una tecla son muchos) hasta `maximo`.
 */
class VentanaRecorte(private val antes: Long = 10_000, private val despues: Long = 5_000, private val maximo: Long = 60_000) {
    private var desde = 0L
    private var hasta = 0L

    fun suceso(ms: Long) {
        if (hasta == 0L) desde = ms - antes
        hasta = minOf(ms + despues, desde + maximo)
    }

    /** El `desde` del recorte si ya toca guardarlo (o si se fuerza porque el servicio para). */
    fun lista(ms: Long, forzar: Boolean = false): Long? {
        if (hasta == 0L || (ms < hasta && !forzar)) return null
        hasta = 0L
        return desde
    }
}
