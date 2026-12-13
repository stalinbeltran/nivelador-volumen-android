package io.github.stalinbeltran.nivelador

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Lo que el servicio enseña a la pantalla, al atajo y a la notificación (mismo proceso).
 * Desde v0.4 lleva TODO lo que el control usa para decidir: la pantalla «En vivo» lo
 * enseña entero, para que nada de lo que decide el volumen quede escondido.
 */
data class Vivo(
    val corriendo: Boolean = false,
    val pausado: Boolean = false,
    val medidoDb: Double? = null,     // lo que mide el Visualizer ahora
    val contenidoDb: Double? = null,  // la música sin el volumen
    val salidaDb: Double? = null,     // contenido + volumen: lo que oyes (estimado)
    val paso: Int = 0,
    val motivo: String = "",
    val midiendo: Boolean = false,    // false = con música, el medidor lleva rato en cero
    val salida: String = "",          // altavoz, bluetooth…
    val f: Double = 1.0,
    val error: String? = null,

    // ---- v0.4: el detalle, para «En vivo» ----
    val salidaDetalle: String = "",          // tipo · producto · id de la salida que se usa
    val salidaSupuesta: Boolean = false,     // Android no dijo a dónde va el audio
    val rutasMedia: List<String> = emptyList(),       // a dónde manda Android la música AHORA
    val salidasConectadas: List<String> = emptyList(), // todas las salidas que hay
    val fFuente: String = "",                // de dónde sale f: detectado, calibrado o supuesto
    val tablaDb: List<Double> = emptyList(), // dB de cada paso en esta salida
    val tablaFuente: String = "",
    val musicaActiva: Boolean = false,       // AudioManager.isMusicActive
    val visualizerCodigo: Int = 0,           // 0 = SUCCESS
    val ticMs: Long = 0,                     // tiempo real entre tics (150 si nadie lo frena)
    val ticMaxMs: Long = 0,                  // el peor de los últimos ~10 s
    val tics: Long = 0,
    val desdeMs: Long = 0,                   // cuándo arrancó el servicio (epoch)
    val objetivoDb: Double? = null,
    val bandaBaja: Double = 0.0,
    val bandaAlta: Double = 0.0,
    val intensidad: Int = 0,
    val pasoMin: Int = 0,
    val pasoMax: Int = 0,
    val pasoMaxSistema: Int = 0,
    val comprobando: String = "",
    val ultimaComprobacion: String = "",
    val cambiosDeModelo: Int = 0,
    val esperandoSubirMs: Long? = null,
    val ultimoAjuste: String = "",           // el último cambio de volumen, con hora
    // v0.4.7: el medidor sólo lo lee el último que lo pidió (ver Medidor.kt)
    val diagnosticoTieneMedidor: Boolean = false,
    val recuperacionesMedidor: Int = 0,      // veces que el servicio recreó su Visualizer
    val notaMedidor: String = "",            // qué pasó la última vez que falló
)

object Estado {
    val vivo = MutableStateFlow(Vivo())
    val flujo: StateFlow<Vivo> get() = vivo
}
