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
 *  - Se comprueba a sí mismo: si tras bajar el volumen lo medido no baja (una salida
 *    cuyo volumen el medidor no ve, p. ej. bluetooth con volumen absoluto sin
 *    calibrar), con f=1 seguiría bajando hasta el mínimo. Dos bajadas así seguidas
 *    → se declara CIEGO, devuelve el paso de antes y no toca nada más hasta reiniciar.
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
        // Un cambio que no se refleja en este tiempo, no fue mío. Mayor que la
        // comprobación del servicio (400 ms), que avisa con noAplicado si no se aplicó.
        private const val PROPIO_MS = 900L
        const val OBJETIVO_MIN = -80.0
        const val OBJETIVO_MAX = -10.0
        private const val MAX_SALTO_DB = 12.0   // una bajada no quita más que esto de una vez
        private const val VENTANA_MS = 700L     // tras asentar, lo que se promedia para comprobar
        private const val SOSPECHAS_CIEGO = 2
    }

    private class Comprobacion(val antes: Double, val esperado: Double, val desdeMs: Long, val pasoPrevio: Int) {
        var suma = 0.0; var n = 0
    }
    private var crudo: Double? = null           // lo medido, suavizado, sin compensar
    private var comprobando: Comprobacion? = null
    private var sospechas = 0
    private var pasoAntesDeSospechar: Int? = null
    var ciego = false
        private set

    /** Lo que merece quedar en el historial (Registro). NINGUNO = tic normal. */
    enum class Evento { NINGUNO, BAJA, SUBE, MANUAL, CIEGO }

    data class Decision(
        val paso: Int?, val contenidoDb: Double?, val salidaDb: Double?, val motivo: String,
        val evento: Evento = Evento.NINGUNO,
    )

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
        crudo = null; comprobando = null; sospechas = 0; pasoAntesDeSospechar = null; ciego = false
    }

    /** El servicio pidió un paso y el sistema dejó otro (p. ej. el aviso de volumen seguro). */
    fun noAplicado(pasoReal: Int) {
        pasoPuesto = pasoReal
        comprobando = null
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
                objetivo = (n + f * dbDePaso(pasoActual)).coerceIn(OBJETIVO_MIN, OBJETIVO_MAX)
                onObjetivo(objetivo)
                return Decision(null, n, objetivo, "cambio a mano → nuevo objetivo", Evento.MANUAL)
            }
            return Decision(null, null, null, "cambio a mano (sin nivel aún)", Evento.MANUAL)
        }

        // 2. Puerta: sin música, en silencio o asentando, no se estima nada.
        if (!musica) { bajoDesdeMs = null; return Decision(null, nivel, salidaCon(pasoActual), "sin música") }
        if (medidoDb <= PISO_DB) { bajoDesdeMs = null; return Decision(null, nivel, salidaCon(pasoActual), "silencio") }
        if (ahoraMs - cambioPropioMs < ASENTAR_MS) return Decision(null, nivel, salidaCon(pasoActual), "asentando")

        if (ciego) return Decision(null, nivel, null, "⚠ el medidor no ve el volumen en esta salida: calibra (Diagnóstico)")

        // 2b. ¿El último cambio propio se vio en la medida?
        val cr0 = crudo
        crudo = if (cr0 == null) medidoDb else cr0 + (medidoDb - cr0) * (1 - exp(-dt / 0.5))
        comprobando?.let { k ->
            val t = ahoraMs - k.desdeMs
            if (t < ASENTAR_MS + VENTANA_MS) { k.suma += medidoDb; k.n++ }
            else {
                comprobando = null
                if (k.n >= 3) {
                    val visto = k.suma / k.n - k.antes
                    if (kotlin.math.abs(visto) < 0.3 * kotlin.math.abs(k.esperado)) {
                        if (sospechas == 0) pasoAntesDeSospechar = k.pasoPrevio
                        sospechas++
                    } else { sospechas = 0; pasoAntesDeSospechar = null }
                    if (sospechas >= SOSPECHAS_CIEGO) {
                        ciego = true
                        val volver = pasoAntesDeSospechar
                        if (volver != null && volver != pasoActual) {
                            pasoPuesto = volver; cambioPropioMs = ahoraMs
                            return Decision(volver, nivel, null, "⚠ el medidor no ve el volumen en esta salida: vuelvo a $volver y paro", Evento.CIEGO)
                        }
                        return Decision(null, nivel, null, "⚠ el medidor no ve el volumen en esta salida: paro", Evento.CIEGO)
                    }
                }
            }
        }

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
            // Hasta saber si la bajada anterior se vio, no se baja más: si no, cada
            // bajada pisaría la comprobación de la anterior y nunca se completaría.
            if (comprobando != null) return Decision(null, n, salida, "fuerte, comprobando la bajada anterior")
            val tamano = maxOf(n, c)
            var p = pasoActual - 1
            while (p > pasoMin && tamano + f * dbDePaso(p) > objetivo + bandaBaja / 2 &&
                dbDePaso(pasoActual) - dbDePaso(p - 1) <= MAX_SALTO_DB) p--
            p = p.coerceIn(pasoMin, pasoMax)
            if (p < pasoActual) return poner(p, pasoActual, ahoraMs, n, salida, "fuerte → baja", medidoDb)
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
                return poner(p, pasoActual, ahoraMs, n, salida, "bajo → sube", medidoDb)
            }
            return Decision(null, n, salida, "bajo, esperando")
        }

        bajoDesdeMs = null
        return Decision(null, n, salida, "en zona")
    }

    private fun poner(p: Int, desde: Int, ahoraMs: Long, n: Double, salida: Double, motivo: String, medidoDb: Double): Decision {
        pasoPuesto = p
        cambioPropioMs = ahoraMs
        val esperado = f * (dbDePaso(p) - dbDePaso(desde))
        // "Antes" = lo más alto entre lo suavizado y lo de ahora: una bajada se dispara
        // porque la música acaba de subir, y lo suavizado va por detrás (con sólo eso,
        // el altavoz normal se daba por ciego: ControlTest). Sesgado a NO sospechar.
        val antes = maxOf(crudo ?: medidoDb, medidoDb)
        // Sólo se comprueban las BAJADAS: son las que, sin verse, acaban en el mínimo.
        comprobando = if (esperado <= -2.0) Comprobacion(antes, esperado, ahoraMs, desde) else null
        return Decision(p, n, salida, motivo, if (p < desde) Evento.BAJA else Evento.SUBE)
    }
}
