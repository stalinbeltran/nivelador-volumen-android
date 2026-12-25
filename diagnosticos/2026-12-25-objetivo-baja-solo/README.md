# 2026-12-25 · El objetivo baja solo: qué se sabe y cómo depurarlo

> **ESTADO: PROPUESTA. El registro (§3) NO está implementado; espera el visto bueno del dueño.**
> El comportamiento de la app no se toca en esta fase: sólo se registra. El arreglo viene después, con los datos.

**Lo que ve el dueño:** (A) al conectar los auriculares Android baja el volumen y la app cambia el objetivo;
(B) sin audio en el teléfono, el objetivo baja sin que él lo toque.

![figura](figura.png)

## 1. Lo que ya se sabe

La app da por hecho que **todo cambio de paso que no hizo ella lo hiciste tú**, y ese volumen pasa a ser el
objetivo (`Control.kt`, `paso()`, bloque «1. ¿Lo cambió el usuario?»). Ese bloque va **antes** de mirar si suena algo.

| | medido en el teléfono (historial 13–17 dic) | simulado con el `Control.kt` real (`Sim.kt`) |
|---|---|---|
| **B, sin audio** | **Confirmado: 5 bajadas.** La app usó un nivel congelado: el mismo −39,6 dB a las 07:40 y a las 10:50 del 15-dic | −40 → −63 con tres bajadas del paso en silencio |
| **B, y no hace falta que el volumen baje** | 13-dic 14:57: el paso hizo 14→13→**14** y el objetivo quedó **12 dB más abajo** | — |
| **A, auriculares con música** | No visible: hasta v0.4.8 la app no reconocía los auriculares. Sí se ve el orden peligroso (14-dic 08:44: cambia la salida y 0,5 s después el paso, 6→4; sin nivel aún, no movió el objetivo) | −40 → −58 si el paso cambia un tic **después** que la salida; nada si cambia en el mismo tic |
| **A bis, Android baja el volumen sin cambiar la salida** | No se distingue | −40 → −50 |
| **C, la app cambia de modelo (f 1 → 0)** | 2 veces: −51 → −60 y −27 → −37 | −40 → −55 |

**Lo que NO se sabe, y es para lo que hace falta el registro: QUIÉN movió el volumen.** Varias bajadas tienen forma
de tecla mantenida (un paso y ~1 s después muchos: 11→10→3), que puede ser un dedo, el bolsillo, otra app o el sistema.
El historial actual no guarda si sonaba algo, ni los pasos intermedios, ni el deslizador (38 cambios de objetivo sin
ninguna fila que los explique).

## 2. ¿Basta un log con la hora de los cambios del objetivo?

**No.** Diría *cuándo* cayó, que es lo que ya se ve en la figura, no *por qué*. Hace falta el contexto de cada cambio
y los cambios de volumen que **no** movieron el objetivo, para comparar.

## 3. El registro propuesto (v0.4.10)

Un fichero por día, `registro-objetivo/AAAA-MM-DD.jsonl`, una línea por suceso:

| suceso | cuándo |
|---|---|
| `OBJETIVO` | cambia el objetivo: antes, después y **origen** (`DESLIZADOR`, `PASO_AJENO`, `MODELO`) |
| `PASO_AJENO` | el paso cambió y no fue la app, **aunque el objetivo no se mueva** |
| `SALIDA` | se conecta o desconecta algo, y cuándo la app lo adopta |
| `AJUSTES` | cambia la intensidad o el máximo de seguridad |
| `ARRANQUE` · `PARADA` · `PAUSA` | con la versión, y el paso y el objetivo que encontró al arrancar |
| `LATIDO` | cada 15 min: distingue «no pasó nada» de «MIUI mató la app» |

**Cada línea lleva:** hora con zona, paso antes y después, objetivo, nivel usado y **su edad** (segundos desde la última
medida válida: es la prueba de B), si suena algo y qué tipo de app lo reproduce, medido, f, salida y conectadas,
**ms desde el último cambio de salida** (la prueba de A), ms desde el último cambio propio, pantalla encendida, modo de
timbre y volumen de los demás canales.

**Y un recorte de la traza** (10 s antes y 5 s después, cada 150 ms) en cada `PASO_AJENO` y `OBJETIVO`: distingue una
tecla (pasos de uno en uno) de un salto del sistema (11→3 de golpe). Además se escucha el aviso de Android
`VOLUME_CHANGED_ACTION`, que da cada paso exacto; no está documentado, así que es un extra y puede no llegar en HyperOS.

- **Android no dice quién cambió el volumen.** Se deduce de lo anterior; no habrá una columna «fue el sistema».
- **Empieza solo**, sin botón: escribe siempre que la app o el nivelador estén vivos. Todo lo que puede cambiar el
  objetivo vive en ese proceso, así que con la app cerrada no se pierde ningún cambio.
  ⚠ Tras actualizar, Android deja el nivelador parado: hay que **abrir la app y comprobar «Activo»**. Arrancarlo solo
  sería cambiar el comportamiento, y no se hace *(leído, no comprobado en el teléfono)*.
- **Tamaño** *(estimado, no medido)*: ~0,2 MB al día. Tope de 10 MB: al llegar se borran primero los recortes más
  viejos, nunca los sucesos. El bot admite ficheros de hasta 20 MB.
- **Sin micrófono ni audio.** Lleva horas de uso y nombres de auriculares: no va a este repo, que es público.
- **Se manda con el botón que ya existe** («🐞 Depuración en línea» → «📤 Por Telegram»), que no necesita sesión
  encendida. El json gana el campo `registro_objetivo_gz_b64`.

**Cómo se comprueba que no cambia el comportamiento:** `Control.kt` sólo gana lecturas (la edad del nivel); un test pasa
la misma secuencia por el control con y sin registro y exige decisiones idénticas; el fichero se escribe en su propio
hilo y sus fallos se tragan, como en `Registro.kt`.

## 4. Procedimiento

### El dueño

1. **Antes de actualizar, opcional y recomendado:** 🐞 Depuración en línea → «📤 Por Telegram». El historial del 17 a
   hoy ya reconoce los auriculares (v0.4.9) y puede enseñar el caso A sin esperar.
2. Instalar v0.4.10 **encima** (sin desinstalar: se perdería el historial), abrir la app y comprobar «Activo».
3. Usar el teléfono normal 3–5 días, conectando los auriculares **con música sonando y sin ella**.
4. Si nota que el objetivo bajó, apuntar la hora aproximada. No hace falta más.
5. «📤 Por Telegram» al tema del bot con `/use c`, y decir: *«depura el objetivo que baja solo del nivelador»*.

### Claude, en un dev nuevo

1. **Preparar el dev:** §5.
2. **Guardar el dato antes de nada.** Llega a `telegram-coordinator/data/archivos/<tema>/`, que muere con el server.
   Copiarlo a `foveal-vision-data/temporal/nivelador/<fecha>/`, commit y push. **Nunca a este repo.**
3. **Abrirlo:** `python3 -I herramientas/leer_sesion.py <json> <carpeta>` y luego
   `python3 -I diagnosticos/2026-12-25-objetivo-baja-solo/analizar.py <carpeta>/historial.tsv`.
   Al implementar §3, `leer_sesion.py` tiene que sacar también `registro-objetivo.jsonl`, en el mismo commit.
   ⚠ `analizar.py` usa la curva del **altavoz**; desde v0.4.9 las filas con auriculares llevan otra (`tabla_db` del json).
4. **Clasificar cada bajada con esta tabla, escrita ANTES de tener los datos:**

| causa | qué tiene que verse | arreglo candidato (no decidido) |
|---|---|---|
| **A** auriculares | `PASO_AJENO` a < 3 s de un cambio de salida | durante unos segundos tras cambiar la salida, adoptar el paso sin tocar el objetivo |
| **A bis** volumen seguro | salto de golpe en auriculares, lejos de un cambio de salida, con música | tratarlo como `NO_APLICADO`, no como tuyo |
| **B** sin audio | sin música y nivel con edad > 2 s | sin audio, adoptar el paso sin tocar el objetivo |
| **B, tecla** | lo mismo, pasos de uno en uno y pantalla encendida | el mismo; preguntar al dueño si fue él |
| **C** modelo | origen `MODELO` | revisar `cambiarModelo` |
| **ninguna** | no encaja en nada | **decirlo**, no forzarlo |

5. **Dar por probada una causa** si explica ≥ 3 bajadas del registro, o las que el dueño apuntó. Con menos, pedir más días.
6. Arreglar, con un test que reproduzca el caso **real** y falle con el código anterior. `Sim.kt` ya trae A y B.

## 5. Preparar un dev nuevo para compilar

Los mismos pasos que se ejecutaron el 2026-12-25 (Ubuntu 24.04, 4 GB), juntados aquí; este bloque tal cual no se ha corrido:

```bash
cd ~/src && git clone https://github.com/stalinbeltran/nivelador-volumen-android.git
sudo apt-get update && sudo apt-get install -y openjdk-17-jdk-headless unzip python3-matplotlib
S=$HOME/Android/Sdk; mkdir -p $S/cmdline-tools; T=$(mktemp -d)
curl -fsSL -o $T/c.zip https://dl.google.com/android/repository/commandlinetools-linux-17093898_latest.zip
unzip -q $T/c.zip -d $T && mv $T/cmdline-tools $S/cmdline-tools/latest
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
(yes || true) | $S/cmdline-tools/latest/bin/sdkmanager --licenses
$S/cmdline-tools/latest/bin/sdkmanager "platform-tools" "platforms;android-36" "build-tools;35.0.0"
echo "sdk.dir=$S" > ~/src/nivelador-volumen-android/local.properties
# Sin esto la compilación deja sin memoria un dev de 4 GB (10 min 25 s; con esto, debug + tests en 77 s):
mkdir -p ~/.gradle && printf '%s\n' kotlin.compiler.execution.strategy=in-process org.gradle.parallel=false > ~/.gradle/gradle.properties
# La clave de firma: SIEMPRE la del almacén, nunca una nueva.
mkdir -p ~/.config/nivelador && chmod 700 ~/.config/nivelador && cd ~/src/foveal-vision-data
for f in nivelador.jks keystore.pass; do git cat-file blob origin/main:claves/nivelador/$f > ~/.config/nivelador/$f; done
chmod 600 ~/.config/nivelador/*
```

Compilar: `./gradlew assembleDebug testDebugUnitTest`. La del teléfono, que será la **10** (la publicada es v0.4.9):

```bash
NIV_KEYSTORE_FILE=~/.config/nivelador/nivelador.jks NIV_KEYSTORE_PASSWORD=$(cat ~/.config/nivelador/keystore.pass) \
  NIV_VERSION_CODE=10 ./gradlew assembleRelease
~/Android/Sdk/build-tools/35.0.0/apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk
# la huella SHA-256 tiene que ser la de firma.sha256; se publica como Release v0.4.10 con el nombre nivelador.apk
```

`Sim.kt` necesita `kotlinc` 2.2.21 (zip de las releases de JetBrains/kotlin); el comando está en su cabecera.

## 📖 Glosario

- **Paso**: el volumen de Android para la música, de 0 a 15.
- **Objetivo**: el volumen que fijaste en la app, en dB. Más negativo = más bajo. Tope inferior, −80.
- **Nivel** (o contenido): lo fuerte que es la música en sí, sin el volumen. `objetivo nuevo = nivel + dB del paso`.
- **Nivel congelado**: sin audio la app no mide y conserva el último nivel, que suele ser el final flojo de lo que sonaba.
- **Ráfaga**: cambios de paso ajenos a la app separados menos de 5 s.
- **Paso ajeno**: un cambio de paso que no hizo la app (tú, otra app o el sistema).
- **Salida**: por dónde suena: altavoz, bluetooth, cable.
- **f**: cuánto del volumen ve el medidor (1 en el altavoz, 0 en bluetooth). **Modelo**: el f en uso.
- **Tic**: cada medida de la app, una cada 150 ms. **Traza**: la lista de tics.
- **Volumen seguro**: el límite de Android para auriculares.

## Procedencia

Datos: `foveal-vision-data/temporal/nivelador/2026-12-17/nivelador-2026-12-17-135809-enviar.json` (almacén, privado),
1.527 filas. Figura: `python3 figura.py historial.tsv figura.png`. Una bajada cuenta como «sin audio» cuando el nivel
que usó la app no se mueve más de 0,15 dB entre cambios; con audio, lo normal es que se mueva.
