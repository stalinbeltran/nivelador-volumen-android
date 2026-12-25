// Reproduce con el Control.kt REAL cómo el objetivo cambia sin que el usuario lo toque.
//   kotlinc ../../app/src/main/java/io/github/stalinbeltran/nivelador/Control.kt Sim.kt -include-runtime -d /tmp/sim.jar
//   java -cp /tmp/sim.jar SimKt
// Es una simulación: prueba qué HACE el código si pasa cada cosa, no que eso pase en el teléfono.
import io.github.stalinbeltran.nivelador.Control
import java.util.Locale

val CURVA = doubleArrayOf(-96.0, -60.0, -50.0, -41.0, -38.0, -33.0, -29.5, -25.5,
    -22.5, -19.0, -15.0, -11.6, -9.2, -6.5, -3.0, 0.0)   // la medida del Redmi (NiveladorService.kt)
const val TIC = 150L

/** Un teléfono mínimo: contenido (dB), paso, y el control. f real = f del control. */
class Tel(objetivo: Double, var paso: Int, val f: Double) {
    var t = 100_000L
    val avisos = mutableListOf<Double>()
    val c = Control({ CURVA[it] }, objetivo = objetivo, f = f, pasoMax = 12, onObjetivo = { avisos += it })
    fun tic(contenido: Double?, musica: Boolean) {
        val medido = if (contenido == null) -96.0 else contenido + f * CURVA[paso]
        val antes = c.objetivo
        val d = c.paso(t, medido, musica, paso)
        if (d.evento == Control.Evento.MANUAL || d.evento == Control.Evento.MODELO)
            println(String.format(Locale.ROOT, "    t=%6.1fs  %-6s paso=%d  música=%b  objetivo %.1f → %.1f  «%s»",
                (t - 100_000) / 1000.0, d.evento, paso, musica, antes, c.objetivo, d.motivo))
        d.paso?.let { paso = it }
        t += TIC
    }
    fun durante(s: Double, contenido: Double?, musica: Boolean) = repeat((s * 1000 / TIC).toInt()) { tic(contenido, musica) }
}

fun fin(x: Tel, ini: Double) = println(String.format(Locale.ROOT, "    FIN: objetivo %.1f (empezó en %.1f)\n", x.c.objetivo, ini))

fun main() {
    val ini = -40.0
    println("A1. Auriculares CON música: el sistema baja 10→5 un tic DESPUÉS de que la app vea la salida nueva")
    Tel(ini, 10, 1.0).apply { durante(20.0, -25.0, true); c.reiniciar(); tic(-25.0, true); paso = 5; durante(10.0, -25.0, true); fin(this, ini) }
    println("A2. Igual, pero el paso cambia en el MISMO tic que la salida (reiniciar lo adopta)")
    Tel(ini, 10, 1.0).apply { durante(20.0, -25.0, true); c.reiniciar(); paso = 5; durante(10.0, -25.0, true); fin(this, ini) }
    println("A3. Auriculares SIN música: el paso baja un tic después (no hay nivel todavía)")
    Tel(ini, 10, 1.0).apply { durante(20.0, -25.0, true); durante(5.0, null, false); c.reiniciar(); tic(null, false); paso = 5; durante(10.0, null, false); fin(this, ini) }
    println("A4. Sin cambio de salida: Android baja 10→7 por volumen seguro, con música")
    Tel(ini, 10, 1.0).apply { durante(20.0, -25.0, true); paso = 7; durante(10.0, -25.0, true); fin(this, ini) }
    println("B1. SIN audio desde hace 10 min y algo (no tú) baja el paso de 2 en 2, tres veces")
    Tel(ini, 10, 1.0).apply { durante(20.0, -25.0, true); durante(600.0, null, false)
        repeat(3) { paso = maxOf(1, paso - 2); durante(5.0, null, false) }; fin(this, ini) }
    println("B2. SIN audio y nadie toca el paso (control: no debe cambiar nada)")
    Tel(ini, 10, 1.0).apply { durante(20.0, -25.0, true); durante(600.0, null, false); fin(this, ini) }
    println("C1. El medidor NO ve el volumen pero la app cree que sí (f=1): dos bajadas no vistas → MODELO")
    val c = Control({ CURVA[it] }, objetivo = ini, f = 1.0, pasoMax = 12)
    var t = 100_000L; var paso = 10
    for (i in 0 until 400) { val m = if (i < 60) -45.0 else -30.0; val a = c.objetivo
        val d = c.paso(t, m, true, paso)
        if (d.evento == Control.Evento.MODELO) println(String.format(Locale.ROOT, "    t=%6.1fs  MODELO paso=%d  objetivo %.1f → %.1f  «%s»", i * .15, paso, a, c.objetivo, d.motivo))
        d.paso?.let { paso = it }; t += TIC }
    println(String.format(Locale.ROOT, "    FIN: objetivo %.1f (empezó en %.1f)", c.objetivo, ini))
}
