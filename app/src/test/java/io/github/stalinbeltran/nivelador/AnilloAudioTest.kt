package io.github.stalinbeltran.nivelador

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AnilloAudioTest {
    // 1000 Hz para que 1 ms = 1 muestra; cada muestra vale su índice (mod 32767).
    private fun lleno(a: AnilloAudio, segundos: Int, t0: Long) {
        var k = 0
        for (s in 0 until segundos * 10) { // bloques de 100 ms
            val b = ShortArray(100) { ((k + it) % 32767).toShort() }
            k += 100
            a.escribir(b, 100, t0 + (s + 1) * 100L - 1)
        }
    }

    @Test fun `el recorte alrededor de una marca da las muestras de esa ventana`() {
        val a = AnilloAudio(1000, 10)
        lleno(a, 5, 0) // muestras 0..4999, la última sonó en t=4999
        val r = a.recorte(1000, 1999)
        assertEquals(1000, r.size)
        assertEquals(1000, r.first().toInt())
        assertEquals(1999, r.last().toInt())
    }

    @Test fun `lo que ya salió del anillo no se inventa`() {
        val a = AnilloAudio(1000, 2)       // caben 2 s
        lleno(a, 5, 0)
        val r = a.recorte(0, 4999)          // pide 5 s, sólo quedan los 2 últimos
        assertEquals(2000, r.size)
        assertEquals(3000, r.first().toInt())
    }

    @Test fun `una ventana que acaba en el futuro se corta en lo grabado`() {
        val a = AnilloAudio(1000, 10)
        lleno(a, 3, 0)
        assertEquals(1000, a.recorte(2000, 9000).size)
        assertEquals(0, AnilloAudio(1000, 1).recorte(0, 100).size)
    }

    @Test fun `el wav lleva cabecera de 44 bytes y el nivel sale en dBFS`() {
        val pcm = ShortArray(160) { if (it % 2 == 0) 16384 else -16384 }
        val w = AnilloAudio.wav(pcm, 16000)
        assertEquals(44 + 320, w.size)
        assertEquals("RIFF", String(w, 0, 4)); assertEquals("WAVE", String(w, 8, 4))
        val db = AnilloAudio.nivelDb(pcm, pcm.size)
        assertTrue("media escala ≈ −6 dBFS, sale $db", db > -6.1 && db < -5.9)
        assertEquals(AnilloAudio.SUELO_DB, AnilloAudio.nivelDb(ShortArray(10), 10), 0.0)
    }
}
