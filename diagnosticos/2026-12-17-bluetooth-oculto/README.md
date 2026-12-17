# 2026-12-17 · Primera sesión de depuración en línea: el audio iba a un bluetooth que Android no reportaba

![figura](figura.png)

**Datos:** la sesión que mandó el dueño por Telegram (`nivelador-2026-12-17-135809-enviar.json`, 1 050 KB,
v0.4.8, Redmi 23028RA60L, Android 15). Lleva audio del micrófono, así que **no** se guarda en este repo
(es público). Está en el almacén: `foveal-vision-data/temporal/nivelador/2026-12-17/`. Se decodifica con
`python3 -I herramientas/leer_sesion.py <json>`; la figura, con `python figura.py traza.csv figura.png`.

## Lo medido

| | dato | de dónde |
|---|---|---|
| salidas conectadas | `bluetooth · CETW581 · id 2629`, altavoz, auricular interno… | `estado.salidas_conectadas` |
| ruta de la música según Android | **`[]`** (vacía) | `estado.rutas_media` (`getAudioDevicesForAttributes`) |
| lo que supuso la app | `altavoz (SUPUESTO: Android no dijo a dónde va el audio)` | `estado.salida_detalle` |
| el medidor contra el paso | mediana ≈ −20 dB **del paso 2 al 11** (debería caer ~40 dB si viera el volumen) | traza, filas con música |
| última comprobación de la app | «bajé −9,0 dB; el medidor vio 1,4 dB → f = 0» | `estado.ultima_comprobacion` |
| micrófono con el vídeo sonando / en pausa | **−43,3 / −44,3 dBFS** (1 dB) | traza, columna `mic_db` |
| subir rechazado por Android | «pedí 15 y el sistema dejó 11» (×3), «pedí 12 y dejó 10» | historial, `NO_APLICADO` |
| f guardados | `fauto_2_23028RA60L = 0`, `fauto_2_ = 0` (los dos son del **altavoz**) | `preferencias` |

Correlación micrófono–medidor con música: **−0,01** (549 muestras, sin mejora con desfases de ±1,5 s).

## Qué significa

1. **El vídeo sonaba en los auriculares bluetooth, no en el altavoz.** El micrófono no lo oye (1 dB) y el
   medidor no ve el volumen, que es lo que pasa en bluetooth con volumen absoluto: lo aplican los auriculares.
2. **Android no dijo la ruta** (lista vacía) y la app supuso el altavoz. Con eso usó **la curva de dB del
   altavoz** y **guardó f = 0 como si fuera del altavoz**. En el altavoz de verdad f ≈ 1 (pendiente 0,96,
   medida), así que ese f = 0 lo estropearía al volver a él: es el escenario que la simulación del
   [diagnóstico anterior](../2026-12-17-f-cero/) daba como causa de los síntomas.
3. **«A −63 dB sigue sonando»**: en bluetooth los dB de la app son los de la curva del altavoz. Lo que sale de
   verdad de los auriculares no lo sabe nadie: depende de su propia curva. −63 de esa escala no es silencio.
4. **«El tramo bajo no sube»**: Android tiene un **límite de volumen seguro en auriculares**: la app pide 15 y
   el sistema deja 11. Ninguna app puede saltárselo; se quita aceptando el aviso de Android al subir a mano.
5. Los valores «congelados» de la traza (p. ej. −44,1 durante 2 min) **no son un fallo**: son las pausas del
   vídeo (`musica = 0`), en las que la app no mide y repite el último valor.

## Qué cambia en v0.4.9

- Si Android no dice la ruta, la app **deduce** la salida de lo conectado, con la prioridad de Android para la
  música (bluetooth / cable / USB ganan al altavoz), y lo marca como `DEDUCIDA`.
- En bluetooth el f de partida es **0** (antes 1, y había que esperar dos bajadas para detectarlo).
- Se borra **una vez** el f del altavoz aprendido con el bluetooth oculto. Si el altavoz de verdad no ve el
  volumen, se vuelve a detectar en dos bajadas.
- Cuando el sistema no deja subir en auriculares, el aviso lo dice: «límite de volumen seguro de Android: sube
  a mano con los botones y acepta su aviso».

## Lo que NO está verificado

- Nada de v0.4.9 se ha probado en el teléfono. Compila, los 30 tests pasan y la firma es la de siempre.
- No se puede medir con el micrófono lo que suena en unos auriculares: en bluetooth el nivel real sigue sin
  saberse. Hace falta otra sesión **en el altavoz** (bluetooth apagado) para confirmar f ≈ 1 con el micrófono.
- La sesión sólo trae una marca («BIEN»): todavía no hay marcas «ALTO»/«BAJO» que contrastar.
