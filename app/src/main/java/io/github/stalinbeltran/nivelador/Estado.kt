package io.github.stalinbeltran.nivelador

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Lo que el servicio enseña a la pantalla, al atajo y a la notificación (mismo proceso). */
data class Vivo(
    val corriendo: Boolean = false,
    val pausado: Boolean = false,
    val medidoDb: Double? = null,     // lo que mide el Visualizer ahora
    val contenidoDb: Double? = null,  // la música sin el volumen
    val salidaDb: Double? = null,     // contenido + volumen: lo que se nivela
    val paso: Int = 0,
    val motivo: String = "",
    val midiendo: Boolean = false,    // false = con música, el medidor lleva rato en cero
    val salida: String = "",          // altavoz, bluetooth…
    val f: Double = 1.0,
    val error: String? = null,
)

object Estado {
    val vivo = MutableStateFlow(Vivo())
    val flujo: StateFlow<Vivo> get() = vivo
}
