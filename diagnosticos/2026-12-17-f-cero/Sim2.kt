import io.github.stalinbeltran.nivelador.Control
import kotlin.math.*
fun main() {
    println("== D) Altavoz (f real = 1), contenido realista (≤ -6 dBFS): ¿pasa solo a f = 0?")
    var n = 0; var malos = 0
    for (base in listOf(-45.0, -35.0)) for (alto in listOf(-20.0, -12.0, -6.0)) for (rampa in listOf(150L, 1000L, 3000L))
    for (golpe in listOf(0.0, 4.0, 8.0)) for (hz in listOf(0.8, 1.0, 1.3, 2.0)) {
        val m = mutableListOf<Pair<Long, Double>>()
        val c = Control({ tabla[it] }, -40.0, 3, 1, 12, 1.0, onModelo = { m += (0L to it) })
        val r = correr(c, m, 120.0, 10) { t ->
            val s = t / 1000.0
            if (s < 20) voz(t, base) else {
                val k = ((t - 20000).toDouble() / rampa).coerceIn(0.0, 1.0)
                min(-3.0, base + (alto - base) * k + golpe * sin(2 * PI * hz * s))
            }
        }
        n++; if (m.isNotEmpty()) { malos++; println("  ⚠ base %.0f → %.0f (rampa %d ms, golpes ±%.0f dB a %.1f Hz): f → 0, objetivo %.1f".format(base, alto, rampa, golpe, hz, r.obj)) }
    }
    println("  $malos de $n escenarios pasaron a f = 0")
}
