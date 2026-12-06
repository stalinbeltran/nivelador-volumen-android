package io.github.stalinbeltran.nivelador

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Atajo de ajustes rápidos: enciende y apaga el nivelador sin abrir la app. */
class AtajoTile : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        pintar()
    }

    override fun onClick() {
        super.onClick()
        if (Estado.flujo.value.corriendo) {
            startService(NiveladorService.intent(this, NiveladorService.SALIR))
        } else if (NiveladorService.arrancar(this) != null) {
            // Android puede no dejar arrancar un servicio en primer plano desde aquí:
            // entonces se abre la app, que sí puede, y lo arranca ella.
            val i = Intent(this, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_ARRANCAR, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE))
            } else {
                // Antes de Android 14 la versión con PendingIntent no existe: ésta es la única.
                @Suppress("DEPRECATION")
                @SuppressLint("StartActivityAndCollapseDeprecated")
                startActivityAndCollapse(i)
            }
        }
        pintar(encendiendo = !Estado.flujo.value.corriendo)
    }

    private fun pintar(encendiendo: Boolean = false) {
        val t = qsTile ?: return
        val on = encendiendo || Estado.flujo.value.corriendo
        t.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= 29) t.subtitle = if (on) "Activo" else "Apagado"
        t.updateTile()
    }
}
