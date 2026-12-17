import io.github.stalinbeltran.nivelador.Control
import kotlin.math.*

val tabla = doubleArrayOf(-96.0, -60.0, -50.0, -41.0, -38.0, -33.0, -29.5, -25.5,
    -22.5, -19.0, -15.0, -11.6, -9.2, -6.5, -3.0, 0.0)

// Teléfono simulado: altavoz, el medidor ve el volumen entero (f real = 1, medido 2026-12-06).
class Res(val pasos: List<Int>, val modelos: List<Pair<Long, Double>>, val finalPaso: Int, val oyesReal: Double, val obj: Double, val f: Double, val motivo: String)

fun correr(c: Control, modelos: MutableList<Pair<Long, Double>>, durS: Double, pasoIni: Int, cont: (Long) -> Double): Res {
    var paso = pasoIni; var visible = pasoIni; var pend: Int? = null; var desde = 0L; var t = 0L
    val pasos = mutableListOf<Int>(); var motivo = ""; var ultimoOyes = 0.0
    while (t < (durS * 1000).toLong()) {
        if (pend != null && t - desde >= 200) { visible = pend!!; pend = null }
        val x = cont(t)
        val medido = max(-96.0, x + tabla[visible])
        val d = c.paso(t, medido, true, paso)
        d.paso?.let { paso = it; pend = it; desde = t; pasos += it }
        motivo = d.motivo; ultimoOyes = x + tabla[visible]
        t += 150
    }
    return Res(pasos, modelos, paso, ultimoOyes, c.objetivo, c.f, motivo)
}

fun nuevo(obj: Double, f: Double, mods: MutableList<Pair<Long, Double>>) =
    Control({ tabla[it] }, obj, 3, 1, 12, f, onModelo = { mods += (0L to it) })

// sílabas: ±5 dB a ~3 Hz
fun voz(t: Long, base: Double) = base + 5 * sin(t / 1000.0 * 2 * PI * 3.1) + 2 * sin(t / 1000.0 * 0.9)

fun main() {
    println("== A) Con f = 1 bien puesto (altavoz): ¿qué paso deja y qué oyes de verdad?")
    for (obj in listOf(-40.0, -63.0)) for (x in listOf(-12.0, -15.0, -20.0, -35.0, -45.0)) {
        val m = mutableListOf<Pair<Long, Double>>()
        val r = correr(nuevo(obj, 1.0, m), m, 60.0, 8) { voz(it, x) }
        println("  objetivo %5.0f · contenido %4.0f dBFS → paso %2d · oyes de verdad %6.1f dB · %s".format(obj, x, r.finalPaso, x + tabla[r.finalPaso], r.motivo))
    }

    println("\n== B) Lo mismo con f = 0 en el altavoz (el medidor SÍ ve el volumen, pero el modelo cree que no)")
    for (obj in listOf(-40.0, -63.0)) for (x in listOf(-12.0, -15.0, -20.0, -35.0, -45.0)) {
        val m = mutableListOf<Pair<Long, Double>>()
        val r = correr(nuevo(obj, 0.0, m), m, 60.0, 8) { voz(it, x) }
        println("  objetivo %5.0f · contenido %4.0f dBFS → paso %2d · oyes de verdad %6.1f dB · %s".format(obj, x, r.finalPaso, x + tabla[r.finalPaso], r.motivo))
    }

    println("\n== C) ¿Puede el altavoz pasar SOLO a f = 0? Voz a -30 y luego música que CRECE (crescendo)")
    for (subida in listOf(2.0, 4.0, 6.0, 8.0, 12.0, 20.0)) for (dur in listOf(3.0, 6.0, 10.0)) {
        val m = mutableListOf<Pair<Long, Double>>()
        val c = nuevo(-40.0, 1.0, m)
        val r = correr(c, m, 20.0 + dur + 10.0, 10) { t ->
            val s = t / 1000.0
            if (s < 20) voz(t, -30.0) else voz(t, -30.0 + subida * min(s - 20, dur)) // dB/s durante dur s
        }
        val flag = if (m.isNotEmpty()) "⚠ PASÓ A f = ${m.last().second} · objetivo ahora %.1f".format(r.obj) else "f sigue en 1"
        println("  +%4.1f dB/s durante %4.1f s (sube %3.0f dB) → %s · pasos %s".format(subida, dur, subida * dur, flag, r.pasos))
    }
}
