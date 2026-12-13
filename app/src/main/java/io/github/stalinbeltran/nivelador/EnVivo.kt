package io.github.stalinbeltran.nivelador

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor

/**
 * «En vivo»: ¿está ajustando el volumen? Dos gráficas continuas (lo que oyes contra el
 * objetivo, y el paso de volumen) y TODO el estado con el que el control decide.
 * Regla del dueño (2026-12-13): toda información que use la app, él tiene que poder verla.
 */

private fun f1(v: Double?) = if (v == null) "—" else String.format(Locale.ROOT, "%.1f", v)

/** Una columna de la gráfica: lo de varias muestras juntas, sin perder los picos. */
private class Columna(
    val ms: Long, val oyes: Double?, val medido: Double?, val objetivo: Double,
    val bandaBaja: Double, val bandaAlta: Double, val paso: Int, val eventos: List<String>,
)

/** Junta las muestras en ≤ n columnas. Lo fuerte manda (máximo): es lo peligroso. */
private fun columnas(l: List<Muestra>, desde: Long, fin: Long, n: Int): List<Columna> {
    if (l.isEmpty()) return emptyList()
    val ancho = maxOf(1L, (fin - desde) / n)
    return l.groupBy { (it.ms - desde) / ancho }.toSortedMap().map { (_, g) ->
        val u = g.last()
        Columna(u.ms,
            g.mapNotNull { it.oyesDb }.maxOrNull(),
            g.map { it.medidoDb }.filter { it > -90 }.maxOrNull(),
            u.objetivoDb, u.bandaBaja, u.bandaAlta, u.paso,
            g.mapNotNull { it.evento })
    }
}

@Composable
fun EnVivo(volver: () -> Unit) {
    val ctx = LocalContext.current
    val vivo by Estado.flujo.collectAsState()
    var ventanaMs by remember { mutableLongStateOf(60_000L) }
    var congelado by remember { mutableStateOf(false) }
    var muestras by remember { mutableStateOf(emptyList<Muestra>()) }
    var ahora by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(ventanaMs, congelado) {
        while (!congelado) {
            ahora = System.currentTimeMillis()
            muestras = withContext(Dispatchers.Default) { Traza.viva.desde(ahora - ventanaMs) }
            delay(250)
        }
    }
    val fin = if (congelado) (muestras.lastOrNull()?.ms ?: ahora) else ahora
    val desde = fin - ventanaMs
    val cols = remember(muestras, fin) { columnas(muestras, desde, fin, 300) }

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("En vivo", style = MaterialTheme.typography.headlineSmall)
        Veredicto(vivo, muestras)

        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            for ((ms, t) in listOf(60_000L to "1 min", 300_000L to "5 min", 1_800_000L to "30 min"))
                FilterChip(selected = ventanaMs == ms, onClick = { ventanaMs = ms }, label = { Text(t) })
            FilterChip(selected = congelado, onClick = { congelado = !congelado }, label = { Text(if (congelado) "▶ seguir" else "⏸ congelar") })
        }

        GraficaNiveles(cols, desde, fin)
        GraficaPasos(cols, desde, fin, maxOf(15, vivo.pasoMaxSistema))

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { compartirTraza(ctx) }) { Text("Compartir traza (CSV)") }
            TextButton(onClick = volver) { Text("Volver") }
        }

        DetalleSalida(vivo, ctx)
        DetalleMedida(vivo)
        DetalleControl(vivo)
    }
}

@Composable
private fun Veredicto(v: Vivo, l: List<Muestra>) {
    val err = MaterialTheme.colorScheme.error
    val ok = MaterialTheme.colorScheme.primary
    val (texto, color) = when {
        !v.corriendo -> "⛔ El nivelador NO está en marcha: no toca nada." to err
        v.pausado -> "⏸ En pausa: no toca el volumen." to err
        v.diagnosticoTieneMedidor -> "⛔ La pantalla «Diagnóstico» está abierta y tiene el medidor: el nivelador NO mide ni ajusta. Ciérrala (atrás)." to err
        v.visualizerCodigo != 0 -> "⛔ El medidor falla (código ${v.visualizerCodigo}): no puede nivelar. ${v.notaMedidor}" to err
        !v.midiendo -> "⚠ Suena música pero el medidor no recibe señal: no puede ver lo fuerte." to err
        v.ticMaxMs > 1000 -> "⚠ El sistema está FRENANDO el nivelador: un tic tardó ${v.ticMaxMs} ms (lo normal, 150)." to err
        !v.musicaActiva -> "Android dice que no suena música: no hace nada." to MaterialTheme.colorScheme.onSurface
        v.salidaDb != null && v.objetivoDb != null && v.salidaDb > v.objetivoDb + v.bandaBaja ->
            "🔊 FUERTE: oyes ${f1(v.salidaDb)} dB, más que el límite ${f1(v.objetivoDb + v.bandaBaja)}. Debe bajar. Ahora: ${v.motivo}" to err
        else -> "✅ Nivelando · ${v.motivo}" to ok
    }
    val ajustes = l.count { it.evento == "BAJA" || it.evento == "SUBE" }
    val tuyos = l.count { it.evento == "MANUAL" }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(texto, color = color, fontWeight = FontWeight.Bold)
            Text("En esta ventana: $ajustes ajuste(s) de la app (${l.count { it.evento == "BAJA" }} ↓, ${l.count { it.evento == "SUBE" }} ↑) · $tuyos tuyo(s)")
            Text("Último ajuste: ${v.ultimoAjuste.ifEmpty { "ninguno desde que arrancó" }}", style = MaterialTheme.typography.bodySmall)
            if (v.f < Control.F_VE)
                Text("Modo f = 0: el medidor NO ve el volumen en esta salida (${v.fFuente}). Calcula lo que oyes sumándole el volumen.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
        }
    }
}

private fun DrawScope.ejeTiempo(m: TextMeasurer, estilo: TextStyle, izq: Float, abajo: Float, ventanaMs: Long) {
    val t = if (ventanaMs >= 3_600_000) "−${ventanaMs / 3_600_000} h" else if (ventanaMs >= 60_000) "−${ventanaMs / 60_000} min" else "−${ventanaMs / 1000} s"
    drawText(m, t, Offset(izq, abajo + 2.dp.toPx()), estilo)
    val w = m.measure("ahora", estilo).size.width
    drawText(m, "ahora", Offset(size.width - w, abajo + 2.dp.toPx()), estilo)
}

@Composable
private fun Leyenda(items: List<Pair<Color, String>>) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        for ((c, t) in items) Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).background(c))
            Text(" $t", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun GraficaNiveles(cols: List<Columna>, desde: Long, fin: Long) {
    val m = rememberTextMeasurer()
    val cOyes = MaterialTheme.colorScheme.primary
    val cMedido = MaterialTheme.colorScheme.outline
    val cObj = MaterialTheme.colorScheme.tertiary
    val cBanda = cObj.copy(alpha = 0.16f)
    val cRejilla = MaterialTheme.colorScheme.outlineVariant
    val estilo = TextStyle(fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(10.dp)) {
            Text("Nivel (dB): lo que oyes contra lo esperado", style = MaterialTheme.typography.titleSmall)
            Leyenda(listOf(cOyes to "oyes (estimado)", cObj to "objetivo", cBanda.copy(alpha = 0.5f) to "zona sin tocar", cMedido to "medido"))
            if (cols.isEmpty()) {
                Text("Sin datos todavía: enciende el nivelador y pon algo a sonar.", Modifier.padding(vertical = 24.dp))
                return@Column
            }
            val vals = cols.flatMap { listOfNotNull(it.oyes, it.medido, it.objetivo + it.bandaBaja, it.objetivo - it.bandaAlta) }
            var lo = floor((vals.min() - 3) / 10) * 10
            var hi = ceil((vals.max() + 3) / 10) * 10
            if (hi - lo < 30) { val c = (hi + lo) / 2; lo = floor((c - 15) / 10) * 10; hi = lo + 30 }
            Canvas(Modifier.fillMaxWidth().height(200.dp).padding(top = 6.dp)) {
                val alto = m.measure("0", estilo).size.height.toFloat()
                val izq = m.measure("−100", estilo).size.width + 6.dp.toPx()
                val arriba = alto / 2
                val abajo = size.height - alto - 4.dp.toPx()
                fun x(ms: Long) = izq + (size.width - izq) * (ms - desde).toFloat() / (fin - desde)
                fun y(db: Double) = (arriba + (abajo - arriba) * (1 - (db - lo) / (hi - lo))).toFloat()
                var g = lo
                while (g <= hi) {
                    drawLine(cRejilla, Offset(izq, y(g)), Offset(size.width, y(g)), 1.dp.toPx())
                    drawText(m, g.toInt().toString(), Offset(0f, y(g) - alto / 2), estilo)
                    g += 10
                }
                ejeTiempo(m, estilo, izq, abajo, fin - desde)
                // Zona sin tocar: objetivo − bandaAlta … objetivo + bandaBaja
                val banda = Path()
                cols.forEachIndexed { i, c -> if (i == 0) banda.moveTo(x(c.ms), y(c.objetivo + c.bandaBaja)) else banda.lineTo(x(c.ms), y(c.objetivo + c.bandaBaja)) }
                for (c in cols.asReversed()) banda.lineTo(x(c.ms), y(c.objetivo - c.bandaAlta))
                banda.close()
                drawPath(banda, cBanda)
                fun linea(sel: (Columna) -> Double?, color: Color, ancho: Float, efecto: PathEffect? = null) {
                    val p = Path(); var abierto = false
                    for (c in cols) {
                        val v = sel(c)
                        if (v == null) { abierto = false; continue }
                        if (!abierto) p.moveTo(x(c.ms), y(v)) else p.lineTo(x(c.ms), y(v))
                        abierto = true
                    }
                    drawPath(p, color, style = Stroke(width = ancho, pathEffect = efecto))
                }
                linea({ it.medido }, cMedido, 1.dp.toPx())
                linea({ it.objetivo }, cObj, 1.5f.dp.toPx(), PathEffect.dashPathEffect(floatArrayOf(8f, 6f)))
                linea({ it.oyes }, cOyes, 2.dp.toPx())
            }
        }
    }
}

@Composable
private fun GraficaPasos(cols: List<Columna>, desde: Long, fin: Long, tope: Int) {
    val m = rememberTextMeasurer()
    val cLinea = MaterialTheme.colorScheme.primary
    val cBaja = MaterialTheme.colorScheme.error
    val cSube = Color(0xFF2E7D32)
    val cTuyo = MaterialTheme.colorScheme.tertiary
    val cRejilla = MaterialTheme.colorScheme.outlineVariant
    val estilo = TextStyle(fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(10.dp)) {
            Text("Paso de volumen", style = MaterialTheme.typography.titleSmall)
            Leyenda(listOf(cBaja to "↓ bajó la app", cSube to "↑ subió la app", cTuyo to "✋ tú / ⚙ f / 🎧 salida"))
            if (cols.isEmpty()) return@Column
            Canvas(Modifier.fillMaxWidth().height(130.dp).padding(top = 6.dp)) {
                val alto = m.measure("0", estilo).size.height.toFloat()
                val izq = m.measure("−100", estilo).size.width + 6.dp.toPx()
                val arriba = alto
                val abajo = size.height - alto - 4.dp.toPx()
                fun x(ms: Long) = izq + (size.width - izq) * (ms - desde).toFloat() / (fin - desde)
                fun y(p: Int) = arriba + (abajo - arriba) * (1f - p.toFloat() / tope)
                for (p in (0..tope step 5) + listOf(tope)) {
                    drawLine(cRejilla, Offset(izq, y(p)), Offset(size.width, y(p)), 1.dp.toPx())
                    drawText(m, "$p", Offset(0f, y(p) - alto / 2), estilo)
                }
                ejeTiempo(m, estilo, izq, abajo, fin - desde)
                val camino = Path()
                cols.forEachIndexed { i, c ->
                    if (i == 0) camino.moveTo(x(c.ms), y(c.paso)) else {
                        camino.lineTo(x(c.ms), y(cols[i - 1].paso)); camino.lineTo(x(c.ms), y(c.paso))
                    }
                }
                drawPath(camino, cLinea, style = Stroke(width = 2.dp.toPx()))
                for (c in cols) for (e in c.eventos.distinct()) {
                    val (sim, col) = when (e) {
                        "BAJA" -> "↓" to cBaja; "SUBE" -> "↑" to cSube; "MANUAL" -> "✋" to cTuyo
                        "MODELO" -> "⚙" to cTuyo; "SALIDA" -> "🎧" to cTuyo; "NO_APLICADO" -> "⛔" to cBaja
                        "MEDIDOR" -> "🔁" to cBaja
                        else -> continue
                    }
                    val st = estilo.copy(color = col, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    val w = m.measure(sim, st).size.width
                    drawText(m, sim, Offset(x(c.ms) - w / 2, 0f), st)
                }
            }
        }
    }
}

@Composable
private fun Seccion(titulo: String, filas: List<Pair<String, String>>, pie: @Composable () -> Unit = {}) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(titulo, style = MaterialTheme.typography.titleSmall)
            for ((k, v) in filas) Row {
                Text(k, Modifier.weight(0.42f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(v, Modifier.weight(0.58f), style = MaterialTheme.typography.bodySmall)
            }
            pie()
        }
    }
}

@Composable
private fun DetalleSalida(v: Vivo, ctx: Context) {
    val tabla = v.tablaDb.mapIndexed { i, d -> "$i:${d.toInt()}" }.joinToString(" ")
    Seccion("Salida de audio", listOf(
        "usa" to v.salidaDetalle.ifEmpty { "—" } + if (v.salidaSupuesta) " ⚠ SUPUESTA" else "",
        "Android manda la música a" to v.rutasMedia.ifEmpty { listOf("— (no lo dice)") }.joinToString("\n"),
        "salidas conectadas" to v.salidasConectadas.ifEmpty { listOf("—") }.joinToString("\n"),
        "f (cuánto del volumen ve el medidor)" to String.format(Locale.ROOT, "%.2f · %s", v.f, v.fFuente),
        "dB de cada paso" to tabla.ifEmpty { "—" },
        "de dónde sale la curva" to v.tablaFuente.ifEmpty { "—" },
    )) {
        Text("Si «usa» no es lo que suena (p. ej. dice bluetooth y oyes el altavoz), el nivelador calcula con la salida equivocada.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(onClick = {
            ctx.startService(NiveladorService.intent(ctx, NiveladorService.OLVIDAR_MODELO))
            Toast.makeText(ctx, "f olvidado para esta salida: vuelve a la calibración o a 1", Toast.LENGTH_LONG).show()
        }) { Text("Olvidar el f detectado de esta salida") }
    }
}

@Composable
private fun DetalleMedida(v: Vivo) {
    val hora = SimpleDateFormat("HH:mm:ss", Locale.ROOT)
    Seccion("Medida", listOf(
        "medido ahora" to "${f1(v.medidoDb)} dBFS (−96 = nada)",
        "Visualizer" to (if (v.visualizerCodigo == 0) "OK" else "ERROR código ${v.visualizerCodigo}") +
            (if (v.diagnosticoTieneMedidor) " · lo tiene la pantalla Diagnóstico" else ""),
        "veces que recuperó el medidor" to "${v.recuperacionesMedidor}" + if (v.notaMedidor.isNotEmpty()) " · ${v.notaMedidor}" else "",
        "¿suena música? (Android)" to if (v.musicaActiva) "sí" else "no",
        "¿recibe señal?" to if (v.midiendo) "sí" else "NO: con música, lleva > 5 s en cero",
        "tic (cada cuánto mide)" to "${v.ticMs} ms ahora · peor ${v.ticMaxMs} ms en ~10 s (lo normal: 150)",
        "en marcha desde" to if (v.desdeMs > 0) "${hora.format(Date(v.desdeMs))} · ${v.tics} tics" else "—",
    ))
}

@Composable
private fun DetalleControl(v: Vivo) {
    val zona = if (v.objetivoDb != null) "${f1(v.objetivoDb - v.bandaAlta)} … ${f1(v.objetivoDb + v.bandaBaja)} dB" else "—"
    val error = if (v.salidaDb != null && v.objetivoDb != null) String.format(Locale.ROOT, "%+.1f dB", v.salidaDb - v.objetivoDb) else "—"
    Seccion("Control (cómo decide)", listOf(
        "decisión ahora" to v.motivo,
        "oyes (estimado)" to "${f1(v.salidaDb)} dB = contenido + dB(paso)",
        "contenido (la música en sí)" to "${f1(v.contenidoDb)} dB = medido − f·dB(paso)",
        "objetivo" to "${f1(v.objetivoDb)} dB · diferencia $error",
        "zona sin tocar" to "$zona (baja si pasa de arriba; sube si lleva rato por debajo)",
        "esperando para subir" to (v.esperandoSubirMs?.let { "$it ms" } ?: "no"),
        "intensidad" to "${v.intensidad} de 5",
        "pasos" to "ahora ${v.paso} · mínimo ${v.pasoMin} · máximo de seguridad ${v.pasoMax} · sistema ${v.pasoMaxSistema}",
        "comprobando" to v.comprobando,
        "última comprobación" to v.ultimaComprobacion,
        "cambios de f desde que arrancó" to "${v.cambiosDeModelo}",
    ))
}

/** Toda la traza (≤ 30 min) a un .csv y al menú de compartir. Escribe fuera del hilo principal. */
private fun compartirTraza(ctx: Context) {
    val l = Traza.viva.desde(0)
    if (l.isEmpty()) { Toast.makeText(ctx, "La traza está vacía: enciende el nivelador", Toast.LENGTH_LONG).show(); return }
    val principal = android.os.Handler(android.os.Looper.getMainLooper())
    Thread {
        try {
            val dir = File(ctx.cacheDir, "compartir").apply { mkdirs() }
            val nombre = "nivelador-traza-" + SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.ROOT).format(Date()) + ".csv"
            val f = File(dir, nombre)
            dir.listFiles()?.filter { it.name != nombre }?.forEach { it.delete() }
            f.writeText(Traza.csv(l))
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.archivos", f)
            val i = Intent(Intent.ACTION_SEND).setType("text/csv").putExtra(Intent.EXTRA_STREAM, uri)
                .putExtra(Intent.EXTRA_SUBJECT, nombre).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            principal.post { ctx.startActivity(Intent.createChooser(i, "Compartir traza")) }
        } catch (e: Exception) {
            principal.post { Toast.makeText(ctx, "No pude compartir la traza: ${e.message}", Toast.LENGTH_LONG).show() }
        }
    }.start()
}
