"""python3 figura.py historial.tsv figura.png — el objetivo en el tiempo y las bajadas sin audio."""
import sys
from datetime import datetime, timedelta, timezone
import matplotlib; matplotlib.use("Agg")
import matplotlib.pyplot as plt, matplotlib.dates as md
from analizar import leer, rafagas, nivel
TINTA, SUAVE, AZUL, NARANJA, FONDO = "#0b0b0b", "#52514e", "#2a78d6", "#eb6834", "#fcfcfb"
tz = timezone(timedelta(hours=-5)); T = lambda ms: datetime.fromtimestamp(ms / 1000, tz).replace(tzinfo=None)
filas = list(leer(sys.argv[1]))
malas = [b for b in rafagas(filas) if nivel(b) == "CLAVADO" and b["previo"] - b["f"][-1]["obj"] >= 3]
plt.rcParams.update({"font.size": 13, "text.color": TINTA, "axes.labelcolor": SUAVE, "xtick.color": SUAVE, "ytick.color": SUAVE})
fig, ax = plt.subplots(figsize=(11, 6.6), facecolor=FONDO); ax.set_facecolor(FONDO)
ax.step([T(x["ms"]) for x in filas], [x["obj"] for x in filas], where="post", color=AZUL, lw=2, label="objetivo guardado en la app")
desvio = [(-122, 0), (16, -30), (14, 22), (14, -2), (14, -2)]
for i, (b, d) in enumerate(zip(malas, desvio)):
    t, fin = T(b["f"][-1]["ms"]), b["f"][-1]["obj"]
    ax.plot([t, t], [b["previo"], fin], color=NARANJA, lw=3, solid_capstyle="round", zorder=4)
    ax.plot(t, fin, "o", ms=10, color=NARANJA, mec=FONDO, mew=2, zorder=5, label="bajó SIN audio (el nivel estaba congelado)" if i == 0 else None)
    pasos = "→".join([str(b["f"][0]["de"])] + [str(x["a"]) for x in b["f"]])
    ax.annotate(f"{t:%d-dic %H:%M}\n{b['previo']:.0f} → {fin:.0f} dB\npaso {pasos}", (t, fin), xytext=d, textcoords="offset points",
                fontsize=11.5, va="center", bbox=dict(fc=FONDO, ec="none", alpha=.88, pad=1.5), zorder=6)
ax.set_xlim(T(filas[0]["ms"]) - timedelta(hours=17), T(filas[-1]["ms"]) + timedelta(hours=5)); ax.set_ylim(-88, -10); ax.set_ylabel("objetivo (dB)")
ax.xaxis.set_major_locator(md.DayLocator()); ax.xaxis.set_major_formatter(md.DateFormatter("%d-dic"))
ax.grid(axis="y", color="#e4e3df", lw=.8); ax.set_axisbelow(True)
for s in ("top", "right", "left"): ax.spines[s].set_visible(False)
ax.tick_params(length=0)
fig.suptitle(f"El objetivo bajó {len(malas)} veces sin que sonara nada", x=.07, ha="left", fontsize=18, fontweight="bold")
fig.text(.07, .905, "Historial real del teléfono, 13–17 dic 2026 (v0.4.6–0.4.8, hora de Panamá). No dice quién movió el volumen.", color=SUAVE, fontsize=12)
fig.legend(loc="lower left", bbox_to_anchor=(.06, .005), ncol=2, frameon=False, fontsize=12)
fig.subplots_adjust(left=.08, right=.97, top=.87, bottom=.14); fig.savefig(sys.argv[2], dpi=120, facecolor=FONDO)
print(len(malas), "marcadas")
