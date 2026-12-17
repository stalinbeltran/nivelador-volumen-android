package io.github.stalinbeltran.nivelador

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Un tic del nivelador: TODO lo que usó para decidir, y lo que decidió. */
data class Muestra(
    val ms: Long,              // hora (epoch, ms)
    val medidoDb: Double,      // lo que dio el Visualizer (−96 = nada)
    val contenidoDb: Double?,  // la música en sí, sin el volumen (estimada)
    val oyesDb: Double?,       // lo que oyes, estimado: contenido + dB(paso)
    val objetivoDb: Double,
    val bandaBaja: Double,     // oyes > objetivo + esto → baja
    val bandaAlta: Double,     // oyes < objetivo − esto → sube (tras esperar)
    val paso: Int,
    val musica: Boolean,       // AudioManager.isMusicActive
    val f: Double,             // cuánto del volumen ve el medidor
    val salida: String,        // altavoz, bluetooth…
    val ticMs: Long,           // tiempo desde el tic anterior (150 si nadie lo frena)
    val evento: String?,       // BAJA, SUBE, MANUAL, MODELO, SALIDA, NO_APLICADO…
    val motivo: String,
    val micDb: Double? = null, // v0.5: lo que oye el MICRÓFONO (sesión de depuración), dBFS relativos
)

/**
 * Los últimos ~30 min de tics, en memoria (anillo de tamaño fijo). La pantalla
 * «En vivo» la dibuja y «Compartir traza» la saca entera como CSV.
 *
 * Vive en memoria del PROCESO: sobrevive a apagar y encender el nivelador (se ve qué
 * pasó antes; el arranque queda marcado con 🎧), NO a que Android mate el proceso. Lo que
 * tiene que sobrevivir (cada ajuste) va además al historial (Registro), en disco.
 */
class Traza(val capacidad: Int = 12_000) {
    private val anillo = arrayOfNulls<Muestra>(capacidad)
    private var siguiente = 0
    private var cuantas = 0

    @Synchronized fun anotar(m: Muestra) {
        anillo[siguiente] = m
        siguiente = (siguiente + 1) % capacidad
        if (cuantas < capacidad) cuantas++
    }

    /** Las muestras con ms ≥ desdeMs, en orden cronológico. */
    @Synchronized fun desde(desdeMs: Long): List<Muestra> {
        val r = ArrayList<Muestra>()
        val primero = (siguiente - cuantas + capacidad) % capacidad
        for (i in 0 until cuantas) {
            val m = anillo[(primero + i) % capacidad] ?: continue
            if (m.ms >= desdeMs) r.add(m)
        }
        return r
    }

    @Synchronized fun ultima(): Muestra? = if (cuantas == 0) null else anillo[(siguiente - 1 + capacidad) % capacidad]

    @Synchronized fun borrar() { java.util.Arrays.fill(anillo, null); siguiente = 0; cuantas = 0 }

    companion object {
        /** La del servicio en marcha (mismo proceso que la pantalla). */
        val viva = Traza()

        private fun d(v: Double?) = if (v == null) "" else String.format(Locale.ROOT, "%.1f", v)

        fun csv(lista: List<Muestra>): String {
            val hora = SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT)
            val sb = StringBuilder(lista.size * 110 + 200)
            sb.append("hora,medido_db,contenido_db,oyes_db,objetivo_db,banda_baja,banda_alta,paso,musica,f,salida,tic_ms,evento,motivo,mic_db\n")
            for (m in lista) {
                sb.append(hora.format(Date(m.ms))).append(',')
                    .append(d(m.medidoDb)).append(',').append(d(m.contenidoDb)).append(',').append(d(m.oyesDb)).append(',')
                    .append(d(m.objetivoDb)).append(',').append(d(m.bandaBaja)).append(',').append(d(m.bandaAlta)).append(',')
                    .append(m.paso).append(',').append(if (m.musica) 1 else 0).append(',')
                    .append(String.format(Locale.ROOT, "%.2f", m.f)).append(',')
                    .append(limpio(m.salida)).append(',').append(m.ticMs).append(',')
                    .append(m.evento ?: "").append(',').append(limpio(m.motivo)).append(',').append(d(m.micDb)).append('\n')
            }
            return sb.toString()
        }

        private fun limpio(t: String) = '"' + t.replace("\"", "'").replace('\n', ' ') + '"'
    }
}
