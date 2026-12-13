package io.github.stalinbeltran.nivelador

import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Un ajuste de volumen, o algo que lo explica. */
data class Ajuste(
    val ms: Long,              // hora (epoch, ms)
    val tipo: String,          // BAJA · SUBE · MANUAL · MODELO · SALIDA · NO_APLICADO (CIEGO: ≤ v0.3)
    val de: Int,               // paso antes
    val a: Int,                // paso después
    val nivelDb: Double?,      // nivel que se oía cuando se decidió
    val objetivoDb: Double,    // objetivo en ese momento (el nuevo, si fue MANUAL)
    val salida: String,        // altavoz, bluetooth…
    val motivo: String,
) {
    fun linea(): String = listOf(
        ms.toString(), tipo, de.toString(), a.toString(),
        nivelDb?.let { String.format(Locale.ROOT, "%.1f", it) } ?: "",
        String.format(Locale.ROOT, "%.1f", objetivoDb),
        limpio(salida), limpio(motivo),
    ).joinToString("\t")

    companion object {
        private fun limpio(t: String) = t.replace('\t', ' ').replace('\n', ' ')

        /** null si la línea no es válida (fichero cortado a medias, versión vieja…). */
        fun de(linea: String): Ajuste? {
            val c = linea.split('\t')
            if (c.size < 8) return null
            return try {
                Ajuste(c[0].toLong(), c[1], c[2].toInt(), c[3].toInt(), c[4].toDoubleOrNull(),
                    c[5].toDouble(), c[6], c[7])
            } catch (_: NumberFormatException) { null }
        }
    }
}

/**
 * El historial de ajustes, en un fichero de texto (una línea por ajuste, separado por
 * tabuladores) dentro de la app. Sobrevive a cerrar la app y a reiniciar el teléfono;
 * NO a desinstalarla.
 *
 * Tope: al pasar de MAX líneas se queda con las QUEDAN más recientes, así que no
 * crece sin límite (≈ 100 bytes por línea: 5000 líneas ≈ 0,5 MB).
 *
 * Escribe en un hilo propio: el servicio lo llama desde el bucle de medida y no puede
 * esperar al disco.
 */
class Registro(private val fichero: File) {

    companion object {
        const val MAX = 5000
        const val QUEDAN = 4000
        private const val EN_MEMORIA = 1000

        @Volatile private var unico: Registro? = null
        fun de(dir: File): Registro = unico ?: synchronized(this) {
            unico ?: Registro(File(dir, "ajustes.tsv")).also { unico = it }
        }
    }

    private val hilo = Executors.newSingleThreadExecutor()
    private val _recientes = MutableStateFlow<List<Ajuste>>(emptyList())
    /** Los más recientes primero. */
    val recientes: StateFlow<List<Ajuste>> get() = _recientes
    private var cargado = false
    private var lineas = -1

    /** Lee el fichero (en su hilo). Se llama al abrir la pantalla; es idempotente. */
    // Toda tarea del hilo captura sus errores: una excepción sin capturar en un
    // Executor mata el proceso, y el historial no puede tumbar el nivelador.
    fun cargar() = hilo.execute { try { cargarYa() } catch (_: Exception) {} }

    private fun cargarYa() {
        if (cargado) return
        val todas = if (fichero.exists()) fichero.readLines() else emptyList()
        lineas = todas.size
        _recientes.value = todas.takeLast(EN_MEMORIA).mapNotNull { Ajuste.de(it) }.reversed()
        cargado = true
    }

    fun anotar(a: Ajuste) = hilo.execute {
        try {
            cargarYa()
            fichero.appendText(a.linea() + "\n")
            lineas++
            if (lineas > MAX) {
                val todas = fichero.readLines().takeLast(QUEDAN)
                val tmp = File(fichero.path + ".tmp")
                val contenido = todas.joinToString("\n", postfix = "\n")
                tmp.writeText(contenido)
                if (!tmp.renameTo(fichero)) { fichero.writeText(contenido); tmp.delete() }
                lineas = todas.size
            }
            _recientes.value = (listOf(a) + _recientes.value).take(EN_MEMORIA)
        } catch (_: Exception) {
            // El historial es una comodidad: un fallo de disco no puede tocar el nivelador.
        }
    }

    fun borrar() = hilo.execute {
        try { fichero.delete() } catch (_: Exception) {}
        lineas = 0; cargado = true
        _recientes.value = emptyList()
    }

    /** Todo el historial como texto, para compartirlo (en su hilo; llama a listo). */
    fun texto(listo: (String) -> Unit) = hilo.execute {
        val hora = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT)
        val sb = StringBuilder("hora\ttipo\tde\ta\tnivel_db\tobjetivo_db\tsalida\tmotivo\n")
        try {
            if (fichero.exists()) fichero.forEachLine { l ->
                Ajuste.de(l)?.let { sb.append(hora.format(java.util.Date(it.ms))).append('\t').append(l.substringAfter('\t')).append('\n') }
            }
        } catch (e: Exception) { sb.append("(no pude leer todo el historial: ${e.message})\n") }
        try { listo(sb.toString()) } catch (_: Exception) {}
    }
}
