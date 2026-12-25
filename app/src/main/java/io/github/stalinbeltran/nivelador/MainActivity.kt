package io.github.stalinbeltran.nivelador

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.util.Locale

class MainActivity : ComponentActivity() {

    // singleTop: si la app ya estaba arriba, el atajo llega por aquí y no por onCreate.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        consumirArrancar(intent)
    }

    private fun consumirArrancar(i: Intent?) {
        if (i?.getBooleanExtra(EXTRA_ARRANCAR, false) == true) {
            i.removeExtra(EXTRA_ARRANCAR)
            arrancarConPermiso(this)
        }
    }

    companion object {
        /** El atajo abre la app con esto cuando Android no le deja arrancar el servicio él solo. */
        const val EXTRA_ARRANCAR = "arrancar"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Sólo la primera vez: al girar la pantalla el intent conserva el extra, y
        // volvería a encender lo que el usuario acaba de apagar.
        if (savedInstanceState == null) {
            Observador.anotar(this, "APP_ABIERTA", Observador.version(this))
            consumirArrancar(intent)
        }
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                Surface(Modifier.fillMaxSize()) { Pantalla() }
            }
        }
    }
}

private fun tienePermisoMic(ctx: Context) =
    ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

private fun arrancarConPermiso(ctx: Context) {
    if (!tienePermisoMic(ctx)) {
        Toast.makeText(ctx, "Falta el permiso de micrófono: ábrelo desde la app", Toast.LENGTH_LONG).show()
        return
    }
    NiveladorService.arrancar(ctx)?.let { Toast.makeText(ctx, "No pude arrancar: $it", Toast.LENGTH_LONG).show() }
}

private fun db(v: Double?) = if (v == null) "—" else String.format(Locale.ROOT, "%.1f dB", v)

private enum class Vista { PRINCIPAL, AYUDA, HISTORIAL, EN_VIVO }

@Composable
private fun Pantalla() {
    var vista by remember { mutableStateOf(Vista.PRINCIPAL) }
    if (vista != Vista.PRINCIPAL) BackHandler { vista = Vista.PRINCIPAL }
    when (vista) {
        Vista.AYUDA -> Ayuda { vista = Vista.PRINCIPAL }
        Vista.HISTORIAL -> Historial { vista = Vista.PRINCIPAL }
        Vista.EN_VIVO -> EnVivo { vista = Vista.PRINCIPAL }
        Vista.PRINCIPAL -> Principal(abrirAyuda = { vista = Vista.AYUDA }, abrirHistorial = { vista = Vista.HISTORIAL },
            abrirEnVivo = { vista = Vista.EN_VIVO })
    }
}

@Composable
private fun Principal(abrirAyuda: () -> Unit, abrirHistorial: () -> Unit, abrirEnVivo: () -> Unit) {
    val ctx = LocalContext.current
    val alcance = rememberCoroutineScope()
    val vivo by Estado.flujo.collectAsState()
    // remember: sin él se creaba un Flow nuevo en cada recomposición (~7 por segundo,
    // porque `vivo` cambia cada 150 ms) y la lectura de DataStore se reiniciaba sin parar.
    val flujoAjustes = remember(ctx) { RepoAjustes.flujo(ctx) }
    val ajustes by flujoAjustes.collectAsState(initial = null)

    val permisos = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r[Manifest.permission.RECORD_AUDIO] == false)
            Toast.makeText(ctx, "Sin micrófono el nivelador no puede medir lo que suena", Toast.LENGTH_LONG).show()
    }
    LaunchedEffect(Unit) {
        val faltan = mutableListOf<String>()
        if (!tienePermisoMic(ctx)) faltan += Manifest.permission.RECORD_AUDIO
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) faltan += Manifest.permission.POST_NOTIFICATIONS
        if (faltan.isNotEmpty()) permisos.launch(faltan.toTypedArray())
    }

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Nivelador de volumen", style = MaterialTheme.typography.headlineSmall)

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Activo", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    Switch(checked = vivo.corriendo, onCheckedChange = { on ->
                        if (on) arrancarConPermiso(ctx) else ctx.startService(NiveladorService.intent(ctx, NiveladorService.SALIR))
                    })
                }
                vivo.error?.let { Text("❌ $it", color = MaterialTheme.colorScheme.error) }
                if (vivo.corriendo) {
                    val medido = vivo.medidoDb ?: -96.0
                    LinearProgressIndicator(
                        progress = { ((medido + 96) / 96).toFloat().coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text("Medido: ${db(vivo.medidoDb)}FS · paso ${vivo.paso} · ${vivo.salida}")
                    Text("Nivel que oyes: ${db(vivo.salidaDb)} · objetivo ${db(ajustes?.objetivoDb)}", fontWeight = FontWeight.Bold)
                    Text(
                        if (vivo.midiendo) "✅ Medición activa (sesión global)" else "⚠ Con música, el medidor no recibe señal",
                        color = if (vivo.midiendo) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    )
                    Text("Ahora: ${vivo.motivo}", style = MaterialTheme.typography.bodySmall)
                    if (vivo.f < Control.F_VE) Text("f = 0: el medidor no ve el volumen en esta salida (${vivo.fFuente})",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                    OutlinedButton(onClick = {
                        ctx.startService(NiveladorService.intent(ctx, if (vivo.pausado) NiveladorService.REANUDAR else NiveladorService.PAUSAR))
                    }) { Text(if (vivo.pausado) "B → A: volver a nivelar" else "A → B: escuchar sin nivelar") }
                }
            }
        }

        val a = ajustes
        if (a != null) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    var objetivo by remember(a.objetivoDb) { mutableFloatStateOf(a.objetivoDb.toFloat()) }
                    Text(String.format(Locale.ROOT, "Nivel objetivo: %.0f dB", objetivo))
                    Slider(objetivo, { objetivo = it }, valueRange = Control.OBJETIVO_MIN.toFloat()..Control.OBJETIVO_MAX.toFloat(),
                        onValueChangeFinished = {
                            Observador.anotar(ctx, "OBJETIVO", mapOf("origen" to "DESLIZADOR", "objetivo_antes" to a.objetivoDb, "objetivo" to objetivo.toDouble()))
                            alcance.launch { RepoAjustes.objetivo(ctx, objetivo.toDouble()) }
                        })
                    Text("También se fija solo: cuando cambias el volumen con los botones, ese nivel pasa a ser el objetivo.",
                        style = MaterialTheme.typography.bodySmall)

                    var intensidad by remember(a.intensidad) { mutableFloatStateOf(a.intensidad.toFloat()) }
                    Spacer(Modifier.padding(4.dp))
                    Text("Intensidad: ${intensidad.toInt()} de 5 " + if (intensidad < 2.5f) "(suave)" else if (intensidad > 3.5f) "(fuerte)" else "")
                    Slider(intensidad, { intensidad = it }, valueRange = 1f..5f, steps = 3,
                        onValueChangeFinished = {
                            Observador.anotar(ctx, "AJUSTES", mapOf("que" to "intensidad", "de" to a.intensidad, "a" to intensidad.toInt()))
                            alcance.launch { RepoAjustes.intensidad(ctx, intensidad.toInt()) }
                        })

                    var maximo by remember(a.pasoMax) { mutableFloatStateOf(a.pasoMax.toFloat()) }
                    Spacer(Modifier.padding(4.dp))
                    Text("Volumen máximo de seguridad: paso ${maximo.toInt()} de 15")
                    Slider(maximo, { maximo = it }, valueRange = 1f..15f, steps = 13,
                        onValueChangeFinished = {
                            Observador.anotar(ctx, "AJUSTES", mapOf("que" to "paso_max", "de" to a.pasoMax, "a" to maximo.toInt()))
                            alcance.launch { RepoAjustes.pasoMax(ctx, maximo.toInt()) }
                        })
                    Text("La app nunca sube por encima de este paso (tú sí puedes, con los botones).",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        Button(onClick = abrirEnVivo, modifier = Modifier.fillMaxWidth()) { Text("En vivo: ¿está ajustando? (gráfica y todo el estado)") }
        Button(onClick = abrirHistorial, modifier = Modifier.fillMaxWidth()) { Text("Historial de ajustes") }
        OutlinedButton(onClick = abrirAyuda, modifier = Modifier.fillMaxWidth()) { Text("Ayuda: que MIUI no la cierre") }
        OutlinedButton(onClick = { ctx.startActivity(Intent(ctx, DiagnosticoActivity::class.java)) }, modifier = Modifier.fillMaxWidth()) {
            Text("Diagnóstico y calibración")
        }
        DepuracionTarjeta(vivo)
    }
}

/**
 * v0.5: la sesión de depuración en línea. Graba el micrófono, deja marcar «alto»/«bajo»
 * (aquí y en la notificación) y manda TODO en un json: a GitHub sola, o por Telegram.
 */
@Composable
private fun DepuracionTarjeta(vivo: Vivo) {
    val ctx = LocalContext.current
    val activa by Depuracion.activa.collectAsState()
    val estado by Depuracion.estado.collectAsState()
    val marcas by Depuracion.numMarcas.collectAsState()
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("🐞 Depuración en línea", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Switch(checked = activa, onCheckedChange = { on ->
                    if (on) {
                        if (!tienePermisoMic(ctx)) { Toast.makeText(ctx, "Falta el permiso de micrófono", Toast.LENGTH_LONG).show(); return@Switch }
                        try { ctx.startForegroundService(NiveladorService.intent(ctx, NiveladorService.DEPURAR_ON)) }
                        catch (e: Exception) { Toast.makeText(ctx, "No pude: ${e.message}", Toast.LENGTH_LONG).show() }
                    } else ctx.startService(NiveladorService.intent(ctx, NiveladorService.DEPURAR_OFF))
                })
            }
            Text("Graba con el micrófono lo que suena de verdad y te deja decir cuándo está ALTO o BAJO " +
                "(también desde la notificación, sin salir del vídeo). Cada marca guarda 15 s antes y 5 s después.",
                style = MaterialTheme.typography.bodySmall)
            if (activa) {
                val mic = Depuracion.mic?.nivelDb
                Text("Micrófono: ${if (mic == null) "—" else String.format(Locale.ROOT, "%.0f dB", mic)} · " +
                    "oyes (estimado) ${db(vivo.salidaDb)} · objetivo ${db(vivo.objetivoDb)} · paso ${vivo.paso} · marcas $marcas")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { ctx.startService(NiveladorService.intent(ctx, NiveladorService.MARCA_ALTO)) }) { Text("🔊 Alto") }
                    Button(onClick = { ctx.startService(NiveladorService.intent(ctx, NiveladorService.MARCA_BAJO)) }) { Text("🔉 Bajo") }
                    OutlinedButton(onClick = { ctx.startService(NiveladorService.intent(ctx, NiveladorService.MARCA_BIEN)) }) { Text("👌 Bien") }
                }
            }
            val registro = remember { RegistroObjetivo.de(ctx.filesDir) }
            LaunchedEffect(Unit) { registro.cargar() }
            val guardado by registro.resumen.collectAsState()
            Text("📝 Registro del objetivo: siempre encendido · $guardado. Va dentro de «📤 Por Telegram» " +
                "aunque el interruptor de arriba esté apagado.", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = Depuracion.conGithub(ctx), onClick = { Depuracion.subir(ctx, "enviar") }) { Text("☁️ Subir") }
                OutlinedButton(onClick = { Depuracion.compartir(ctx, "enviar") }) { Text("📤 Por Telegram") }
            }
            if (estado.isNotEmpty()) Text(estado, style = MaterialTheme.typography.bodySmall)

            var abierta by remember { mutableStateOf(false) }
            OutlinedButton(onClick = { abierta = !abierta }) {
                Text(if (Depuracion.conGithub(ctx)) "GitHub: ${Depuracion.repo(ctx)} ✅" else "Configurar subida automática (GitHub)")
            }
            if (abierta) {
                var repo by remember { mutableStateOf(Depuracion.repo(ctx)) }
                var token by remember { mutableStateOf(Depuracion.token(ctx)) }
                OutlinedTextField(repo, { repo = it }, label = { Text("repo (dueño/nombre), PRIVADO") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(token, { token = it }, label = { Text("token (sólo Contents de ese repo)") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                Text("El token se queda en el teléfono: no lo pegues en el chat.", style = MaterialTheme.typography.bodySmall)
                Button(onClick = {
                    Depuracion.guardarGithub(ctx, repo, token); abierta = false
                    Toast.makeText(ctx, "Guardado. Prueba con «☁️ Subir».", Toast.LENGTH_LONG).show()
                }) { Text("Guardar") }
            }
        }
    }
}

@SuppressLint("BatteryLife") // pedir quedar fuera de la optimización es justo lo que pide el manifiesto
@Composable
private fun Ayuda(volver: () -> Unit) {
    val ctx = LocalContext.current
    val pm = ctx.getSystemService(PowerManager::class.java)
    var exenta by remember { mutableStateOf(pm.isIgnoringBatteryOptimizations(ctx.packageName)) }
    fun abrir(i: Intent): Boolean = try { ctx.startActivity(i); true } catch (_: ActivityNotFoundException) { false } catch (_: SecurityException) { false }
    val detalles = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Que MIUI no cierre el nivelador", style = MaterialTheme.typography.headlineSmall)
        Text("MIUI/HyperOS cierra las apps en segundo plano aunque tengan notificación. Haz estos tres pasos una vez:")

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("1. Optimización de batería", fontWeight = FontWeight.Bold)
                Text(if (exenta) "✅ Ya está fuera de la optimización." else "Toca el botón y acepta «Permitir».")
                if (!exenta) Button(onClick = {
                    abrir(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")))
                }) { Text("Quitar optimización de batería") }
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("2. Ahorro de batería: «Sin restricciones»", fontWeight = FontWeight.Bold)
                Text("En la pantalla de la app: Ahorro de batería → Sin restricciones.")
                Button(onClick = { abrir(detalles) }) { Text("Abrir ajustes de la app") }
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("3. Inicio automático", fontWeight = FontWeight.Bold)
                Text("Actívalo para «Nivelador». Si el botón no abre esa pantalla: Seguridad → Permisos → Inicio automático.")
                Button(onClick = {
                    val miui = Intent().setComponent(
                        ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")
                    )
                    if (!abrir(miui)) abrir(detalles)
                }) { Text("Abrir inicio automático") }
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("4. Candado en Recientes (opcional)", fontWeight = FontWeight.Bold)
                Text("Abre Recientes, mantén pulsada la tarjeta del Nivelador y toca el candado.")
            }
        }
        Text("Para encenderlo sin abrir la app: baja la barra de ajustes rápidos, toca el lápiz y arrastra el atajo «Nivelador».",
            style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { exenta = pm.isIgnoringBatteryOptimizations(ctx.packageName) }) { Text("Volver a comprobar") }
            Button(onClick = volver) { Text("Listo") }
        }
    }
}
