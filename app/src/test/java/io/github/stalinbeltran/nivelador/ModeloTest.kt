package io.github.stalinbeltran.nivelador

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.sin

/**
 * v0.4 (2026-12-13): el control NUNCA se para. Si el medidor no ve el volumen
 * (bluetooth con volumen absoluto) pasa a f = 0 y sigue bajando lo fuerte; si lo
 * ve y creía que no, vuelve a f = 1. Hasta v0.3, el primer caso dejaba el nivelador
 * quieto y con aspecto de activo: «está funcionando y no lo regula».
 */
class ModeloTest {
    private val tabla = doubleArrayOf(-96.0, -60.0, -50.0, -41.0, -38.0, -33.0, -29.5, -25.5,
        -22.5, -19.0, -15.0, -11.6, -9.2, -6.5, -3.0, 0.0)

    /** Teléfono simulado. fReal = lo que ve el medidor; lo que OYES lleva siempre el paso entero. */
    private inner class Tel(var paso: Int, val c: Control, val fReal: Double) {
        var t = 0L; var cambios = 0; var minPaso = paso
        private var visible = paso; private var desde = 0L; private var pend: Int? = null
        fun oyes(cont: Double) = cont + tabla[visible]
        fun correr(s: Double, cont: (Long) -> Double) {
            val fin = t + (s * 1000).toLong()
            while (t < fin) {
                if (pend != null && t - desde >= 200) { visible = pend!!; pend = null }
                val d = c.paso(t, max(-96.0, cont(t) + fReal * tabla[visible]), true, paso)
                d.paso?.let { paso = it; pend = it; desde = t; cambios++; minPaso = minOf(minPaso, it) }
                t += 150
            }
        }
        fun aMano(n: Int) { paso = n; pend = n; desde = t }
        /** ms que lo que OYES pasa más de `margen` dB por encima de objetivo+banda. */
        fun fuerteMs(s: Double, margen: Double, cont: (Long) -> Double): Long {
            var ms = 0L; val fin = t + (s * 1000).toLong()
            while (t < fin) {
                correr(0.15, cont)
                if (oyes(cont(t)) > c.objetivo + c.bandaBaja + margen) ms += 150
            }
            return ms
        }
    }

    @Test fun `bluetooth sin calibrar - detecta que no ve el volumen y SIGUE bajando lo fuerte`() {
        val modelos = mutableListOf<Double>()
        // Objetivo de partida = lo que el modelo equivocado cree que oyes: en zona, quieto.
        val c = Control({ tabla[it] }, -30.0, 3, 1, 15, 1.0, onModelo = { modelos += it })
        val tel = Tel(9, c, fReal = 0.0)
        tel.correr(5.0) { -30.0 }
        assertEquals("quieto antes de nada", 0, tel.cambios)
        tel.aMano(10)                                   // el usuario fija SU nivel, con el modelo equivocado
        tel.correr(5.0) { -30.0 }
        assertTrue("aún sin cambiar de modelo", modelos.isEmpty())
        val objetivoFijado = c.objetivo
        tel.correr(20.0) { -20.0 }                      // la música sube 10 dB
        assertEquals("cambió a f = 0", listOf(0.0), modelos)
        assertEquals(0.0, c.f, 1e-9)
        assertTrue("objetivo corrido con el volumen (${objetivoFijado} → ${c.objetivo})", c.objetivo < objetivoFijado)
        // Y lo que importa: después, un salto de +10 dB más se baja enseguida.
        val fuerte = tel.fuerteMs(20.0, 3.0) { -10.0 }
        assertTrue("con f = 0, lo fuerte duró $fuerte ms por encima", fuerte <= 1500)
        assertTrue("acabó en el mínimo (${tel.minPaso})", tel.minPaso > 1)
        assertEquals("y no cambia más de modelo", 1, c.cambiosDeModelo)
    }

    @Test fun `bluetooth calibrado con f = 0 - baja lo fuerte y no va al minimo`() {
        // Hasta v0.3, con f = 0 bajar no cambiaba nada en el modelo: bajaba hasta el mínimo.
        val c = Control({ tabla[it] }, -45.0, 3, 1, 15, 0.0)
        val tel = Tel(10, c, fReal = 0.0)
        tel.correr(5.0) { -30.0 }                       // oyes −30 + (−15) = −45 = objetivo
        assertEquals("en reposo no toca nada", 0, tel.cambios)
        val fuerte = tel.fuerteMs(10.0, 3.0) { -18.0 }  // +12 dB
        assertTrue("fuerte $fuerte ms", fuerte <= 1500)
        assertTrue("bajó al mínimo (${tel.minPaso})", tel.minPaso >= 5)
        val ahora = tel.oyes(-18.0)
        assertTrue("oyes $ahora, objetivo ${c.objetivo}", ahora in (c.objetivo - c.bandaAlta - 1)..(c.objetivo + c.bandaBaja + 1))
        assertEquals(0, c.cambiosDeModelo)
    }

    @Test fun `creia f = 0 en el altavoz - no vuelve solo a f = 1, lo avisa y sigue bajando lo fuerte`() {
        // Volver solo a f = 1 es peligroso (en un bluetooth subiría hasta el máximo):
        // se avisa en «última comprobación» y lo decide el usuario.
        val modelos = mutableListOf<Double>()
        val c = Control({ tabla[it] }, -45.0, 3, 1, 15, 0.0, onModelo = { modelos += it })
        val tel = Tel(10, c, fReal = 1.0)
        var avisado = false
        tel.correr(5.0) { -30.0 }
        for (i in 0 until 4) {
            tel.correr(6.0) { -30.0 }
            val antes = tel.cambios
            val pasoAntes = tel.paso
            tel.correr(1.0) { -15.0 }                   // +15 dB de golpe
            assertTrue("vuelta $i: no reaccionó en 1 s", tel.cambios > antes && tel.paso < pasoAntes)
            tel.correr(5.0) { -15.0 }
            if (c.ultimaComprobacion.contains("SÍ lo ve")) avisado = true
        }
        assertTrue("no cambió de modelo solo", modelos.isEmpty())
        assertTrue("lo avisó: ${c.ultimaComprobacion}", avisado)
    }

    @Test fun `la musica real en el altavoz no cambia de modelo`() {
        val casos = mapOf<String, (Long) -> Double>(
            "golpes ±8 dB, sube/baja cada 8 s" to { t -> (if ((t / 8000) % 2 == 0L) -22.0 else -38.0) + 8 * sin(t / 1000.0 * 2 * Math.PI) },
            "crescendo 3 dB/s" to { t -> -45.0 + 3.0 * ((t % 12000) / 1000.0) },
            "crescendo 2 dB/s" to { t -> -45.0 + 2.0 * ((t % 15000) / 1000.0) },
            "golpes ±10 dB a 0,7 Hz" to { t -> -20.0 + 10 * sin(t / 1000.0 * 2 * Math.PI * 0.7) },
        )
        for ((nombre, cont) in casos) {
            val c = Control({ tabla[it] }, -45.0, 3, 1, 15, 1.0)
            Tel(10, c, 1.0).correr(120.0, cont)
            assertEquals("$nombre (altavoz): cambió de modelo", 0, c.cambiosDeModelo)
            // Y al revés: un bluetooth bien detectado (f = 0) no vuelve a f = 1 por la música.
            val b = Control({ tabla[it] }, -60.0, 3, 1, 15, 0.0)
            Tel(10, b, 0.0).correr(120.0, cont)
            assertEquals("$nombre (bluetooth f = 0): cambió de modelo", 0, b.cambiosDeModelo)
        }
    }
}
