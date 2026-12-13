package io.github.stalinbeltran.nivelador

/**
 * El medidor (Visualizer de la sesión 0) lo puede LEER sólo uno a la vez.
 *
 * Android deja crear varios sobre la mezcla global, pero comparten un único efecto y
 * sólo el último en llegar tiene el control; los demás reciben INVALID_OPERATION al
 * pedir la medida. Leído en AOSP (frameworks/av, rama main, 2026-12-13):
 * `EffectBase::addHandle` da el control al handle nuevo de igual prioridad, y
 * `EffectHandle::command` rechaza todo menos GET_PARAM a quien no lo tiene; la medida
 * es `VISUALIZER_CMD_MEASURE` (frameworks/base, jni/audioeffect/Visualizer.cpp).
 *
 * Lo que costó (2026-12-13): la pantalla de Diagnóstico se quedó 3 h abierta en segundo
 * plano con su propio Visualizer, y el nivelador, encendido, no midió nada en ese rato:
 * leía «silencio» y no bajó un tramo de música fuerte.
 */
object Medidor {
    /** La pantalla de Diagnóstico tiene ahora su propio Visualizer (y por tanto el control). */
    @Volatile var diagnosticoLoTiene = false
}

/**
 * ¿Recrea el servicio su Visualizer? Sólo si lleva `trasMs` fallando, nadie de ESTE
 * proceso lo tiene a propósito (el Diagnóstico), y no lo intentó hace menos de `cadaMs`
 * (otra app que también lo reclame acabaría en un tira y afloja cada tic).
 * Recrearlo lo pone el último: recupera el control.
 */
class Recuperacion(private val trasMs: Long = 1000, private val cadaMs: Long = 10_000) {
    private var fallandoDesde: Long? = null
    private var ultimoIntento = Long.MIN_VALUE / 2
    var intentos = 0
        private set

    fun tic(ahoraMs: Long, ok: Boolean, diagnosticoLoTiene: Boolean): Boolean {
        if (ok) { fallandoDesde = null; return false }
        val desde = fallandoDesde ?: ahoraMs.also { fallandoDesde = it }
        if (diagnosticoLoTiene) return false
        if (ahoraMs - desde < trasMs || ahoraMs - ultimoIntento < cadaMs) return false
        ultimoIntento = ahoraMs
        intentos++
        return true
    }
}
