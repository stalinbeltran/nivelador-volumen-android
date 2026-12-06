# Nivelador de volumen (Android) — hoy: la PRUEBA

App para mantener un nivel de escucha constante en todo el teléfono (Xiaomi Redmi 12,
MIUI/HyperOS, Android 13+), sin root. **Lo que hay hoy no es el nivelador**: es una
APK de prueba que contesta, en el teléfono real, las preguntas de las que depende todo
lo demás:

1. ¿El `Visualizer` sobre la **sesión 0** (la mezcla global) ve el audio, o da ceros?
2. ¿Lo sigue viendo con la app en **segundo plano**? (el nivelador vivirá ahí)
3. ¿Mide la señal **antes o después** del volumen del sistema? (tabla nivel × paso)
4. ¿Cuántos **pasos** tiene el volumen de música y cuántos **dB** es cada uno?
5. ¿La app puede **mover** el volumen del sistema?
6. *(v0.1.2)* La 3 con señal **constante**: la app reproduce su propio ruido a −24 dBFS
   y baja ella misma el volumen paso a paso (nunca por encima del actual, y lo restaura).

Si la 1 sale en ceros, el plan sin «sesiones de audio» no funciona en este equipo y
habría que pasar a AudioPlaybackCapture (hoy fuera de alcance).

## Instalar en el teléfono

1. Abre en el móvil
   **https://github.com/stalinbeltran/nivelador-volumen-android/releases/latest/download/nivelador.apk**
2. Si Android lo pide, permite **«Instalar apps desconocidas»** para Chrome (o el gestor
   de archivos). MIUI enseña un aviso con cuenta atrás: es normal.
3. Abre **«Nivelador · prueba»** y acepta el permiso de **micrófono**: el `Visualizer`
   lo exige para medir lo que suena; no graba tu voz.

Las versiones siguientes se instalan **encima** sin desinstalar, porque todas se firman
con la misma clave (ver «Firma»).

## Usar la prueba (≈ 3 min)

1. Pon música en Spotify (o YouTube) y vuelve a la app ~10 s.
2. Sal a la pantalla de inicio ~30 s **con la música sonando** y vuelve.
3. Cambia el volumen con los botones físicos: varios pasos, unos segundos en cada uno.
4. Toca **«Probar control de volumen»** (baja un paso y lo restaura).
5. **Pausa la música** y toca **«Calibrar»**: suena un ruido suave ~15 s mientras el
   volumen baja solo. Otra pulsación la cancela.
6. **«Compartir diagnóstico»** → Telegram.

El diagnóstico se commitea en [`diagnosticos/`](diagnosticos/) con su fecha: es un dato
de ESTE teléfono que no se puede medir desde ningún otro sitio.

## Firma

⚠ **Estado al 2026-12-06: el CI todavía NO está activo.** El token con el que trabaja
Claude no tiene los permisos *Workflows* ni *Secrets*, así que el workflow espera en
[`ci/apk.yml`](ci/apk.yml) (fuera de `.github/workflows/` para poder empujarlo) y las
Releases (**v0.1.1**, **v0.1.2**…) se compilan a mano en el dev con **la misma clave
fija** (huella comprobada contra `firma.sha256`) y `NIV_VERSION_CODE=<n>` (< 100). Al dar esos permisos: mover `ci/apk.yml` a
`.github/workflows/` y cargar los dos secretos.

Todas las APK que van al teléfono las compila GitHub Actions
([`.github/workflows/apk.yml`](.github/workflows/apk.yml)) con una **clave fija** que
vive como secreto de Actions (`NIV_KEYSTORE_B64`, `NIV_KEYSTORE_PASSWORD`). El CI
comprueba que la huella SHA-256 del certificado coincide con [`firma.sha256`](firma.sha256).

⚠ **Un secreto de Actions no se puede volver a leer.** Si la clave se pierde, la
siguiente APK no se instalará encima: habrá que **desinstalar una vez** y se pierden los
ajustes de la app. Para una app personal es un precio aceptable, y queda escrito aquí.

## Compilar en local

```bash
./gradlew assembleDebug        # sin clave: para comprobar que compila
./gradlew assembleRelease      # se NIEGA sin NIV_KEYSTORE_FILE / NIV_KEYSTORE_PASSWORD
```

⚠ **No instales en el teléfono una APK compilada en local**: va firmada con la clave
de depuración de esa máquina, y después la de GitHub no se instalaría encima.

Requisitos: JDK 17 y el SDK de Android (`platforms;android-36`) con `sdk.dir` en
`local.properties`.

## Limitaciones conocidas (de la app completa, ver el manifiesto)

- Sin sesiones de audio (decidido el 2026-12-06), el ajuste fino se pierde: sólo quedan
  los pasos de volumen del sistema. Cuántos son y cuánto mide cada uno lo dice la prueba.
- En algunos equipos el `Visualizer` de la sesión 0 da ceros: es justo lo que la prueba mide.
