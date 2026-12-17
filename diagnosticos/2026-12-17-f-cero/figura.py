# Figura del diagnóstico del 2026-12-17. Números sacados de Sim.kt (Control.kt real, teléfono simulado).
import matplotlib; matplotlib.use("Agg")
import matplotlib.pyplot as plt
cats = ["parte fuerte\n(-12 dBFS)", "normal\n(-20)", "parte baja\n(-35)", "muy baja\n(-45)"]
datos = {  # objetivo: (f=1, f=0)  -> lo que oyes de verdad, dB
    -40: ([-41.5, -42.5, -44.2, -54.2], [-27.0, -31.6, -44.2, -54.2]),
    -63: ([-72.0, -70.0, -64.5, -67.5], [-41.5, -42.5, -50.0, -54.2]),
}
fig, axs = plt.subplots(1, 2, figsize=(11, 5.2), sharey=True)
for ax, (obj, (f1, f0)) in zip(axs, datos.items()):
    x = range(len(cats)); w = 0.38
    for dx, vals, col, lab in [(-w/2-0.01, f1, "#257de0", "f = 1 (correcto en altavoz)"), (w/2+0.01, f0, "#f47230", "f = 0 (mal detectado)")]:
        b = ax.bar([i+dx for i in x], [v+80 for v in vals], w, bottom=-80, color=col, label=lab)
        for i, v in enumerate(vals): ax.text(i+dx, v+1, f"{v:.0f}", ha="center", fontsize=10, color="#333")
    ax.axhline(obj, ls="--", color="#555", lw=1.5); ax.text(3.55, obj+1, f"objetivo {obj}", ha="right", fontsize=10, color="#333")
    ax.set_xticks(list(x)); ax.set_xticklabels(cats, fontsize=9)
    ax.set_title(f"Objetivo {obj} dB", fontsize=12)
    ax.spines[["top", "right"]].set_visible(False); ax.grid(axis="y", color="#eee"); ax.set_axisbelow(True)
axs[0].set_ylabel("lo que oyes de verdad (dB)"); axs[0].set_ylim(-80, -15)
axs[0].legend(loc="upper left", frameon=False, fontsize=9)
fig.suptitle("Nivelador en el altavoz: con f = 0 lo fuerte NO se baja (y a -63 sigue sonando a ~-42)\n"
             "SIMULADO con Control.kt real (v0.4.7) y la curva del Redmi; no medido en el teléfono", fontsize=11)
fig.tight_layout(); fig.savefig(__file__.replace("figura.py", "figura.png"), dpi=130)
