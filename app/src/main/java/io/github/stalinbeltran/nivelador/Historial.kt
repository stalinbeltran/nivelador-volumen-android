package io.github.stalinbeltran.nivelador

import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private val HORA = SimpleDateFormat("HH:mm:ss", Locale.ROOT)
private val DIA = SimpleDateFormat("EEEE d 'de' MMMM", Locale.forLanguageTag("es"))

private fun icono(t: String) = when (t) {
    "BAJA" -> "↓"; "SUBE" -> "↑"; "MANUAL" -> "✋"; "CIEGO" -> "⚠"; "MODELO" -> "⚙"; "SALIDA" -> "🎧"; "MEDIDOR" -> "🔁"; "NO_APLICADO" -> "⛔"; else -> "·"
}

private fun nombre(t: String) = when (t) {
    "BAJA" -> "bajó"; "SUBE" -> "subió"; "MANUAL" -> "tú (nuevo objetivo)"
    "CIEGO" -> "no ve el volumen: paró (≤ v0.3)"
    "MODELO" -> "cambió f (lo que ve el medidor) y siguió"; "SALIDA" -> "cambió la salida de audio"
    "MEDIDOR" -> "perdió el medidor y lo recreó"; "NO_APLICADO" -> "el sistema no lo dejó"; else -> t
}

private fun inicioDeHoy(): Long = Calendar.getInstance().apply {
    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
}.timeInMillis

/** Cuenta por tipo desde `desde` (ms). */
private fun cuenta(l: List<Ajuste>, desde: Long) = l.filter { it.ms >= desde }.groupingBy { it.tipo }.eachCount()

@Composable
fun Historial(volver: () -> Unit) {
    val ctx = LocalContext.current
    val registro = remember { Registro.de(ctx.filesDir) }
    LaunchedEffect(Unit) { registro.cargar() }
    val lista by registro.recientes.collectAsState()
    var ahora by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); ahora = System.currentTimeMillis() } }
    var ventanaH by remember { mutableStateOf(1) }
    var confirmarBorrar by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Ajustes de volumen", style = MaterialTheme.typography.headlineSmall)

        val hoy = cuenta(lista, inicioDeHoy())
        val hora = cuenta(lista, ahora - 3_600_000)
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text("Hoy: ${hoy["BAJA"] ?: 0} bajadas · ${hoy["SUBE"] ?: 0} subidas · ${hoy["MANUAL"] ?: 0} tuyos", fontWeight = FontWeight.Bold)
                Text("Última hora: ${hora["BAJA"] ?: 0} bajadas · ${hora["SUBE"] ?: 0} subidas · ${hora["MANUAL"] ?: 0} tuyos")
                val raros = (hoy["NO_APLICADO"] ?: 0) + (hoy["CIEGO"] ?: 0) + (hoy["MODELO"] ?: 0) + (hoy["SALIDA"] ?: 0)
                if (raros > 0) Text("Hoy además: ${hoy["NO_APLICADO"] ?: 0} rechazados por el sistema · ${hoy["CIEGO"] ?: 0} paradas por no ver el volumen · " +
                    "${hoy["MODELO"] ?: 0} cambios de f · ${hoy["SALIDA"] ?: 0} cambios de salida",
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (h in listOf(1, 6, 24)) FilterChip(selected = ventanaH == h, onClick = { ventanaH = h }, label = { Text("$h h") })
        }
        Grafica(lista, ahora, ventanaH * 3_600_000L)

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                registro.texto { t ->
                    Handler(Looper.getMainLooper()).post {
                        ctx.startActivity(Intent.createChooser(
                            Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, t), "Compartir historial"))
                    }
                }
            }) { Text("Compartir") }
            OutlinedButton(onClick = { confirmarBorrar = true }) { Text("Borrar") }
            TextButton(onClick = volver) { Text("Volver") }
        }

        if (lista.isEmpty()) {
            Text("Todavía no hay ajustes. Aparecen aquí cuando el nivelador cambia el volumen, o cuando lo cambias tú.")
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                var diaAnterior = ""
                val filas = mutableListOf<Pair<String?, Ajuste>>()
                for (a in lista) {
                    val d = DIA.format(Date(a.ms))
                    filas += (if (d != diaAnterior) d else null) to a
                    diaAnterior = d
                }
                items(filas) { (dia, a) ->
                    if (dia != null) {
                        Text(dia, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                        HorizontalDivider()
                    }
                    Fila(a)
                }
            }
        }
    }

    if (confirmarBorrar) AlertDialog(
        onDismissRequest = { confirmarBorrar = false },
        title = { Text("¿Borrar el historial?") },
        text = { Text("Se borran todos los ajustes guardados. El nivelador sigue igual.") },
        confirmButton = { TextButton(onClick = { registro.borrar(); confirmarBorrar = false }) { Text("Borrar") } },
        dismissButton = { TextButton(onClick = { confirmarBorrar = false }) { Text("Cancelar") } },
    )
}

@Composable
private fun Fila(a: Ajuste) {
    val nivel = a.nivelDb?.let { String.format(Locale.ROOT, "nivel %.0f dB", it) } ?: ""
    Column(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text("${HORA.format(Date(a.ms))}  ${icono(a.tipo)} ${a.de} → ${a.a}  ${nombre(a.tipo)}", fontFamily = FontFamily.Monospace)
        Text(listOf(nivel, String.format(Locale.ROOT, "objetivo %.0f dB", a.objetivoDb), a.salida).filter { it.isNotEmpty() }.joinToString(" · "),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * El paso de volumen en el tiempo (escalones), con tus cambios a mano marcados.
 * Una sola serie y un solo eje; los cambios a mano van con su leyenda.
 */
@Composable
private fun Grafica(lista: List<Ajuste>, ahora: Long, ventanaMs: Long) {
    val medidor = rememberTextMeasurer()
    val linea = MaterialTheme.colorScheme.primary
    val marca = MaterialTheme.colorScheme.tertiary
    val rejilla = MaterialTheme.colorScheme.outlineVariant
    val texto = MaterialTheme.colorScheme.onSurfaceVariant
    val fondo = MaterialTheme.colorScheme.surfaceContainerHighest // el de la Card: anillo de 1 dp alrededor de la marca
    val estilo = TextStyle(fontSize = 10.sp, color = texto)
    // Lo último anotado puede ser posterior al último refresco del reloj (cada 30 s).
    val fin = maxOf(ahora, lista.firstOrNull()?.ms ?: 0L)
    val desde = fin - ventanaMs
    // Cronológico; el paso al empezar la ventana es el "de" del primer ajuste dentro de ella.
    val dentro = lista.filter { it.ms in desde..fin }.sortedBy { it.ms }
    // El tope del eje es un dato: 15 en el Redmi, pero otro teléfono puede tener más pasos.
    val tope = maxOf(15, dentro.maxOfOrNull { maxOf(it.de, it.a) } ?: 15)

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text("Paso de volumen · ● = cambio tuyo", style = MaterialTheme.typography.bodySmall)
            if (dentro.isEmpty()) {
                Text("Sin ajustes en esta ventana.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 24.dp))
                return@Column
            }
            Canvas(Modifier.fillMaxWidth().height(160.dp).padding(top = 6.dp)) {
                // Medidas en dp, no en píxeles: en el Redmi (densidad ~2,75) 28 px no
                // caben ni las etiquetas.
                val etiquetaAlto = medidor.measure("0", estilo).size.height.toFloat()
                val izq = medidor.measure("$tope", estilo).size.width + 6.dp.toPx()
                val arriba = etiquetaAlto / 2
                val abajo = size.height - etiquetaAlto - 4.dp.toPx()
                val ancho = size.width - izq
                fun x(ms: Long) = izq + ancho * (ms - desde).toFloat() / ventanaMs
                fun y(p: Int) = arriba + (abajo - arriba) * (1f - p.toFloat() / tope)
                for (p in (0..tope step 5) + listOf(tope)) {
                    drawLine(rejilla, Offset(izq, y(p)), Offset(size.width, y(p)), strokeWidth = 1.dp.toPx())
                    drawText(medidor, "$p", Offset(0f, y(p) - etiquetaAlto / 2), estilo)
                }
                drawText(medidor, "−${ventanaMs / 3_600_000} h", Offset(izq, abajo + 2.dp.toPx()), estilo)
                val ahoraAncho = medidor.measure("ahora", estilo).size.width
                drawText(medidor, "ahora", Offset(size.width - ahoraAncho, abajo + 2.dp.toPx()), estilo)

                val camino = Path()
                var p = dentro.first().de
                camino.moveTo(x(desde), y(p))
                for (a in dentro) {
                    camino.lineTo(x(a.ms), y(p))
                    p = a.a
                    camino.lineTo(x(a.ms), y(p))
                }
                camino.lineTo(x(fin), y(p))
                drawPath(camino, linea, style = Stroke(width = 2.dp.toPx()))
                for (a in dentro) if (a.tipo == "MANUAL") {
                    drawCircle(fondo, radius = 5.dp.toPx(), center = Offset(x(a.ms), y(a.a)))
                    drawCircle(marca, radius = 4.dp.toPx(), center = Offset(x(a.ms), y(a.a)))
                }
            }
        }
    }
}
