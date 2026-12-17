# 2026-12-17 — «a -63 dB sigue sonando» y «la parte baja (vídeo, ~5:40) no sube»

Queja del dueño con un vídeo de YouTube (`BNnWBqU6b38`, ~5:40): un tramo muy bajo que no sube,
y con el objetivo en -63 dB el vídeo seguía sonando.

**No medido en el teléfono.** El audio del vídeo no se pudo bajar (YouTube pide login desde el
servidor). Lo que hay es una SIMULACIÓN con `Control.kt` real (v0.4.7) y la curva del Redmi:
`Sim.kt` (escenarios A–C) y `Sim2.kt` (D). Se compilan con `kotlinc Control.kt Sim.kt Sim2.kt`.

![figura](figura.png)

- **Con f = 1** (lo medido en el altavoz el 2026-12-06), un objetivo de -63 deja el paso en 1–8 y
  lo que se oye queda en -64…-72 dB: muy bajo, pero **no silencio** (el paso mínimo de la app es 1,
  = -60 dB; nunca pone 0).
- **Con f = 0 en el altavoz** sale justo lo descrito: lo fuerte se baja sólo a medias (-27 con
  objetivo -40) mientras lo bajo queda «en rango», y con objetivo -63 se oye a ~-42.
- **f puede pasar SOLO a 0 en el altavoz** y se recuerda para siempre (`fauto_<tipo>_<producto>`):
  en `Sim2.kt`, 1 de 216 escenarios realistas (voz -45 → música -6 en 3 s con golpes a 1 Hz)
  lo dispara. Raro por evento, pero acumulable con horas de uso. Hipótesis, NO confirmada.
- Aparte, con f = 1 un tramo ~25 dB más bajo que el resto se queda corto por el **máximo de
  seguridad** (paso 12): «bajo, pero en el máximo de seguridad».

Lo que lo decide: «En vivo» → la línea de **f** y su fuente, y la traza CSV del tramo 5:20–6:20.
