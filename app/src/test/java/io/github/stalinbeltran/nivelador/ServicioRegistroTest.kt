package io.github.stalinbeltran.nivelador

import android.content.Context
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.Visualizer
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayOutputStream
import java.time.Duration
import java.util.zip.GZIPInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.AudioDeviceInfoBuilder

/** El medidor, con el nivel que diga el test. */
@Implements(Visualizer::class)
class MedidorFalso {
    companion object {
        var rmsDb = -96.0
        @JvmStatic @Implementation fun getCaptureSizeRange() = intArrayOf(128, 1024)
    }
    @Implementation fun __constructor__(sesion: Int) {}
    @Implementation fun setEnabled(b: Boolean) = 0
    @Implementation fun setCaptureSize(n: Int) = 0
    @Implementation fun setMeasurementMode(m: Int) = 0
    @Implementation fun getMeasurementPeakRms(m: Visualizer.MeasurementPeakRms): Int { m.mRms = (rmsDb * 100).toInt(); return Visualizer.SUCCESS }
    @Implementation fun release() {}
}

/** El servicio DE VERDAD sobre un Android simulado: lo que tiene que quedar escrito en los
 *  dos casos del dueño (diagnosticos/2026-12-25-objetivo-baja-solo). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [MedidorFalso::class])
class ServicioRegistroTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val audio = ctx.getSystemService(AudioManager::class.java)

    private fun pasan(s: Double) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis((s * 1000).toLong()))
    private fun suena(db: Double?) { MedidorFalso.rmsDb = db ?: -96.0; shadowOf(audio).setIsMusicActive(db != null) }
    private fun lineas(): List<String> {
        val b = ByteArrayOutputStream(); RegistroObjetivo.de(ctx.filesDir).comprimirEn(b)
        return GZIPInputStream(b.toByteArray().inputStream()).bufferedReader().readLines()
    }
    private fun List<String>.de(s: String) = filter { it.contains("\"suceso\":\"$s\"") }
    private fun num(l: String, k: String) = Regex("\"$k\":(-?[0-9.]+)").find(l)?.groupValues?.get(1)?.toDouble()

    @Test fun `los dos casos del dueno quedan escritos con su causa`() {
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 10, 0)
        suena(-40.0) // con f = 1 y paso 10 (−15 dB): contenido −25, y oyes −40 = objetivo
        val c = Robolectric.buildService(NiveladorService::class.java, NiveladorService.intent(ctx, NiveladorService.ARRANCAR)).create().startCommand(0, 1)
        // DataStore lee en otro hilo: se le deja tiempo real para la primera emisión.
        for (i in 0 until 50) { pasan(0.15); if (lineas().de("ARRANQUE").isNotEmpty()) break; Thread.sleep(50) }
        assertEquals("empieza solo, sin activar nada", 1, lineas().de("ARRANQUE").size)
        pasan(5.0)

        // B: sin audio desde hace 60 s, algo que no es la app baja el paso.
        suena(null); pasan(60.0)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 6, 0)
        ctx.sendBroadcast(Intent("android.media.VOLUME_CHANGED_ACTION").putExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", 3)
            .putExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", 6).putExtra("android.media.EXTRA_PREV_VOLUME_STREAM_VALUE", 10))
        pasan(6.0)
        var l = lineas()
        val b = l.de("OBJETIVO").single { it.contains("\"origen\":\"PASO_AJENO\"") }
        assertTrue(b, b.contains("\"musica\":false"))
        assertTrue("el nivel era viejo: $b", num(b, "nivel_edad_s")!! > 55)
        assertTrue(b, num(b, "objetivo")!! < num(b, "objetivo_antes")!! - 5)
        assertEquals(1, l.de("PASO_AJENO").size)
        assertEquals(1, l.de("AVISO_VOLUMEN").size)
        assertEquals("un recorte de alrededor", 1, l.de("RECORTE").size)

        // A: se conectan los auriculares y, un poco después, el sistema baja el paso.
        suena(-30.0); pasan(3.0)
        val bt = AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP).build()
        shadowOf(audio).addOutputDevice(bt, true)
        pasan(1.5)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, audio.getStreamVolume(AudioManager.STREAM_MUSIC) - 3, 0)
        pasan(6.0)
        l = lineas()
        assertEquals(1, l.de("SALIDA_CONECTADA").count { it.contains("\"ya_estaban\":false") })
        assertEquals(1, l.de("SALIDA_ADOPTADA").size)
        val a = l.de("OBJETIVO").last { it.contains("\"origen\":\"PASO_AJENO\"") }
        assertTrue("cerca del cambio de salida: $a", num(a, "ms_salida")!! < 3000)
        assertTrue(a, a.contains("\"musica\":true"))

        // El latido, y la parada con motivo.
        suena(null); pasan(16 * 60.0)
        assertTrue(lineas().de("LATIDO").isNotEmpty())
        c.get().onStartCommand(NiveladorService.intent(ctx, NiveladorService.SALIR), 0, 2)
        assertEquals(1, lineas().de("PARADA").size)
        System.getenv("NIV_MUESTRA_REGISTRO")?.let { java.io.File(it).writeText(lineas().joinToString("\n", postfix = "\n")) }
    }
}
