package io.github.stalinbeltran.nivelador

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.sin

/**
 * El caso del 2026-12-13: un vídeo con voz baja y luego un tramo de música que sube
 * de golpe. En el altavoz (el medidor ve el volumen entero), lo fuerte tiene que
 * bajarse enseguida, y el control NO puede quedarse parado.
 */
class EscenarioTest {
    private val tabla = doubleArrayOf(-96.0, -60.0, -50.0, -41.0, -38.0, -33.0, -29.5, -25.5,
        -22.5, -19.0, -15.0, -11.6, -9.2, -6.5, -3.0, 0.0)

    private class Resultado(val sobreMs: Long, val maxExceso: Double, val pasos: List<Int>)

    /** voz: contenido que fluctúa (sílabas) ~-50; música: sube de golpe (rampa de rampaMs). */
    private fun correr(c: Control, vozS: Double, musicaDb: Double, rampaMs: Long, musicaS: Double): Resultado {
        var paso = 10; var visible = 10; var pendiente: Int? = null; var desde = 0L
        var t = 0L
        var sobre = 0L; var maxEx = -99.0
        val pasos = mutableListOf<Int>()
        val finVoz = (vozS * 1000).toLong(); val fin = finVoz + (musicaS * 1000).toLong()
        while (t < fin) {
            if (pendiente != null && t - desde >= 200) { visible = pendiente!!; pendiente = null }
            val cont = if (t < finVoz) -50.0 + 6 * sin(t / 1000.0 * 2 * Math.PI * 3) + 3 * sin(t / 1000.0 * 0.7)
            else {
                val k = ((t - finVoz).toDouble() / rampaMs).coerceIn(0.0, 1.0)
                -50.0 + (musicaDb + 50.0) * k + 2 * sin(t / 1000.0 * 2 * Math.PI * 2)
            }
            val medido = max(-96.0, cont + tabla[visible])
            val d = c.paso(t, medido, true, paso)
            d.paso?.let { paso = it; pendiente = it; desde = t; pasos += it }
            if (t >= finVoz + 2000) {
                val ex = cont + tabla[visible] - (c.objetivo + c.bandaBaja)
                if (ex > 3) sobre += 150
                maxEx = max(maxEx, ex)
            }
            t += 150
        }
        return Resultado(sobre, maxEx, pasos)
    }

    private fun control() = Control({ tabla[it] }, -45.0, 3, 1, 15, 1.0)

    @Test fun `musica que entra de golpe tras voz baja se baja y el control sigue vivo`() {
        for (rampa in listOf(150L, 1000L, 2500L, 4000L)) {
            val c = control()
            val r = correr(c, vozS = 30.0, musicaDb = -25.0, rampaMs = rampa, musicaS = 30.0)
            println("rampa $rampa ms: pasos ${r.pasos} · más de 3 dB por encima de la banda ${r.sobreMs} ms · máx exceso ${"%.1f".format(r.maxExceso)} dB")
            assertTrue("rampa $rampa: más de 3 dB por encima durante ${r.sobreMs} ms (pasos ${r.pasos})", r.sobreMs <= 1500)
        }
    }
}
