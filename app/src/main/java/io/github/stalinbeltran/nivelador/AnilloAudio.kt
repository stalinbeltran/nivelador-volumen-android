package io.github.stalinbeltran.nivelador

import java.io.ByteArrayOutputStream
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Los últimos `segundos` de audio PCM 16 bit mono, con reloj: cada bloque se escribe con
 * la hora a la que llegó, así que se puede pedir «de 15 s antes a 5 s después de la marca».
 * Puro (sin Android) para probarlo en la JVM: AnilloAudioTest.
 */
class AnilloAudio(val tasa: Int, segundos: Int) {
    private val buf = ShortArray(tasa * segundos)
    private var escritas = 0L   // muestras escritas en total
    private var msUltima = 0L   // hora (epoch ms) de la última muestra escrita

    @Synchronized fun escribir(d: ShortArray, n: Int, ahoraMs: Long) {
        for (i in 0 until n) buf[((escritas + i) % buf.size).toInt()] = d[i]
        escritas += n
        msUltima = ahoraMs
    }

    /** Las muestras entre desdeMs y hastaMs, recortado a lo que todavía hay en el anillo. */
    @Synchronized fun recorte(desdeMs: Long, hastaMs: Long): ShortArray {
        if (escritas == 0L || hastaMs <= desdeMs) return ShortArray(0)
        val ultimaK = escritas - 1
        // La muestra k sonó en msUltima − (ultimaK − k)·1000/tasa.
        fun k(ms: Long) = ultimaK - (msUltima - ms) * tasa / 1000
        val ini = max(max(k(desdeMs), escritas - buf.size), 0L)
        val fin = minOf(k(hastaMs), ultimaK)
        if (fin < ini) return ShortArray(0)
        return ShortArray((fin - ini + 1).toInt()) { buf[((ini + it) % buf.size).toInt()] }
    }

    companion object {
        const val SUELO_DB = -120.0

        /** RMS en dBFS (0 = el máximo de 16 bit). */
        fun nivelDb(d: ShortArray, n: Int): Double {
            if (n <= 0) return SUELO_DB
            var s = 0.0
            for (i in 0 until n) { val v = d[i] / 32768.0; s += v * v }
            val rms = sqrt(s / n)
            return if (rms <= 0) SUELO_DB else max(SUELO_DB, 20 * log10(rms))
        }

        fun picoDb(d: ShortArray, n: Int): Double {
            var p = 0
            for (i in 0 until n) { val v = kotlin.math.abs(d[i].toInt()); if (v > p) p = v }
            return if (p == 0) SUELO_DB else max(SUELO_DB, 20 * log10(p / 32768.0))
        }

        /** Un .wav (PCM 16 bit, mono) listo para escuchar. */
        fun wav(pcm: ShortArray, tasa: Int): ByteArray {
            val datos = pcm.size * 2
            val o = ByteArrayOutputStream(44 + datos)
            fun i32(v: Int) { o.write(v and 0xff); o.write((v shr 8) and 0xff); o.write((v shr 16) and 0xff); o.write((v shr 24) and 0xff) }
            fun i16(v: Int) { o.write(v and 0xff); o.write((v shr 8) and 0xff) }
            o.write("RIFF".toByteArray()); i32(36 + datos); o.write("WAVE".toByteArray())
            o.write("fmt ".toByteArray()); i32(16); i16(1); i16(1); i32(tasa); i32(tasa * 2); i16(2); i16(16)
            o.write("data".toByteArray()); i32(datos)
            for (v in pcm) i16(v.toInt())
            return o.toByteArray()
        }
    }
}
