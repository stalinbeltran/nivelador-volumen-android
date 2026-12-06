"""Calibración del 2026-12-06 (v0.1.2): lo medido por el Visualizer contra lo que
predice "ruido (-24 dBFS) + dB del paso". Datos copiados del .txt."""
import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt

AZUL, NARANJA, TEXTO, TEXTO2 = "#257de0", "#f47230", "#191919", "#666666"
pasos = [1, 2, 3, 4, 5, 6, 7]
sistema = [-60.0, -50.0, -41.0, -38.0, -33.0, -29.5, -25.5]
medido = [-82.4, -72.6, -64.6, -61.3, -56.6, -53.0, -49.5]
prediccion = [-24 + v for v in sistema]

fig, ax = plt.subplots(figsize=(7.2, 5.4), dpi=150)
ax.plot(pasos, prediccion, color=AZUL, lw=2, zorder=3)
ax.plot(pasos, medido, color=NARANJA, lw=0, marker="s", ms=9,
        markeredgecolor="white", markeredgewidth=2, zorder=4)
for p, m, pr in zip(pasos, medido, prediccion):
    ax.annotate(f"{m:.1f}\n({m - pr:+.1f})", (p, m), textcoords="offset points",
                xytext=(0, 12), ha="center", fontsize=8, color=TEXTO2)
ax.text(1.0, -45, "predicción: ruido −24 dBFS\n+ dB del paso (getStreamVolumeDb)", color=TEXTO, fontsize=9)
ax.text(4.6, -80, "cuadrados: lo que midió el Visualizer\n(entre paréntesis, la diferencia)", color=TEXTO, fontsize=9)
ax.axhline(-96, color="#bbbbbb", lw=1, ls="--")
ax.text(1.0, -94.5, "suelo del medidor (−96)", color=TEXTO2, fontsize=8, ha="left")
ax.set_xticks(pasos)
ax.set_xlabel("paso de volumen (la app lo bajó sola: 7 → 1)", color=TEXTO)
ax.set_ylabel("nivel (dBFS)", color=TEXTO)
ax.set_ylim(-100, -40)
ax.grid(axis="y", color="#e6e6e6", lw=0.8)
for s in ("top", "right"):
    ax.spines[s].set_visible(False)
for s in ("left", "bottom"):
    ax.spines[s].set_color("#bbbbbb")
ax.tick_params(colors=TEXTO2)
ax.legend(["predicción", "medido"], loc="lower right", bbox_to_anchor=(1, 0.12), frameon=False)
ax.set_title("Redmi 12 · el medidor ve el volumen del sistema ENTERO\n"
             "pendiente 0,96 · R² 1,00 · error ≤ 1,6 dB", fontsize=11, color=TEXTO, loc="left")
fig.text(0.01, 0.01, "Calibración v0.1.2, 2026-12-06 15:41 UTC, altavoz. Señal constante generada por la app.",
         fontsize=7.5, color=TEXTO2)
fig.tight_layout(rect=(0, 0.03, 1, 1))
fig.savefig("figura-2026-12-06-calibracion.png")
