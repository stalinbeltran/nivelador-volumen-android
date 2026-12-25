#!/usr/bin/env python3
"""Busca en el historial de la app las veces que el objetivo cambió sin que se sepa quién.

    python3 -I herramientas/leer_sesion.py <sesion.json> <carpeta>      # saca historial.tsv
    python3 -I analizar.py <carpeta>/historial.tsv [horas_respecto_a_UTC, por defecto -5]

Una RÁFAGA = cambios MANUAL (paso cambiado por algo que no fue la app) seguidos, a < 5 s.
De cada cambio se despeja el nivel que usó la app:  nivel = objetivo_nuevo - dB(paso).
Con audio sonando ese nivel se mueve de un cambio a otro. Si sale CLAVADO, la app no estaba
midiendo nada: reutilizó el último nivel, o sea que no había audio (o no se medía).
Sólo biblioteca estándar.
"""
import sys
from datetime import datetime, timedelta, timezone

# Curva del altavoz del Redmi: es la que la app usó en TODAS las filas hasta v0.4.8.
CURVA = [-96, -60, -50, -41, -38, -33, -29.5, -25.5, -22.5, -19, -15, -11.6, -9.2, -6.5, -3, 0]
JUNTOS_S, CLAVADO_DB = 5, 0.15          # 0,15: el objetivo se guarda redondeado a 0,1


def leer(ruta):
    for l in open(ruta, encoding="utf-8"):
        c = l.rstrip("\n").split("\t")
        if len(c) >= 8 and c[0].isdigit():
            yield dict(ms=int(c[0]), tipo=c[1], de=int(c[2]), a=int(c[3]), obj=float(c[5]), motivo=c[7])


def rafagas(filas):
    r, actual = [], None
    for i, x in enumerate(filas):
        previa = filas[i - 1] if i else None
        if x["tipo"] != "MANUAL":
            actual = None
            continue
        if actual and x["ms"] - actual["f"][-1]["ms"] < JUNTOS_S * 1000:
            actual["f"].append(x)
        else:
            arrastre = niveles(r[-1]) if r and previa is r[-1]["f"][-1] else []
            actual = dict(f=[x], arrastre=arrastre, previo=previa["obj"] if previa else x["obj"],
                          quieto=(x["ms"] - previa["ms"]) / 1000 if previa else 0)
            r.append(actual)
    return r


def niveles(b):
    """El nivel que usó la app en cada cambio. En -80 (el tope) no se puede despejar."""
    return [x["obj"] - CURVA[x["a"]] for x in b["f"] if x["obj"] > -79.9 and "sin nivel" not in x["motivo"]]


def nivel(b):
    """CLAVADO (sin audio), se mueve (con audio) o no se sabe. Cuenta también el nivel de la
    ráfaga anterior si la app no ajustó nada entre las dos: igual tras horas = congelado."""
    n = b["arrastre"][-1:] + niveles(b) if niveles(b) else []
    if b["arrastre"] and len(n) > 2 and max(n[1:]) - min(n[1:]) <= CLAVADO_DB:
        return "CLAVADO"
    if len(n) < 2:
        return "no se sabe"
    return "CLAVADO" if max(n) - min(n) <= CLAVADO_DB else "se mueve"


def main():
    filas = list(leer(sys.argv[1]))
    tz = timezone(timedelta(hours=float(sys.argv[2]) if len(sys.argv) > 2 else -5))
    h = lambda ms: datetime.fromtimestamp(ms / 1000, tz).strftime("%m-%d %H:%M:%S")
    rs = rafagas(filas)
    print(f"{len(filas)} filas, {h(filas[0]['ms'])} → {h(filas[-1]['ms'])} · {len(rs)} ráfagas MANUAL")
    print("\nRáfagas que BAJAN el objetivo ≥ 3 dB")
    print("hora            quieto antes   pasos          objetivo          nivel usado")
    for b in rs:
        fin = b["f"][-1]["obj"]
        if b["previo"] - fin < 3:
            continue
        pasos = "→".join([str(b["f"][0]["de"])] + [str(x["a"]) for x in b["f"]])
        print(f"{h(b['f'][0]['ms'])}  {b['quieto'] / 60:8.1f} min   {pasos:<14} {b['previo']:6.1f} → {fin:6.1f}   {nivel(b)}")
    print("\nCambios de objetivo SIN ninguna fila que los explique (deslizador, o algo que no se anota)")
    n = 0
    for p, x in zip(filas, filas[1:]):
        if x["tipo"] not in ("MANUAL", "MODELO") and abs(x["obj"] - p["obj"]) > 0.05:
            n += 1
            print(f"{h(x['ms'])}  {p['obj']:6.1f} → {x['obj']:6.1f}   (se ve en una fila {x['tipo']}, {(x['ms'] - p['ms']) / 1000:.0f} s después de la anterior)")
    print(f"total: {n}")


if __name__ == "__main__":
    main()
