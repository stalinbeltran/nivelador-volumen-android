package io.github.stalinbeltran.nivelador

import kotlin.math.exp

/**
 * El nivelador, sin nada de Android: decide qué paso de volumen poner. Puro para
 * poder probarlo en la JVM contra los criterios del manifiesto (ControlTest).
 *
 * Lo que lo hace posible está MEDIDO en el Redmi 12 (diagnosticos/, 2026-12-06):
 * el Visualizer mide la señal DESPUÉS del volumen del sistema, con pendiente 0,96
 * contra getStreamVolumeDb. Así que el nivel del CONTENIDO (la música en sí, sin
 * el volumen) se recupera restando:
 *
 *     contenido = medido − f · dB(paso)        f = 1 en el altavoz (medido)
 *
 * y la salida que oyes es contenido + f · dB(paso). Elegir el paso es despejar.
 *
 *  - BAJA rápido: en cuanto la salida pasa del objetivo + banda, salta de una vez
 *    al paso que la deja dentro (puede ser más de uno).
 *  - SUBE despacio: sólo si lleva `espera` por debajo, y de uno en uno.
 *  - Zona muerta entre las dos bandas: ahí no se toca nada (contra el bombeo).
 *  - Puerta de ruido: con silencio, sin música o con el medidor cerca de su suelo
 *    (−96 dBFS), no se estima ni se sube nada.
 *  - Nunca pone un paso por encima de pasoMax ni por debajo de pasoMin.
 *  - Si el volumen cambia y no lo cambió él, es el usuario: ese nivel pasa a ser el
 *    objetivo (onObjetivo avisa para guardarlo).
 */
class Control(
    /** dB del sistema para cada paso, en la salida actual (getStreamVolumeDb). */
    var dbDePaso: (Int) -> Double,
    var objetivo: Double = -40.0,
    var intensidad: Int = 3,       // 1 (suave) … 5 (fuerte)
    var pasoMin: Int = 1,
    var pasoMax: Int = 12,
    var f: Double = 1.0,           // cuánto del volumen ve el medidor (calibración)
    private val onObjetivo: (Double) -> Unit = {},
) {
    companion object {
        const val PISO_DB = -80.0            // por debajo, el medidor está cerca de su suelo
        private const val TAU_SUBIDA_S = 0.25 // el nivel estimado sigue rápido a lo que sube…
        // …y algo más despacio a lo que baja. Con 1,5 s el nivel iba tan retrasado que
        // tras subir un paso volvía a «bajo» y esperaba otra vez: 5,5 s para subir
        // 10 dB (ControlTest, 2026-12-06). La lentitud de la subida la ponen la
        // espera y el intervalo, no este filtro.
        private const val TAU_BAJADA_S = 0.6
        private const val ASENTAR_MS = 350L   // tras un cambio de volumen, la medida aún es la vieja
        private const val PROPIO_MS = 600L    // un cambio que no se refleja en este tiempo, no fue mío
    }

    data class Decision(val paso: Int?, val contenidoDb: Double?, val salidaDb: Double?, val motivo: String)

    private var nivel: Double? = null          // contenido estimado (dB)
    private var ultimoMs = -1L
    private var pasoPuesto: Int? = null        // el último que puse YO (o el que adopté)
    private var cambioPropioMs = Long.MIN_VALUE / 2
    private var bajoDesdeMs: Long? = null
    private var subidaMs = Long.MIN_VALUE / 2

    private fun mezcla(a: Double, b: Double) = a + (b - a) * (intensidad.coerceIn(1, 5) - 1) / 4.0
    val bandaBaja get() = mezcla(6.0, 2.0)     // salida > objetivo + esto → baja
    val bandaAlta get() = mezcla(8.0, 3.0)     // salida < objetivo − esto → (espera) sube
    private val esperaMs get() = mezcla(2000.0, 800.0).toLong()
    private val intervaloMs get() = mezcla(1500.0, 600.0).toLong()

    fun salidaCon(paso: Int): Double? = nivel?.let { it + f * dbDePaso(paso) }

    /** Olvida el estado (al pausar o reanudar): no se mezclan niveles viejos. */
    fun reiniciar() {
        nivel = null; ultimoMs = -1L; pasoPuesto = null; bajoDesdeMs = null
    }

    /** Una medida. Devuelve el paso a poner, o null si no hay que tocar nada. */
    fun paso(ahoraMs: Long, medidoDb: Double, musica: Boolean, pasoActual: Int): Decision {
        val dt = if (ultimoMs < 0) 0.15 else ((ahoraMs - ultimoMs).coerceIn(0, 2000)) / 1000.0
        ultimoMs = ahoraMs

        // 1. ¿Lo cambió el usuario?
        val puesto = pasoPuesto
        if (puesto == null) {
            pasoPuesto = pasoActual
        } else if (pasoActual != puesto && ahoraMs - cambioPropioMs > PROPIO_MS) {
            pasoPuesto = pasoActual
            bajoDesdeMs = null
            cambioPropioMs = ahoraMs // la medida tarda en reflejar el cambio: también hay que asentar
            val n = nivel
            if (n != null) {
                objetivo = (n + f * dbDePaso(pasoActual)).coerceIn(-90.0, 0.0)
                onObjetivo(objetivo)
                return Decision(null, n, objetivo, "cambio a mano → nuevo objetivo")
            }
            return Decision(null, null, null, "cambio a mano (sin nivel aún)")
        }

        // 2. Puerta: sin música, en silencio o asentando, no se estima nada.
        if (!musica) { bajoDesdeMs = null; return Decision(null, nivel, salidaCon(pasoActual), "sin música") }
        if (medidoDb <= PISO_DB) { bajoDesdeMs = null; return Decision(null, nivel, salidaCon(pasoActual), "silencio") }
        if (ahoraMs - cambioPropioMs < ASENTAR_MS) return Decision(null, nivel, salidaCon(pasoActual), "asentando")

        // 3. Nivel del contenido: sube rápido, baja despacio.
        val c = medidoDb - f * dbDePaso(pasoActual)
        val n0 = nivel
        val n = if (n0 == null) c else {
            val tau = if (c > n0) TAU_SUBIDA_S else TAU_BAJADA_S
            n0 + (c - n0) * (1 - exp(-dt / tau))
        }
        nivel = n
        val salida = n + f * dbDePaso(pasoActual)
        val error = salida - objetivo

        // 4. Baja: de una vez, al paso más alto que deja la salida dentro de la banda.
        //    El salto se calcula con lo medido AHORA si es mayor que el nivel filtrado:
        //    con el filtrado a medio subir se quedaba corto y necesitaba un segundo
        //    salto (1,05 s para +10 dB, ControlTest). Que sea sostenido ya lo exige
        //    el disparo, que sigue usando el filtrado.
        if (error > bandaBaja) {
            bajoDesdeMs = null
            val tamano = maxOf(n, c)
            var p = pasoActual - 1
            while (p > pasoMin && tamano + f * dbDePaso(p) > objetivo + bandaBaja / 2) p--
            p = p.coerceIn(pasoMin, pasoMax)
            if (p < pasoActual) return poner(p, ahoraMs, n, salida, "fuerte → baja")
            return Decision(null, n, salida, "fuerte, pero ya en el mínimo")
        }

        // 5. Sube: sólo tras `espera` por debajo, de uno en uno y sin pasarse.
        if (error < -bandaAlta) {
            val desde = bajoDesdeMs ?: ahoraMs.also { bajoDesdeMs = it }
            val p = pasoActual + 1
            if (ahoraMs - desde >= esperaMs && ahoraMs - subidaMs >= intervaloMs) {
                if (p > pasoMax) return Decision(null, n, salida, "bajo, pero en el máximo de seguridad")
                if (n + f * dbDePaso(p) > objetivo + bandaBaja / 2) return Decision(null, n, salida, "bajo, pero subir se pasaría")
                subidaMs = ahoraMs
                return poner(p, ahoraMs, n, salida, "bajo → sube")
            }
            return Decision(null, n, salida, "bajo, esperando")
        }

        bajoDesdeMs = null
        return Decision(null, n, salida, "en zona")
    }

    private fun poner(p: Int, ahoraMs: Long, n: Double, salida: Double, motivo: String): Decision {
        pasoPuesto = p
        cambioPropioMs = ahoraMs
        return Decision(p, n, salida, motivo)
    }
}
