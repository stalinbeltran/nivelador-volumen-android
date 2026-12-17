package io.github.stalinbeltran.nivelador

import android.app.Activity
import android.os.Bundle
import android.widget.Toast

/**
 * El botón «Enviar» de la notificación. Es una pantalla (transparente) porque Android no
 * deja abrir «compartir» desde un servicio. Con GitHub configurado sube y se cierra; sin
 * él, abre Telegram con el json.
 */
class EnviarActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val porTelegram = intent?.getBooleanExtra(TELEGRAM, false) == true
        if (!porTelegram && Depuracion.conGithub(this)) {
            Toast.makeText(this, "Subiendo la sesión a GitHub…", Toast.LENGTH_SHORT).show()
            Depuracion.subir(this, "enviar")
            finish()
        } else {
            Depuracion.compartir(this, "enviar") { finish() }
        }
    }

    companion object { const val TELEGRAM = "telegram" }
}
