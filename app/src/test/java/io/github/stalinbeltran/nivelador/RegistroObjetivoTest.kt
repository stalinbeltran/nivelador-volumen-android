package io.github.stalinbeltran.nivelador

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.GZIPInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RegistroObjetivoTest {
    private val DIA = 86_400_000L
    private val T0 = 1_766_000_000_000L
    private fun dir() = File(Files.createTempDirectory("ro").toFile(), "registro-objetivo")
    /** Además de leer, espera a que se escriba lo encolado. */
    private fun todo(r: RegistroObjetivo): List<String> {
        val b = ByteArrayOutputStream(); r.comprimirEn(b)
        return GZIPInputStream(b.toByteArray().inputStream()).bufferedReader().readLines()
    }
    private fun muestra(ms: Long) = Muestra(ms, -40.0, -25.0, -40.0, -40.0, 4.0, 5.5, 10, true, 1.0, "altavoz", 150, "MANUAL", "x")

    @Test fun `json bien formado, tambien con comillas, saltos y numeros imposibles`() {
        assertEquals("""{"a":1,"b":-39.60,"c":null,"d":"di \"hola\"\u000a\\","e":[true,"x"],"f":null}""",
            RegistroObjetivo.json(linkedMapOf("a" to 1, "b" to -39.6, "c" to null, "d" to "di \"hola\"\n\\", "e" to listOf(true, "x"), "f" to Double.NaN)))
    }

    @Test fun `un fichero por dia, sobrevive a reabrir y sale todo comprimido`() {
        val d = dir()
        RegistroObjetivo(d).apply { suceso(T0, "OBJETIVO", mapOf("a" to 1)); suceso(T0 + DIA, "LATIDO", emptyMap()); todo(this) }
        val r = RegistroObjetivo(d); r.suceso(T0 + DIA, "LATIDO", emptyMap())
        assertEquals(3, todo(r).size)
        assertEquals(2, d.listFiles()!!.size)
        assertTrue(r.resumen.value, r.resumen.value.startsWith("3 sucesos desde el 2025-12-17"))
    }

    @Test fun `al llenarse borra los recortes mas viejos y nunca los sucesos`() {
        val d = dir(); val r = RegistroObjetivo(d, tope = 20_000)
        for (i in 0 until 10) { r.suceso(T0 + i * DIA, "OBJETIVO", emptyMap()); r.recorte(List(100) { muestra(T0 + i * DIA + it * 150) }) }
        todo(r)
        val n = d.listFiles()!!.map { it.name }.sorted()
        assertEquals(10, n.count { it.startsWith("sucesos") })
        assertTrue(n.toString(), n.count { it.startsWith("recortes") } in 1..5)
        assertTrue("el último recorte es el que queda", n.contains("recortes-2025-12-26.jsonl"))
        assertTrue(d.listFiles()!!.sumOf { it.length() } <= 20_000)
    }

    @Test fun `un suceso en bucle no llena el telefono`() {
        val r = RegistroObjetivo(dir(), topeDia = 2_000)
        repeat(500) { r.suceso(T0, "PASO_AJENO", emptyMap()) }
        val l = todo(r)
        assertTrue(l.size < 40); assertTrue(l.last().contains("TOPE_DEL_DIA"))
    }

    @Test fun `si no puede escribir, no lanza`() {
        val r = RegistroObjetivo(Files.createTempFile("no", "dir").toFile()) // un fichero donde va la carpeta
        r.suceso(T0, "OBJETIVO", emptyMap()); r.recorte(listOf(muestra(T0)))
        assertEquals(0, todo(r).size)
    }

    @Test fun `la ventana junta sucesos seguidos y no se alarga sin fin`() {
        val v = VentanaRecorte()
        assertNull(v.lista(100_000))
        v.suceso(100_000); v.suceso(103_000)
        assertNull(v.lista(107_999))
        assertEquals(90_000L, v.lista(108_000))
        assertNull(v.lista(200_000))
        for (t in 300_000L..400_000L step 1000) v.suceso(t)
        assertEquals("corta a los 60 s", 290_000L, v.lista(350_000))
        v.suceso(500_000); assertEquals("al parar se guarda ya", 490_000L, v.lista(500_100, forzar = true))
        assertFalse(v.lista(600_000) != null)
    }
}
