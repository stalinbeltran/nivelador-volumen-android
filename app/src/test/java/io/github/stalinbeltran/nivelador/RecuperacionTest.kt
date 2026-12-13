package io.github.stalinbeltran.nivelador

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** El servicio recupera el medidor si otro se lo quitó — pero no al Diagnóstico, y sin tira y afloja. */
class RecuperacionTest {
    @Test fun `tras fallar 1 s lo recrea, y no mas de una vez cada 10 s`() {
        val r = Recuperacion()
        var t = 0L
        val recreos = mutableListOf<Long>()
        while (t < 25_000) { if (r.tic(t, ok = false, diagnosticoLoTiene = false)) recreos += t; t += 150 }
        assertEquals(listOf(1050L, 11_100L, 21_150L), recreos)
        assertEquals(3, r.intentos)
    }

    @Test fun `con el Diagnostico abierto no se lo quita`() {
        val r = Recuperacion()
        var t = 0L
        while (t < 30_000) { assertFalse(r.tic(t, ok = false, diagnosticoLoTiene = true)); t += 150 }
        // Al cerrarlo, si sigue fallando, lo recupera enseguida (el fallo ya venía de antes).
        assertTrue(r.tic(t, ok = false, diagnosticoLoTiene = false))
    }

    @Test fun `un fallo suelto no recrea nada`() {
        val r = Recuperacion()
        var t = 0L
        while (t < 30_000) {
            val ok = (t / 150) % 5 != 0L        // falla 1 de cada 5 tics, nunca 1 s seguido
            assertFalse(r.tic(t, ok, false)); t += 150
        }
    }
}
