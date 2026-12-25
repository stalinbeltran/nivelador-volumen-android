package io.github.stalinbeltran.nivelador

import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp

/**
 * El nivelador, sin nada de Android: decide qué paso de volumen poner. Puro para
 * poder probarlo en la JVM contra los criterios del manifiesto (ControlTest).
 *
 * Dos números distintos, y confundirlos fue el fallo de v0.3 (2026-12-13):
 *
 *  - f = cuánto del volumen del sistema VE EL MEDIDOR. En el altavoz del Redmi,
 *    1 (calibración del 2026-12-06: pendiente 0,96). En un bluetooth con volumen
 *    absoluto, ~0: el auricular aplica el volumen y el medidor ve la señal antes.
 *  - lo que OYES siempre lleva el volumen entero: el paso baja lo que oyes aunque
 *    el medidor no lo vea.
 *
 *     contenido = medido − f · dB(paso)        (la música en sí)
 *     oyes      = contenido + dB(paso)
 *
 * Hasta v0.3 "oyes" era contenido + f·dB(paso): con f = 0 el volumen no cambiaba
 * nada en el modelo, y bajar no servía para nada.
 *
 *  - BAJA rápido: en cuanto lo que oyes pasa del objetivo + banda, salta de una vez
 *    al paso que lo deja dentro (puede ser más de uno).
 *  - SUBE despacio: sólo si lleva `espera` por debajo, y de uno en uno.
 *  - Zona muerta entre las dos bandas: ahí no se toca nada (contra el bombeo).
 *  - Puerta de ruido: con silencio, sin música o con el medidor cerca de su suelo
 *    (−96 dBFS), no se estima ni se sube nada.
 *  - Nunca pone un paso por encima de pasoMax ni por debajo de pasoMin.
 *  - Si el volumen cambia y no lo cambió él, es el usuario: ese nivel pasa a ser el
 *    objetivo (onObjetivo avisa para guardarlo).
 *  - Se comprueba a sí mismo, y NUNCA se para: tras cada bajada mira si el medidor
 *    la vio. Si f dice que debía verla y dos veces seguidas no la ve, pasa a f = 0
 *    (devolviendo el volumen que quitó por error) y SIGUE NIVELANDO; avisa con
 *    onModelo para que el servicio lo recuerde para esa salida. La dirección
 *    contraria (f = 0 → 1) NO la hace solo, sólo la avisa: hecha por error sube el
 *    volumen hasta el máximo de seguridad.
 *    Hasta v0.3 la primera rama era «se declara ciego y no toca nada más»: un
 *    nivelador parado que seguía pareciendo activo, justo lo contrario de lo que
 *    pide un ruido fuerte.
 */
class Control(
    /** dB del sistema para cada paso, en la salida actual (getStreamVolumeDb). */
    var dbDePaso: (Int) -> Double,
    var objetivo: Double = -40.0,
    var intensidad: Int = 3,       // 1 (suave) … 5 (fuerte)
    var pasoMin: Int = 1,
    var pasoMax: Int = 12,
    var f: Double = 1.0,           // cuánto del volumen ve el medidor
    private val onObjetivo: (Double) -> Unit = {},
    private val onModelo: (Double) -> Unit = {},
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
        private const val SOSPECHAS = 2         // comprobaciones seguidas contra f antes de cambiarlo
        const val F_VE = 0.5                    // f ≥ esto: el medidor ve el volumen
    }

    private class Comprobacion(
        val antes: Double, val sistemaDb: Double, val desdeMs: Long, val pasoPrevio: Int, val conF: Double,
    ) { var suma = 0.0; var suma2 = 0.0; var n = 0 }

    private var crudo: Double? = null           // lo medido, suavizado, sin compensar
    private var comprobando: Comprobacion? = null
    private var sospechas = 0
    private var pasoAntesDeSospechar: Int? = null

    /** La última comprobación de una bajada, en texto (para la pantalla «En vivo»). */
    var ultimaComprobacion: String = "ninguna todavía"
        private set
    /** Cuántas veces ha cambiado f solo desde que arrancó (cambio de salida incluido no). */
    var cambiosDeModelo = 0
        private set

    /** Lo que merece quedar en el historial (Registro). NINGUNO = tic normal. */
    enum class Evento { NINGUNO, BAJA, SUBE, MANUAL, MODELO }

    data class Decision(
        val paso: Int?, val contenidoDb: Double?, val salidaDb: Double?, val motivo: String,
        val evento: Evento = Evento.NINGUNO,
    )

    private var nivel: Double? = null          // contenido estimado (dB)
    /** Sólo para el registro del objetivo: el nivel en uso y cuándo se midió (−1 = nunca).
     *  Nada decide con esto; un nivel viejo es la huella del «baja sin audio». */
    val nivelActual: Double? get() = nivel
    var nivelMedidoMs = -1L
        private set
    private var ultimoMs = -1L
    private var pasoPuesto: Int? = null        // el último que puse YO (o el que adopté)
    private var cambioPropioMs = Long.MIN_VALUE / 2
    private var bajoDesdeMs: Long? = null
    private var subidaMs = Long.MIN_VALUE / 2

    private fun mezcla(a: Double, b: Double) = a + (b - a) * (intensidad.coerceIn(1, 5) - 1) / 4.0
    val bandaBaja get() = mezcla(6.0, 2.0)     // oyes > objetivo + esto → baja
    val bandaAlta get() = mezcla(8.0, 3.0)     // oyes < objetivo − esto → (espera) sube
    val esperaMs get() = mezcla(2000.0, 800.0).toLong()
    val intervaloMs get() = mezcla(1500.0, 600.0).toLong()

    /** Lo que oirías con `paso`, según el nivel estimado del contenido. */
    fun salidaCon(paso: Int): Double? = nivel?.let { it + dbDePaso(paso) }

    /** Qué está comprobando ahora, en texto. */
    fun comprobandoTexto(ahoraMs: Long): String = comprobando?.let {
        String.format(Locale.ROOT, "mirando si se ve la bajada de %.1f dB (%d ms)", it.sistemaDb, ahoraMs - it.desdeMs)
    } ?: "nada"

    /** Desde cuándo lleva por debajo esperando para subir (null = no espera). */
    fun bajoDesde(): Long? = bajoDesdeMs

    /** Olvida el estado (al pausar o reanudar): no se mezclan niveles viejos. */
    fun reiniciar() {
        nivel = null; ultimoMs = -1L; pasoPuesto = null; bajoDesdeMs = null
        crudo = null; comprobando = null; sospechas = 0; pasoAntesDeSospechar = null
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
            // Lo que hubiera a medias se mide sobre un volumen que ya no es: se descarta.
            comprobando = null; sospechas = 0; pasoAntesDeSospechar = null
            cambioPropioMs = ahoraMs // la medida tarda en reflejar el cambio: también hay que asentar
            val n = nivel
            if (n != null) {
                objetivo = (n + dbDePaso(pasoActual)).coerceIn(OBJETIVO_MIN, OBJETIVO_MAX)
                onObjetivo(objetivo)
                return Decision(null, n, objetivo, "cambio a mano → nuevo objetivo", Evento.MANUAL)
            }
            return Decision(null, null, null, "cambio a mano (sin nivel aún)", Evento.MANUAL)
        }

        // 2. Puerta: sin música, en silencio o asentando, no se estima nada.
        if (!musica) { bajoDesdeMs = null; return Decision(null, nivel, salidaCon(pasoActual), "sin música (Android dice que no suena nada)") }
        if (medidoDb <= PISO_DB) { bajoDesdeMs = null; return Decision(null, nivel, salidaCon(pasoActual), "silencio (medido ≤ ${PISO_DB.toInt()} dB)") }
        if (ahoraMs - cambioPropioMs < ASENTAR_MS) return Decision(null, nivel, salidaCon(pasoActual), "asentando tras un cambio")

        // 2b. ¿El medidor vio la última bajada como decía f?
        val cr0 = crudo
        crudo = if (cr0 == null) medidoDb else cr0 + (medidoDb - cr0) * (1 - exp(-dt / 0.5))
        comprobar(ahoraMs, medidoDb, pasoActual)?.let { return it }

        // 3. Nivel del contenido: sube rápido, baja despacio.
        val c = medidoDb - f * dbDePaso(pasoActual)
        val n0 = nivel
        val n = if (n0 == null) c else {
            val tau = if (c > n0) TAU_SUBIDA_S else TAU_BAJADA_S
            n0 + (c - n0) * (1 - exp(-dt / tau))
        }
        nivel = n
        nivelMedidoMs = ahoraMs
        val salida = n + dbDePaso(pasoActual)
        val error = salida - objetivo

        // 4. Baja: de una vez, al paso más alto que deja lo que oyes dentro de la banda.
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
            while (p > pasoMin && tamano + dbDePaso(p) > objetivo + bandaBaja / 2 &&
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
                if (p > pasoMax) return Decision(null, n, salida, "bajo, pero en el máximo de seguridad (paso $pasoMax)")
                if (n + dbDePaso(p) > objetivo + bandaBaja / 2) return Decision(null, n, salida, "bajo, pero subir se pasaría")
                subidaMs = ahoraMs
                return poner(p, pasoActual, ahoraMs, n, salida, "bajo → sube", medidoDb)
            }
            return Decision(null, n, salida, "bajo, esperando para subir")
        }

        bajoDesdeMs = null
        return Decision(null, n, salida, "en zona")
    }

    /** Cierra la comprobación pendiente si ya toca. Devuelve una decisión si cambia de modelo. */
    private fun comprobar(ahoraMs: Long, medidoDb: Double, pasoActual: Int): Decision? {
        val k = comprobando ?: return null
        val t = ahoraMs - k.desdeMs
        if (t < ASENTAR_MS + VENTANA_MS) { k.suma += medidoDb; k.suma2 += medidoDb * medidoDb; k.n++; return null }
        comprobando = null
        if (k.n < 3) return null
        val media = k.suma / k.n
        val dispersion = kotlin.math.sqrt(maxOf(0.0, k.suma2 / k.n - media * media))
        val visto = media - k.antes
        val r = visto / k.sistemaDb          // 1 = lo vio entero, 0 = no lo vio
        val esperaVer = k.conF >= F_VE
        if (!esperaVer) {
            // Con f = 0 sólo se AVISA si el medidor sí vio la bajada; no se cambia solo.
            // Pasar a f = 1 por error en un bluetooth corre el objetivo hacia arriba y
            // SUBE el volumen hasta el máximo de seguridad (ModeloTest, 2026-12-13: con
            // golpes a ~1 Hz la comprobación se sincroniza con el ritmo y «ve» bajadas
            // que no existen). Lo decide el usuario: «Olvidar el f detectado» o calibrar.
            val vio = r > 0.7 && dispersion < 0.5 * abs(k.sistemaDb)
            ultimaComprobacion = String.format(Locale.ROOT,
                "bajé %.1f dB; el medidor vio %.1f dB (%.0f %%, dispersión %.1f dB) → %s", k.sistemaDb, visto, 100 * r, dispersion,
                if (vio) "¿SÍ lo ve? Con f = 0 no debería: si se repite, «Olvidar el f detectado» o calibra" else "como esperaba (f = 0)")
            return null
        }
        val contra = r < 0.3
        ultimaComprobacion = String.format(Locale.ROOT,
            "bajé %.1f dB; el medidor vio %.1f dB (%.0f %%, dispersión %.1f dB) → %s", k.sistemaDb, visto, 100 * r, dispersion,
            if (contra) "NO lo vio (${sospechas + 1}/$SOSPECHAS)" else "como esperaba")
        if (!contra) { sospechas = 0; pasoAntesDeSospechar = null; return null }
        if (sospechas == 0) pasoAntesDeSospechar = k.pasoPrevio
        sospechas++
        if (sospechas < SOSPECHAS) return null
        return cambiarModelo(0.0, ahoraMs, pasoActual)
    }

    /**
     * Cambia f y SIGUE. El objetivo se corre lo justo para que, en el paso en que se
     * queda, el error sea el mismo que con el modelo de antes: el objetivo se fijó (a
     * mano, casi siempre) con el modelo viejo, y en ese paso es lo que el usuario oía.
     */
    private fun cambiarModelo(fNuevo: Double, ahoraMs: Long, pasoActual: Int): Decision {
        val fViejo = f
        // Si no veía el volumen, las bajadas de la sospecha fueron a ciegas: se devuelven.
        val volver = if (fViejo >= F_VE) pasoAntesDeSospechar?.takeIf { it != pasoActual && it <= pasoMax } else null
        val ref = volver ?: pasoActual
        objetivo = (objetivo + (fViejo - fNuevo) * dbDePaso(ref)).coerceIn(OBJETIVO_MIN, OBJETIVO_MAX)
        f = fNuevo
        cambiosDeModelo++
        sospechas = 0; pasoAntesDeSospechar = null; comprobando = null
        nivel = null; crudo = null; bajoDesdeMs = null
        onObjetivo(objetivo)
        onModelo(fNuevo)
        val que = if (fNuevo < F_VE) "el medidor NO ve el volumen en esta salida: sigo con f = 0"
        else "el medidor SÍ ve el volumen en esta salida: sigo con f = 1"
        if (volver != null) {
            pasoPuesto = volver; cambioPropioMs = ahoraMs
            return Decision(volver, null, null, "$que (devuelvo el paso $volver)", Evento.MODELO)
        }
        cambioPropioMs = ahoraMs
        return Decision(null, null, null, que, Evento.MODELO)
    }

    private fun poner(p: Int, desde: Int, ahoraMs: Long, n: Double, salida: Double, motivo: String, medidoDb: Double): Decision {
        pasoPuesto = p
        cambioPropioMs = ahoraMs
        val sistema = dbDePaso(p) - dbDePaso(desde)
        // "Antes", sesgado a NO cambiar de modelo. Si f dice que se verá: lo más alto
        // entre lo suavizado y lo de ahora (una bajada se dispara porque la música
        // acaba de subir, y lo suavizado va por detrás; con sólo eso el altavoz normal
        // se daba por ciego: ControlTest). Si f dice que no se verá: lo medido AHORA;
        // lo suavizado va por detrás del salto que disparó la bajada, y con él la
        // bajada nunca «se veía» y no se volvía jamás a f = 1 (ModeloTest, 2026-12-13).
        val c = crudo ?: medidoDb
        val antes = if (f >= F_VE) maxOf(c, medidoDb) else medidoDb
        // Sólo se comprueban las BAJADAS de cierto tamaño: son las que, mal leídas,
        // acaban en el mínimo; y por debajo de 2 dB no se distingue de la música.
        comprobando = if (sistema <= -2.0) Comprobacion(antes, sistema, ahoraMs, desde, f) else null
        return Decision(p, n, salida, motivo, if (p < desde) Evento.BAJA else Evento.SUBE)
    }
}
