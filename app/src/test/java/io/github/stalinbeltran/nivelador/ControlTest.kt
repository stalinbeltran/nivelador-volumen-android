package io.github.stalinbeltran.nivelador

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.sin

/**
 * Los criterios del manifiesto (§7), contra un teléfono SIMULADO con la curva de
 * volumen MEDIDA en el Redmi 12 (diagnosticos/2026-12-06-v0.1.1.txt, altavoz) y
 * medidor que ve el volumen entero (pendiente 0,96 ≈ 1, calibración del mismo día).
 *
 * Esto prueba la LÓGICA. Que suene bien en el teléfono no lo prueba nada de aquí.
 */
class ControlTest {

    private val tablaRedmi = doubleArrayOf(-96.0, -60.0, -50.0, -41.0, -38.0, -33.0, -29.5, -25.5,
        -22.5, -19.0, -15.0, -11.6, -9.2, -6.5, -3.0, 0.0)

    /** Teléfono simulado: el paso tarda 200 ms en verse en la medida; tic de 150 ms.
     *  fReal: cuánto del volumen ve el medidor de verdad (1 altavoz; 0 = no lo ve). */
    private inner class Telefono(var paso: Int, val control: Control, val fReal: Double = 1.0) {
        var t = 0L
        var cambios = 0
        var maxPaso = paso
        private var pasoVisible = paso
        private var pasoVisibleDesde = 0L
        private var pendiente: Int? = null

        fun salida(contenido: Double) = contenido + tablaRedmi[pasoVisible]

        fun correr(segundos: Double, musica: Boolean = true, contenido: (Long) -> Double) {
            val fin = t + (segundos * 1000).toLong()
            while (t < fin) {
                if (pendiente != null && t - pasoVisibleDesde >= 200) { pasoVisible = pendiente!!; pendiente = null }
                val c = contenido(t)
                val medido = max(-96.0, c + fReal * tablaRedmi[pasoVisible])
                val d = control.paso(t, if (musica) medido else -96.0, musica, paso)
                d.paso?.let {
                    paso = it; cambios++; maxPaso = max(maxPaso, it)
                    pendiente = it; pasoVisibleDesde = t
                }
                t += 150
            }
        }

        /** El usuario pulsa el botón de volumen. */
        fun aMano(nuevo: Int) { paso = nuevo; pendiente = nuevo; pasoVisibleDesde = t }
    }

    private fun control(objetivo: Double = -45.0, intensidad: Int = 3, pasoMax: Int = 15,
                        onObjetivo: (Double) -> Unit = {}) =
        Control({ tablaRedmi[it] }, objetivo, intensidad, 1, pasoMax, 1.0, onObjetivo)

    @Test fun `un salto de +10 dB se corrige en menos de 1 s`() {
        val c = control()
        val tel = Telefono(10, c)
        tel.correr(5.0) { -30.0 }            // contenido -30 + paso 10 (-15) = -45 = objetivo
        assertEquals("en reposo no toca nada", 0, tel.cambios)
        val salto = tel.t
        var corregido: Long? = null
        while (tel.t - salto < 3000) {
            tel.correr(0.15) { -20.0 }
            if (corregido == null && tel.salida(-20.0) <= c.objetivo + c.bandaBaja) corregido = tel.t - salto
        }
        assertTrue("corregido en ${corregido} ms", corregido != null && corregido < 1000)
    }

    @Test fun `un pasaje 10 dB más bajo se sube en 2 a 4 s`() {
        for (intensidad in 2..5) {
            val c = control(intensidad = intensidad)
            val tel = Telefono(10, c)
            tel.correr(5.0) { -30.0 }
            val baja = tel.t
            var subido: Long? = null
            var primera: Long? = null
            while (tel.t - baja < 8000) {
                val antes = tel.cambios
                tel.correr(0.15) { -40.0 }
                if (primera == null && tel.cambios > antes) primera = tel.t - baja
                if (subido == null && tel.salida(-40.0) >= c.objetivo - c.bandaAlta) subido = tel.t - baja
            }
            assertTrue("intensidad $intensidad: no subió de golpe (primera subida a los $primera ms)", primera != null && primera >= 700)
            assertTrue("intensidad $intensidad: subido a los $subido ms", subido != null && subido in 700..4000)
        }
    }

    @Test fun `sin bombeo con la musica fluctuando dentro de la zona`() {
        val c = control()
        val tel = Telefono(10, c)
        // ±2,5 dB a 2 Hz (golpes) más ±1,5 dB lentos: dentro de la zona muerta
        tel.correr(30.0) { t -> -30.0 + 2.5 * sin(t / 1000.0 * 2 * Math.PI * 2) + 1.5 * sin(t / 1000.0 * 0.3) }
        assertEquals(0, tel.cambios)
    }

    @Test fun `en silencio no sube nada, y al volver la musica igual no cambia`() {
        val c = control()
        val tel = Telefono(10, c)
        tel.correr(3.0) { -30.0 }
        tel.correr(10.0) { -200.0 }          // silencio: el medidor en su suelo
        tel.correr(10.0, musica = false) { -200.0 }
        tel.correr(5.0) { -30.0 }
        assertEquals(0, tel.cambios)
    }

    @Test fun `nunca pasa del maximo de seguridad`() {
        val c = control(pasoMax = 11)
        val tel = Telefono(10, c)
        tel.correr(3.0) { -30.0 }
        tel.correr(30.0) { -55.0 }           // muy bajo: querría subir mucho
        assertTrue("llegó a ${tel.maxPaso}", tel.maxPaso <= 11)
        assertEquals(11, tel.paso)
    }

    @Test fun `nunca baja de pasoMin`() {
        val c = control()
        val tel = Telefono(10, c)
        tel.correr(3.0) { -30.0 }
        tel.correr(10.0) { 20.0 }            // absurdamente fuerte
        assertEquals(1, tel.paso)
    }

    @Test fun `un cambio a mano pasa a ser el objetivo y no se deshace`() {
        var guardado: Double? = null
        val c = control(onObjetivo = { guardado = it })
        val tel = Telefono(10, c)
        tel.correr(3.0) { -30.0 }
        tel.aMano(12)
        tel.correr(10.0) { -30.0 }
        assertEquals("no deshace el cambio", 12, tel.paso)
        assertEquals(0, tel.cambios)
        assertEquals(-30.0 + tablaRedmi[12], c.objetivo, 0.5)
        assertEquals(c.objetivo, guardado!!, 1e-9)
    }

    @Test fun `una salida cuyo volumen el medidor no ve no acaba en el minimo`() {
        // bluetooth con volumen absoluto, sin calibrar: el control cree f=1 y es 0
        val c = control(objetivo = -45.0)
        val tel = Telefono(10, c, fReal = 0.0)
        tel.correr(30.0) { -30.0 }
        assertTrue("se declaró ciego", c.ciego)
        assertEquals("devolvió el volumen de antes", 10, tel.paso)
        val cambios = tel.cambios
        tel.correr(20.0) { -30.0 }
        assertEquals("y ya no toca nada", cambios, tel.cambios)
    }

    @Test fun `el altavoz normal no se toma por ciego`() {
        val c = control()
        val tel = Telefono(10, c)
        for (i in 0 until 6) {                  // subidas y bajadas de verdad
            tel.correr(6.0) { -20.0 }
            tel.correr(6.0) { -35.0 }
        }
        assertTrue("se dio por ciego", !c.ciego)
        assertTrue("sólo ${tel.cambios} cambios", tel.cambios >= 6)
    }

    @Test fun `si el sistema no aplica la subida no la toma por un cambio a mano`() {
        var avisos = 0
        val c = control(onObjetivo = { avisos++ })
        val tel = Telefono(10, c)
        tel.correr(3.0) { -30.0 }
        // el sistema rechaza: el servicio lo detecta a los 400 ms y llama a noAplicado
        var t = tel.t
        val fin = t + 8000
        while (t < fin) {
            val d = c.paso(t, -40.0 + tablaRedmi[10], true, 10)
            if (d.paso != null) {
                val pedido = d.paso
                t += 400
                c.noAplicado(10)
                assertTrue(pedido != 10)
            } else t += 150
        }
        assertEquals("no adoptó un objetivo nuevo", 0, avisos)
        assertEquals(-45.0, c.objetivo, 1e-9)
    }

    @Test fun `cada ajuste lleva su evento para el historial`() {
        val c = control()
        val eventos = mutableListOf<Control.Evento>()
        var paso = 10; var t = 0L
        fun tic(cont: Double) {
            val d = c.paso(t, cont + tablaRedmi[paso], true, paso)
            if (d.evento != Control.Evento.NINGUNO) eventos += d.evento
            d.paso?.let { paso = it }
            t += 150
        }
        repeat(30) { tic(-30.0) }          // en zona: nada
        assertTrue(eventos.isEmpty())
        repeat(30) { tic(-20.0) }          // fuerte: BAJA
        assertEquals(Control.Evento.BAJA, eventos.first())
        repeat(60) { tic(-32.0) }          // baja el contenido: SUBE
        assertTrue(Control.Evento.SUBE in eventos)
        paso = 13; repeat(10) { tic(-32.0) } // a mano
        assertEquals(Control.Evento.MANUAL, eventos.last())
    }

    @Test fun `sus propios cambios no se toman por cambios a mano`() {
        var avisos = 0
        val c = control(onObjetivo = { avisos++ })
        val tel = Telefono(10, c)
        tel.correr(3.0) { -30.0 }
        tel.correr(5.0) { -20.0 }            // baja él
        assertTrue(tel.cambios > 0)
        assertEquals(0, avisos)
        assertEquals(-45.0, c.objetivo, 1e-9)
    }
}
