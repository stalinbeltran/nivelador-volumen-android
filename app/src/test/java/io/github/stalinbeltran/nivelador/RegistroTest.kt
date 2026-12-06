package io.github.stalinbeltran.nivelador

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class RegistroTest {

    private fun ajuste(i: Int, tipo: String = "BAJA") =
        Ajuste(1_700_000_000_000L + i * 1000L, tipo, 10, 7, -35.2, -45.0, "altavoz", "fuerte → baja\tcon tab")

    /** Espera a que el hilo del registro termine lo encolado y devuelve el texto exportado. */
    private fun esperar(r: Registro): String {
        val l = CountDownLatch(1); var t = ""
        r.texto { t = it; l.countDown() }
        assertTrue(l.await(10, TimeUnit.SECONDS))
        return t
    }

    @Test fun `una linea va y vuelve igual`() {
        val a = ajuste(1)
        val b = Ajuste.de(a.linea())!!
        assertEquals(a.copy(motivo = "fuerte → baja con tab"), b) // el tab del motivo no rompe columnas
        assertEquals(Ajuste.de(a.copy(nivelDb = null).linea())!!.nivelDb, null)
    }

    @Test fun `una linea rota se ignora en vez de romper la lista`() {
        assertNull(Ajuste.de("1700000000000\tBAJA\t10"))
        assertNull(Ajuste.de("no\tes\tun\tajuste\tde\tverdad\tni\tde lejos"))
    }

    @Test fun `guarda, sobrevive a reabrir y los mas recientes van primero`() {
        val f = File(Files.createTempDirectory("reg").toFile(), "ajustes.tsv")
        val r = Registro(f)
        r.anotar(ajuste(1)); r.anotar(ajuste(2, "SUBE")); esperar(r)
        assertEquals("SUBE", r.recientes.value.first().tipo)
        val r2 = Registro(f) // como si la app se hubiera cerrado
        r2.cargar(); esperar(r2)
        assertEquals(2, r2.recientes.value.size)
        assertEquals("SUBE", r2.recientes.value.first().tipo)
    }

    @Test fun `no crece sin limite`() {
        val f = File(Files.createTempDirectory("reg").toFile(), "ajustes.tsv")
        val r = Registro(f)
        for (i in 0 until Registro.MAX + 50) r.anotar(ajuste(i))
        esperar(r)
        val n = f.readLines().size
        assertTrue("quedan $n líneas", n in Registro.QUEDAN..Registro.MAX)
        assertEquals("se queda con las más recientes", ajuste(Registro.MAX + 49).ms, Ajuste.de(f.readLines().last())!!.ms)
    }

    @Test fun `borrar deja el historial vacio`() {
        val f = File(Files.createTempDirectory("reg").toFile(), "ajustes.tsv")
        val r = Registro(f)
        r.anotar(ajuste(1)); r.borrar(); esperar(r)
        assertTrue(r.recientes.value.isEmpty())
        assertTrue(!f.exists() || f.readLines().isEmpty())
    }
}
