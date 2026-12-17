"""Figura del diagnóstico del 2026-12-17 a partir de la traza de la sesión (traza.csv,
sacada con herramientas/leer_sesion.py). Uso: python figura.py <traza.csv> <salida.png>"""
import csv, sys, statistics as st, collections
import matplotlib; matplotlib.use("Agg"); import matplotlib.pyplot as plt
r = list(csv.DictReader(open(sys.argv[1])))
son = [x for x in r if x["musica"] == "1" and float(x["medido_db"]) > -80]
tabla = [-96, -60, -50, -41, -38, -33, -29.5, -25.5, -22.5, -19, -15, -11.6, -9.2, -6.5, -3, 0]
d = collections.defaultdict(list)
for x in son: d[int(x["paso"])].append(float(x["medido_db"]))
pasos = sorted(p for p in d if len(d[p]) >= 8)
fig, (a, b) = plt.subplots(1, 2, figsize=(11, 4.4))
ref = st.median(d[11])
a.plot(pasos, [st.median(d[p]) for p in pasos], "o-", color="#2a6fdb", label="lo que midió la app")
a.plot(pasos, [ref + tabla[p] - tabla[11] for p in pasos], "--", color="#999", label="lo que vería si el medidor viera el volumen")
for p in pasos: a.annotate(f"{st.median(d[p]):.0f}", (p, st.median(d[p])), textcoords="offset points", xytext=(0, 7), ha="center", fontsize=8)
a.set_xlabel("paso de volumen"); a.set_ylabel("dB"); a.set_title("El medidor NO ve el volumen (f = 0)\n→ el audio no iba al altavoz", fontsize=10)
a.legend(fontsize=8, loc="lower right"); a.grid(alpha=.3)
m = [x for x in r if x["mic_db"]]
on = [float(x["mic_db"]) for x in m if x["musica"] == "1"]; off = [float(x["mic_db"]) for x in m if x["musica"] == "0"]
b.bar(["vídeo sonando", "vídeo en pausa"], [st.mean(on) + 60, st.mean(off) + 60], bottom=-60, color=["#2a6fdb", "#bbb"])
for i, v in enumerate([st.mean(on), st.mean(off)]): b.text(i, v + 0.8, f"{v:.1f} dB", ha="center", fontsize=11, fontweight="bold")
b.set_ylim(-60, -30); b.set_ylabel("micrófono del teléfono (dBFS)")
b.set_title("El micrófono casi no oye el vídeo (1 dB de diferencia)\n→ sonaba en los auriculares bluetooth CETW581", fontsize=10)
b.grid(alpha=.3, axis="y")
fig.suptitle("Sesión 2026-12-17 13:45–13:58 · Redmi 23028RA60L · v0.4.8", fontsize=11)
fig.tight_layout(); fig.savefig(sys.argv[2], dpi=130)
