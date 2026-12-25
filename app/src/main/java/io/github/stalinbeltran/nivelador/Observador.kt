package io.github.stalinbeltran.nivelador

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat

/**
 * Lo que ve el registro del objetivo (RegistroObjetivo) desde Android. Sólo LEE: nada de
 * aquí toca el volumen, el control ni los ajustes, y ninguna función puede lanzar.
 */
object Observador {
    /** Uptime del último cambio de volumen que hizo la APP, y a qué paso. */
    @Volatile var propioMs = 0L; private set
    @Volatile var propioPaso = -1; private set
    /** Uptime de la última salida conectada, quitada o adoptada (0 = ninguna todavía). */
    @Volatile var salidaMs = 0L
    private const val PROPIO_MS = 1000L

    fun propio(paso: Int) { propioPaso = paso; propioMs = SystemClock.uptimeMillis() }

    private fun hace(uptime: Long): Long? = if (uptime == 0L) null else SystemClock.uptimeMillis() - uptime

    /** Anota un suceso con TODO su contexto. `datos` gana al contexto si repite clave. */
    fun anotar(ctx: Context, tipo: String, datos: Map<String, Any?> = emptyMap()) {
        try {
            val m = linkedMapOf<String, Any?>()
            m.putAll(datos)
            for ((k, v) in contexto(ctx)) if (k !in m) m[k] = v
            RegistroObjetivo.de(ctx.applicationContext.filesDir).suceso(System.currentTimeMillis(), tipo, m)
        } catch (_: Throwable) {}
    }

    private fun <T> leer(f: () -> T): T? = try { f() } catch (_: Throwable) { null }

    private fun contexto(ctx: Context): Map<String, Any?> {
        val a = ctx.getSystemService(AudioManager::class.java)
        val v = Estado.vivo.value
        return linkedMapOf(
            "paso" to leer { a.getStreamVolume(AudioManager.STREAM_MUSIC) },
            "objetivo" to v.objetivoDb,
            "musica" to leer { a.isMusicActive },
            "medido" to v.medidoDb,
            "f" to v.f,
            "motivo" to v.motivo,
            "nivelador" to if (!v.corriendo) "apagado" else if (v.pausado) "pausado" else "activo",
            "salida" to v.salidaDetalle,
            "rutas" to v.rutasMedia,
            "conectadas" to v.salidasConectadas,
            "ms_salida" to hace(salidaMs),
            "ms_propio" to hace(propioMs),
            "paso_propio" to propioPaso,
            "diagnostico_abierto" to Medidor.diagnosticoLoTiene,
            "pantalla" to leer { ctx.getSystemService(PowerManager::class.java).isInteractive },
            "bloqueado" to leer { ctx.getSystemService(KeyguardManager::class.java).isKeyguardLocked },
            "timbre_modo" to leer { a.ringerMode },
            "audio_modo" to leer { a.mode },
            "otros_volumenes" to leer {
                linkedMapOf("timbre" to a.getStreamVolume(AudioManager.STREAM_RING),
                    "notificacion" to a.getStreamVolume(AudioManager.STREAM_NOTIFICATION),
                    "alarma" to a.getStreamVolume(AudioManager.STREAM_ALARM),
                    "llamada" to a.getStreamVolume(AudioManager.STREAM_VOICE_CALL))
            },
            "reproduce_usos" to leer { a.activePlaybackConfigurations.map { it.audioAttributes.usage } },
        )
    }

    fun version(ctx: Context): Map<String, Any?> = mapOf(
        "app" to leer { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName },
        "android" to Build.VERSION.SDK_INT, "build" to Build.DISPLAY)

    /**
     * El aviso de Android de que cambió un volumen: trae cada paso exacto, también los que
     * pasan entre dos tics (150 ms). NO está documentado: si HyperOS no lo manda, se pierde
     * sólo este detalle. Los cambios de la app no se anotan (ya van al historial).
     */
    class AvisoDeVolumen(private val alCambiar: () -> Unit) : BroadcastReceiver() {
        override fun onReceive(ctx: Context, i: Intent) {
            try {
                if (i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1) != AudioManager.STREAM_MUSIC) return
                val a = i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1)
                val de = i.getIntExtra("android.media.EXTRA_PREV_VOLUME_STREAM_VALUE", -1)
                if (a == de) return
                if (a == propioPaso && SystemClock.uptimeMillis() - propioMs < PROPIO_MS) return
                anotar(ctx, "AVISO_VOLUMEN", mapOf("de" to de, "a" to a))
                alCambiar()
            } catch (_: Throwable) {}
        }

        fun registrar(ctx: Context) {
            try {
                ContextCompat.registerReceiver(ctx, this, IntentFilter("android.media.VOLUME_CHANGED_ACTION"), ContextCompat.RECEIVER_NOT_EXPORTED)
            } catch (_: Throwable) {}
        }

        fun quitar(ctx: Context) { try { ctx.unregisterReceiver(this) } catch (_: Throwable) {} }
    }
}
