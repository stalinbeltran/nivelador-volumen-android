package io.github.stalinbeltran.nivelador

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Los ajustes que elige el usuario (DataStore). */
data class Ajustes(
    val objetivoDb: Double = -40.0,  // nivel de salida que se busca, en dBFS del medidor
    val intensidad: Int = 3,         // 1 suave … 5 fuerte
    val pasoMax: Int = 12,           // de 15: la app nunca pone un paso más alto
)

private val Context.almacen by preferencesDataStore(name = "ajustes")

object RepoAjustes {
    private val OBJETIVO = floatPreferencesKey("objetivo_db")
    private val INTENSIDAD = intPreferencesKey("intensidad")
    private val PASO_MAX = intPreferencesKey("paso_max")
    private val QUIERE_ACTIVO = booleanPreferencesKey("quiere_activo")

    fun flujo(ctx: Context): Flow<Ajustes> = ctx.almacen.data.map { p ->
        Ajustes(
            objetivoDb = (p[OBJETIVO] ?: -40f).toDouble(),
            intensidad = p[INTENSIDAD] ?: 3,
            pasoMax = p[PASO_MAX] ?: 12,
        )
    }

    suspend fun objetivo(ctx: Context, db: Double) = ctx.almacen.edit { it[OBJETIVO] = db.toFloat() }
    suspend fun intensidad(ctx: Context, v: Int) = ctx.almacen.edit { it[INTENSIDAD] = v.coerceIn(1, 5) }
    suspend fun pasoMax(ctx: Context, v: Int) = ctx.almacen.edit { it[PASO_MAX] = v }
}
