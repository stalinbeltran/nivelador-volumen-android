package io.github.stalinbeltran.nivelador

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrazaTest {
    private fun m(ms: Long) = Muestra(ms, -30.0, -15.0, -30.0, -40.0, 4.0, 5.5, 10, true, 1.0, "altavoz", 150, null, "en zona, \"x\"")

    @Test fun `el anillo guarda las ultimas en orden y descarta las viejas`() {
        val t = Traza(5)
        for (i in 1..12L) t.anotar(m(i))
        assertEquals(listOf(8L, 9L, 10L, 11L, 12L), t.desde(0).map { it.ms })
        assertEquals(listOf(11L, 12L), t.desde(11).map { it.ms })
        assertEquals(12L, t.ultima()!!.ms)
    }

    @Test fun `el csv lleva cabecera y una linea por muestra sin romper columnas`() {
        val csv = Traza.csv(listOf(m(1), m(2)))
        val l = csv.trimEnd().lines()
        assertEquals(3, l.size)
        assertTrue(l[0].startsWith("hora,medido_db"))
        // Comas FUERA de comillas: el motivo lleva una coma y no puede partir la fila.
        fun columnas(x: String): Int { var n = 1; var dentro = false; for (ch in x) { if (ch == '"') dentro = !dentro else if (ch == ',' && !dentro) n++ }; return n }
        assertEquals(columnas(l[0]), columnas(l[1]))
    }
}
