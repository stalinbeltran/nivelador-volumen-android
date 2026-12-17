#!/usr/bin/env python3
"""Abre un json de la sesión de depuración (formato nivelador-depuracion/1) y lo deja legible.

    python3 -I herramientas/leer_sesion.py <sesion.json> [<carpeta de salida>]

Escribe en la carpeta (por defecto, junto al json, sin la extensión):
  traza.csv, historial.tsv, marca<N>-<tipo>.wav, resumen.txt (y lo imprime).
Sólo biblioteca estándar: se puede correr en cualquier máquina.
"""
import base64, csv, gzip, io, json, sys
from pathlib import Path


def gz(b64):
    return gzip.decompress(base64.b64decode(b64)).decode() if b64 else ""


def num(x):
    try:
        return float(x)
    except (TypeError, ValueError):
        return None


def main():
    src = Path(sys.argv[1])
    out = Path(sys.argv[2]) if len(sys.argv) > 2 else src.with_suffix("")
    out.mkdir(parents=True, exist_ok=True)
    d = json.loads(src.read_text())
    if d.get("formato") != "nivelador-depuracion/1":
        sys.exit(f"formato desconocido: {d.get('formato')}")
    traza = gz(d.get("traza_csv_gz_b64"))
    (out / "traza.csv").write_text(traza)
    (out / "historial.tsv").write_text(gz(d.get("historial_tsv_gz_b64")))
    filas = list(csv.DictReader(io.StringIO(traza)))
    e, s, a = d["estado"], d["sesion"], d["app"]
    L = []
    L.append(f"{src.name} · creado {d['creado']} ({d['zona']}) · motivo {d['motivo']} · app {a.get('version')}")
    L.append(f"teléfono: {d['telefono']}")
    L.append(f"sesión: inicio {s.get('inicio')} · micrófono: {s.get('microfono')} · silenciado {s.get('microfono_silenciado')} · error {s.get('microfono_error')}")
    L.append(f"salida: {e.get('salida_detalle')} · f={e.get('f')} ({e.get('f_fuente')}) · tabla: {e.get('tabla_fuente')}")
    L.append(f"objetivo {e.get('objetivo_db')} · intensidad {e.get('intensidad')} · pasos {e.get('paso_min')}–{e.get('paso_max')} (sistema {e.get('paso_max_sistema')}) · paso ahora {e.get('paso')}")
    L.append(f"ahora: {e.get('motivo')}")
    L.append(f"audio: {json.dumps(d.get('audio'), ensure_ascii=False)}")
    pref = d.get("preferencias", {})
    L.append("preferencias: " + ", ".join(f"{k}={v}" for k, v in pref.items() if k != "ultima_calibracion"))
    if pref.get("ultima_calibracion"):
        L.append("última calibración:\n  " + pref["ultima_calibracion"].replace("\n", "\n  "))
    L.append(f"traza: {len(filas)} filas ({d.get('traza_filas')})")
    if filas:
        L.append(f"  de {filas[0]['hora']} a {filas[-1]['hora']}")
        ev = [f for f in filas if f.get("evento")]
        L.append(f"  eventos: {len(ev)}")
        for f in ev[-60:]:
            L.append(f"   {f['hora']} {f['evento']:<12} paso {f['paso']:>2} oyes {f['oyes_db']:>6} obj {f['objetivo_db']:>6} mic {f.get('mic_db',''):>6} · {f['motivo']}")
    L.append(f"marcas: {len(d.get('marcas', []))}")
    for m in d.get("marcas", []):
        clip = m.get("clip_wav_b64")
        nombre = ""
        if clip:
            nombre = f"marca{m['n']}-{m['tipo'].lower()}.wav"
            (out / nombre).write_bytes(base64.b64decode(clip))
        L.append(f"  #{m['n']} {m['hora']} {m['tipo']:<4} paso {m['paso']} oyes {m.get('oyes_db')} obj {m.get('objetivo_db')} "
                 f"medido {m.get('medido_db')} f {m.get('f')} mic {m.get('microfono_db')} · {m.get('motivo')} · {nombre or m.get('clip','')}")
    texto = "\n".join(L)
    (out / "resumen.txt").write_text(texto + "\n")
    print(texto)
    print(f"\n→ {out}/")


if __name__ == "__main__":
    main()
