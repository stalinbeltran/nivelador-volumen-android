"""Figura del diagnóstico 2026-12-06 (v0.1.1): nivel medido por paso contra la curva
de volumen del sistema, los dos relativos al paso 15. Datos copiados del .txt."""
import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt

AZUL, NARANJA, TEXTO, TEXTO2 = "#257de0", "#f47230", "#191919", "#666666"
sistema = {1: -60.0, 2: -50.0, 3: -41.0, 4: -38.0, 5: -33.0, 6: -29.5, 7: -25.5, 8: -22.5,
           9: -19.0, 10: -15.0, 11: -11.6, 12: -9.2, 13: -6.5, 14: -3.0, 15: 0.0}
medido = {8: (-59.5, 6), 9: (-60.3, 12), 10: (-40.1, 151), 11: (-39.8, 57),
          12: (-41.0, 5), 13: (-39.9, 10), 14: (-35.8, 28), 15: (-34.1, 242)}
ref = medido[15][0]

fig, ax = plt.subplots(figsize=(7.2, 5.4), dpi=150)
xs = [k for k in sistema if k >= 7]
ax.plot(xs, [sistema[k] for k in xs], color=AZUL, lw=2, marker="o", ms=8,
        markeredgecolor="white", markeredgewidth=2, zorder=3)
mx = list(medido)
ax.plot(mx, [medido[k][0] - ref for k in mx], color=NARANJA, lw=2, marker="s", ms=8,
        markeredgecolor="white", markeredgewidth=2, zorder=4)
for k in mx:
    y = medido[k][0] - ref
    ax.annotate(f"{y:+.1f}\nn={medido[k][1]}", (k, y), textcoords="offset points",
                xytext=(0, -30 if k in (8, 9) else 10), ha="center", fontsize=8, color=TEXTO2)
ax.text(7.0, -13, "curva del sistema\n(getStreamVolumeDb)", color=TEXTO, fontsize=9)
ax.text(11.0, -19, "nivel medido por el Visualizer\n(música real: el pasaje cambia)", color=TEXTO, fontsize=9)
ax.set_xticks(range(7, 16))
ax.set_xlabel("paso de volumen de música", color=TEXTO)
ax.set_ylabel("dB relativos al paso 15", color=TEXTO)
ax.set_ylim(-34, 5)
ax.grid(axis="y", color="#e6e6e6", lw=0.8)
for s in ("top", "right"):
    ax.spines[s].set_visible(False)
for s in ("left", "bottom"):
    ax.spines[s].set_color("#bbbbbb")
ax.tick_params(colors=TEXTO2)
ax.legend(["sistema", "medido"], loc="lower right", frameon=False)
ax.set_title("Redmi 12 · ¿el medidor ve el volumen del sistema?\n"
             "Si lo viera entero, la línea naranja seguiría a la azul", fontsize=11, color=TEXTO, loc="left")
fig.text(0.01, 0.01, "Diagnóstico v0.1.1, 2026-12-06. Música sin controlar: NO separa volumen de contenido.",
         fontsize=7.5, color=TEXTO2)
fig.tight_layout(rect=(0, 0.03, 1, 1))
fig.savefig("figura-2026-12-06.png")
