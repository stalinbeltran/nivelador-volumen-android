# Nivelador de volumen (Android)

App para mantener un nivel de escucha constante en todo el teléfono (Xiaomi Redmi 12,
MIUI/HyperOS, Android 13+), sin root: baja el volumen cuando lo que suena va muy fuerte y
lo sube cuando va muy bajo.

## v0.4.10 (2026-12-25): registro SIEMPRE encendido de por qué cambia el objetivo

⏳ **PENDIENTE: recoger 3–5 días de datos y analizarlos.** Al conectar auriculares o sin audio, el objetivo cambia sin
que el dueño lo toque. Esta versión **no cambia cómo nivela**: sólo lo anota todo, sin activar nada, y se manda con
«📤 Por Telegram». Lo ya medido, qué se anota y **el procedimiento entero** (dueño, Claude y cómo preparar un dev
nuevo), en [`diagnosticos/2026-12-25-objetivo-baja-solo/`](diagnosticos/2026-12-25-objetivo-baja-solo/).

⚠ **NO probado en el teléfono**: compila, tests en verde (incluido el servicio real sobre un Android simulado), misma firma.

## v0.4.9 (2026-12-17): el audio iba a unos auriculares bluetooth y la app creía que era el altavoz

Lo encontró la primera sesión de depuración en línea. Detalle, datos y figura en
[`diagnosticos/2026-12-17-bluetooth-oculto/`](diagnosticos/2026-12-17-bluetooth-oculto/).

- Android devolvía una ruta **vacía** para la música con unos CETW581 conectados, y la app suponía el altavoz:
  curva de dB y f del altavoz. Ahora **deduce** la salida de lo conectado (bluetooth / cable / USB antes que el
  altavoz) y la marca `DEDUCIDA`.
- En bluetooth el f de partida es 0: el medidor no ve el volumen (medido: bajó 9 dB y vio 1,4).
- Se olvida una vez el f = 0 que se había guardado para el altavoz con el bluetooth oculto.
- El límite de **volumen seguro** de Android en auriculares («pedí 15 y el sistema dejó 11») ahora se nombra
  y dice cómo quitarlo: subir a mano y aceptar el aviso.

⚠ **NO probado en el teléfono**: compila, 30/30 tests, firma `9c7cf7d9…7a2b`.

## v0.4.8 (2026-12-17): DEPURACIÓN EN LÍNEA — tú marcas «alto»/«bajo», la app lo manda todo

**Por qué.** Con el objetivo en −63 dB un vídeo seguía sonando, y un tramo muy bajo
(~5:40 de un vídeo de YouTube) no subía. Sin datos del teléfono sólo se podía simular
([`diagnosticos/2026-12-17-f-cero/`](diagnosticos/2026-12-17-f-cero/)). Ahora la app recoge
lo que hace falta para verlo, con tu juicio al lado.

**Qué hace** (tarjeta «🐞 Depuración en línea» de la pantalla principal):

- **Micrófono**: mide lo que suena DE VERDAD en la habitación (el medidor de siempre ve la
  señal digital, no el altavoz) y guarda los últimos 40 s en memoria. Sin calibrar: sus dB
  sirven para comparar momentos, no son dB SPL. ⚠ Graba también lo que se hable cerca.
- **Marcas** 🔊 ALTO · 🔉 BAJO · 👌 BIEN, en la pantalla **y en la notificación** (sin salir
  del vídeo). Cada una guarda el estado entero en ese instante y un clip de 15 s antes y
  5 s después.
- **Un solo json** con todo: estado, salida, f y su fuente, curva de dB, preferencias
  (incluida la última calibración), lo que pasa en el audio del teléfono (volúmenes de cada
  stream, No molestar, quién reproduce y quién graba), las marcas con su clip `.wav` en
  base64, la traza entera (gzip+base64, con la columna `mic_db` nueva) y el historial.
- **Se manda solo**: con GitHub configurado (repo PRIVADO + token sólo de ese repo) se sube
  cada marca 5 s después y con «📤 Enviar». Sin GitHub, «Enviar» abre Telegram con el json:
  el coordinador lo guarda y se lo pasa a Claude (`data/archivos/`).
- Para leerlo: `python3 -I herramientas/leer_sesion.py <sesion.json>` (traza.csv,
  historial.tsv, los .wav y un resumen).

```
tú → (app) 🐞 Depuración en línea: ON          ← ejemplo, NO ejecutado en el teléfono
app ← 🎙 sesión de depuración en marcha · notificación con 🔊 ALTO · 🔉 BAJO · 📤 Enviar
tú → (YouTube, 5:40) baja la persiana → 🔉 BAJO
app ← 🔉 marca 1 «BAJO» a las 15:40:12 · se sube en 5 s
app ← ☁️ subido 15:40:18: sesiones/2026-12-17/nivelador-…-marca1-bajo.json (900 KB)
```

**Y la calibración silenciosa.** La calibración pedía «volumen 8 o más» pero el código
dejaba desde el paso 4, y ahí el ruido sale a ≈ −62 dB y luego a −74…−84: corría sin que
se oyera nada. Ahora exige 8 de verdad, dice a cuántos dB sale el ruido en cada paso y si
el reproductor está sonando (y por dónde), y guarda el resultado para el json.

⚠ Verificado: compila, 30 tests en la JVM (4 nuevos, `AnilloAudioTest`), firma con la
huella de `firma.sha256`. **No probado en el teléfono**: ni el micrófono en segundo plano,
ni los botones de la notificación, ni la subida.

## v0.4.7 (2026-12-13): la CAUSA del fallo de hoy — el Diagnóstico le quitaba el medidor

**Lo que pasó.** El diagnóstico compartido ese día decía `midiendo desde hace 10870 s`: la
pantalla «Diagnóstico y calibración» llevaba **3 h abierta en segundo plano** con su
propio medidor. Y el medidor de la mezcla global **sólo lo lee el último que lo pidió**:
los demás reciben un error. Así que el nivelador, encendido, no midió nada en esas 3 h, lo
tomaba por **silencio** y no bajó la música. Los días anteriores esa pantalla no se quedó
abierta. Mecanismo leído en el código de Android (detalle y referencias en
[`Medidor.kt`](app/src/main/java/io/github/stalinbeltran/nivelador/Medidor.kt));
**no reproducido en el teléfono**. Y no era bluetooth: ese diagnóstico sólo veía
auricular interno, altavoz y telefonía (tipos 1, 2, 18).

**Arreglo**, tres capas:

| | |
|---|---|
| El Diagnóstico suelta el medidor al salir de su pantalla | antes, sólo al destruirse. Con una calibración en marcha lo suelta al acabar |
| Un error del medidor ya NO es silencio | el nivelador dice «⛔ el medidor falla» (y si lo tiene el Diagnóstico, que lo cierres), en la notificación, en «En vivo» y en la traza |
| El nivelador lo recupera solo | si lleva 1 s fallando y no lo tiene el Diagnóstico (otra app, p. ej. un ecualizador), recrea su medidor —el último lo gana— como mucho cada 10 s, y lo anota (🔁 en el historial). `RecuperacionTest` |

## v0.4 (2026-12-13): «En vivo», y el nivelador ya no se para solo

**Por qué.** El 2026-12-13 el nivelador estaba activo y no bajó un tramo de música
fuerte tras una voz baja. Reproducido en el simulador (`EscenarioTest`), el altavoz lo
baja en < 0,5 s, así que la causa estaba fuera de lo que el simulador modela. Y hay una
que encaja con «activo pero no regula»: hasta v0.3, si dos bajadas seguidas **no se
veían** en la medida (un bluetooth que aplica el volumen en el auricular), el control
se declaraba «ciego», devolvía el volumen y **no tocaba nada más hasta pausar o cambiar
de salida**. No se ha comprobado que fuera eso: la pantalla nueva sirve para verlo.

**En vivo** (botón en la pantalla principal):

- **Gráfica de nivel**: lo que oyes (estimado) contra el objetivo y la zona en la que no
  toca nada, más lo que mide el medidor. 1, 5 o 30 min; se puede congelar.
- **Gráfica del paso de volumen** con cada ajuste marcado: ↓ bajó, ↑ subió, ✋ tú,
  ⚙ cambió f, 🎧 cambió la salida, ⛔ el sistema no lo dejó.
- **Todo el estado con el que decide**: a qué salida manda Android la música y todas las
  conectadas (tipo, producto, id), qué **f** usa y de dónde sale, la curva de dB por
  paso, si Android dice que suena música, si el medidor recibe señal, **cada cuánto
  mide de verdad** (si MIUI frena el servicio se ve aquí), objetivo, zona, la decisión
  de cada momento y la última comprobación de una bajada.
- **Compartir traza (CSV)**: los últimos ~30 min, una fila cada 150 ms con todo lo
  anterior. Vive en memoria del proceso: sobrevive a apagar y encender el nivelador,
  **no** a que Android mate la app.

**El control (`Control.kt`)**, dos cambios con su test:

| | |
|---|---|
| Lo que oyes lleva el volumen entero | `oyes = medido − f·dB(paso) + dB(paso)`. Hasta v0.3 era `+ f·dB(paso)`: con un bluetooth calibrado a f ≈ 0, bajar el volumen no cambiaba nada en el modelo y bajaba hasta el mínimo |
| Nunca se para | si el medidor no ve dos bajadas seguidas, pasa a **f = 0**, devuelve lo que bajó a ciegas, **sigue bajando lo fuerte** y lo recuerda para ese dispositivo (gana a la calibración hasta que vuelvas a calibrar; botón «Olvidar el f detectado») |
| f = 0 → 1 NO se hace solo | se **avisa** en «última comprobación». Hecho por error en un bluetooth, sube el volumen hasta el máximo de seguridad (medido en el simulador: con golpes a ~1 Hz la comprobación se sincroniza con el ritmo y «ve» bajadas que no existen) |

⚠ Verificado en la JVM (23 tests en v0.4; 26 desde v0.4.7, `./gradlew testDebugUnitTest`) y compilado. **No
probado en el teléfono**: ni la pantalla, ni el bluetooth de verdad.

Límites conocidos, sin arreglar: el objetivo se recorta a −80 dB, así que al pasar a
f = 0 con un paso muy bajo el desplazamiento puede quedarse corto; y el f detectado se
recuerda por **tipo + nombre de producto**, no por dispositivo concreto (dos auriculares
del mismo modelo lo comparten).

## Cómo funciona (v0.2)

Mide la mezcla de TODO lo que suena con el `Visualizer` de la sesión 0 y mueve el volumen
de música del sistema. **Sin sesiones de audio** (decisión del 2026-12-06): funciona igual
con Spotify, YouTube o cualquier app, a cambio de ajustar por pasos (~3 dB arriba).

Lo que lo hace posible está **medido** en el Redmi 12 ([`diagnosticos/`](diagnosticos/)):

- el medidor ve el audio, también con la app en segundo plano (v0.1.1);
- mide la señal **después** del volumen del sistema, con pendiente 0,96 y R² 1,00 contra
  `getStreamVolumeDb` (calibración v0.1.2). Así que el nivel de la **música en sí** sale
  restando el volumen, y el paso que hace falta se calcula en vez de tantearse.

Las reglas del control (`Control.kt`), probadas en la JVM contra un teléfono simulado con
esa curva medida (`ControlTest`, `./gradlew testDebugUnitTest`):

| | |
|---|---|
| Baja rápido | un salto de +10 dB se corrige en < 1 s |
| Sube despacio | un pasaje 10 dB más bajo se sube en 2–4 s, de paso en paso |
| Sin bombeo | zona muerta: fluctuaciones de ±4 dB no mueven nada |
| Puerta de ruido | en silencio, sin música o cerca del suelo del medidor no sube |
| Máximo de seguridad | nunca pone un paso por encima del elegido (tú sí puedes) |
| Tus botones mandan | si cambias el volumen a mano, ese nivel pasa a ser el objetivo |
| Se comprueba solo | si tras bajar el volumen lo medido no baja (salida que el medidor no ve, p. ej. bluetooth sin calibrar), a la segunda vez vuelve al paso de antes y **sigue con f = 0** (hasta v0.3: **paraba**) |
| Volumen seguro | si el sistema no aplica un cambio (aviso de volumen con auriculares), no lo toma por tuyo |

⚠ Esto prueba la lógica. Cómo **suena** y si el servicio sobrevive 30 min con la pantalla
apagada sólo se comprueba en el teléfono.

## Instalar en el teléfono

1. Abre en el móvil
   **https://github.com/stalinbeltran/nivelador-volumen-android/releases/latest/download/nivelador.apk**
2. Si Android lo pide, permite **«Instalar apps desconocidas»** para Chrome (o el gestor
   de archivos). MIUI enseña un aviso con cuenta atrás: es normal.
3. Abre **«Nivelador · prueba»** y acepta el permiso de **micrófono**: el `Visualizer`
   lo exige para medir lo que suena; no graba tu voz.

Las versiones siguientes se instalan **encima** sin desinstalar, porque todas se firman
con la misma clave (ver «Firma»).

## Usarla

1. Ábrela y acepta **micrófono** (el medidor lo exige; no graba tu voz) y **notificaciones**.
2. **«Ayuda: que MIUI no la cierre»**: los tres pasos de batería e inicio automático. Una vez.
3. Enciende **Activo**. Sale una notificación fija con el nivel, **Pausar** y **Salir**.
4. Pon música y fija el nivel que te guste **con los botones de volumen**: ése es el objetivo.
5. Opcional: el atajo **«Nivelador»** en los ajustes rápidos (lápiz → arrastrarlo).
6. **«Historial de ajustes»** (v0.3): cada cambio de volumen que hizo la app (↓ bajó, ↑ subió),
   los tuyos (✋, que fijan el objetivo) y los que el sistema no dejó (⛔), con la hora, el
   nivel y el objetivo. Resumen de hoy y de la última hora, gráfica del paso en 1/6/24 h y
   **Compartir** para mandarlo. Se guarda en el teléfono (hasta ~5000 ajustes; los más
   viejos se descartan) y sobrevive a cerrar la app, **no** a desinstalarla.

**No arranca solo al encender el teléfono**: en Android 15 un servicio de este tipo no
puede (decisión del 2026-12-06). Se enciende desde la app o el atajo.

**Con auriculares bluetooth, calibra una vez** (Diagnóstico y calibración → Calibrar, con
los auriculares puestos): algunos aplican el volumen en el propio auricular y entonces el
medidor no lo ve. La calibración lo mide y el nivelador lo usa para esa salida.

## La pantalla de diagnóstico (lo que era la prueba)

Desde «Diagnóstico y calibración»:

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

⚠⚠ **CLAVE NUEVA desde v0.4.6 (2026-12-13).** La de v0.1.1–v0.3.5 vivía sólo en
`~/.config/nivelador/` de un dev que se destruyó, y se perdió con él. Pasar de v0.3.x a
v0.4.6 obliga a **desinstalar una vez** (se pierden ajustes, calibración e historial).
La clave nueva está **respaldada en el almacén**: `foveal-vision-data/claves/nivelador/`
(con su contraseña y cómo usarla en un dev nuevo). Huella en [`firma.sha256`](firma.sha256).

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

## Limitaciones conocidas

- Sin sesiones de audio, el ajuste es por pasos del sistema (~3 dB entre 10 y 15, más
  gruesos abajo). Con el volumen muy bajo (pasos 1–3) la música queda cerca del suelo
  del medidor y el nivelador se queda quieto.
- Sin arranque automático al encender (Android 15).
- En otros equipos el `Visualizer` de la sesión 0 puede dar ceros: la app lo avisa
  («el medidor no recibe señal»).
- Sin probar todavía en el teléfono: los 30 min con la pantalla apagada y el sonido real
  del control (bombeo audible o no).
