#!/usr/bin/env python3
"""Packs AutoEq's recommended headphone corrections into app/src/main/assets/headphones.bin.

Usage: pack_headphones.py <AutoEq checkout> <output file>
Data: https://github.com/jaakkopasanen/AutoEq (MIT licence, Jaakko Pasanen).

Over-ear results are made for the Harman over-ear 2018 target. In-ear results are made for AutoEq's own
in-ear target, a softened Harman; two extra filters fitted here bring those back to Harman in-ear 2019.
"""
import csv, glob, os, re, struct, sys, urllib.parse
import numpy as np
from scipy.optimize import least_squares

root, out = sys.argv[1:3]
FS = 48000.0
GRID = np.geomspace(20, 16000, 300)
CENTRES = np.array([31.25 * 2 ** i for i in range(10)])
PK, LS, HS = 0, 1, 2

def resp(kind, f0, g, q, f):
    w0 = 2 * np.pi * f0 / FS; c = np.cos(w0); al = np.sin(w0) / (2 * q); A = 10 ** (g / 40); s = 2 * np.sqrt(A) * al
    if kind == PK: b = (1 + al * A, -2 * c, 1 - al * A); a = (1 + al / A, -2 * c, 1 - al / A)
    elif kind == LS:
        b = (A * ((A + 1) - (A - 1) * c + s), 2 * A * ((A - 1) - (A + 1) * c), A * ((A + 1) - (A - 1) * c - s))
        a = ((A + 1) + (A - 1) * c + s, -2 * ((A - 1) + (A + 1) * c), (A + 1) + (A - 1) * c - s)
    else:
        b = (A * ((A + 1) + (A - 1) * c + s), -2 * A * ((A - 1) + (A + 1) * c), A * ((A + 1) + (A - 1) * c - s))
        a = ((A + 1) - (A - 1) * c + s, 2 * ((A - 1) - (A + 1) * c), (A + 1) - (A - 1) * c - s)
    z = np.exp(-2j * np.pi * f / FS)
    return 20 * np.log10(np.abs((b[0] + b[1] * z + b[2] * z * z) / (a[0] + a[1] * z + a[2] * z * z)))

def target(name):
    r = list(csv.reader(open(f"{root}/targets/{name}.csv")))[1:]
    return np.interp(np.log(GRID), np.log([float(x[0]) for x in r]), [float(x[1]) for x in r])

def fit_in_ear(without_bass, harman, bass):
    """Filters that turn AutoEq's in-ear target (with its bass shelf) into Harman in-ear 2019."""
    delta = target(harman) - target(without_bass) - resp(LS, 105, bass, 0.7, GRID)
    def curve(p): return resp(LS, p[0], p[1], 0.7, GRID) + resp(PK, p[2], p[3], p[4], GRID) + p[5]
    r = least_squares(lambda p: curve(p) - delta, [150, 1, 3300, 1.5, 0.8, 0], bounds=([60, -6, 1500, -6, 0.3, -5], [400, 6, 6000, 6, 3, 5]))
    print(without_bass, "-> Harman 2019:", np.round(r.x, 2), "rms error %.2f dB" % np.sqrt(np.mean((curve(r.x) - delta) ** 2)))
    p = r.x
    return [(LS, p[0], p[1], 0.7), (PK, p[2], p[3], p[4])]

IEC = fit_in_ear("AutoEq in-ear", "Harman in-ear 2019", 6.5)
KINDS = {"LSC": LS, "HSC": HS, "PK": PK}

def parse(path):
    return [(KINDS[t], float(f), float(g), float(q)) for t, f, g, q in
            re.findall(r"ON (\w+) Fc (\S+) Hz Gain (\S+) dB Q (\S+)", open(path).read())]

rows, skipped = [], 0
for name, link in re.findall(r"^- \[(.+)\]\(\./(.+)\)$", open(f"{root}/results/README.md").read(), re.M):
    d = f"{root}/results/{urllib.parse.unquote(link)}"
    par = glob.glob(glob.escape(d) + "/*ParametricEQ.txt"); fix = glob.glob(glob.escape(d) + "/*FixedBandEQ.txt")
    if not par or not fix: skipped += 1; continue
    group = urllib.parse.unquote(link).split("/")[1]
    source = link.split("/")[0]
    filters, bands = parse(par[0]), parse(fix[0])
    exact = "5128" not in group and "4620" not in group and "earbud" not in group and not (source == "HypetheSonics" and group == "over-ear")
    extra = IEC if exact and "in-ear" in group else []
    filters = filters + extra
    g10 = sum((resp(k, f, g, q, CENTRES) for k, f, g, q in bands + extra), np.zeros(10))
    g10 -= np.median(g10[2:8]) if np.max(np.abs(g10)) > 12 else 0  # overall level is irrelevant; keep it inside the fader range
    rows.append((name, (1 if "over-ear" in group else 2) if exact else 0, filters, np.clip(g10, -12, 12)))

rows.sort(key=lambda r: r[0].lower())
worst = max(abs(g) for r in rows for _, _, g, _ in r[2])
print(len(rows), "headphones,", skipped, "skipped, largest filter %.1f dB," % worst, sum(1 for r in rows for x in r[2] if abs(x[2]) > 12), "filters over 12 dB")
os.makedirs(os.path.dirname(out), exist_ok=True)
with open(out, "wb") as o:
    o.write(struct.pack(">I", len(rows)))
    for name, kind, filters, g10 in rows:
        n = name.encode(); o.write(struct.pack(">H", len(n)) + n + struct.pack(">BB", kind, len(filters)))
        for k, f, g, q in filters:
            o.write(struct.pack(">BHhH", k, round(min(max(f, 20), 20000)), round(min(max(g, -20), 20) * 100), round(min(max(q, 0.2), 12) * 100)))
        o.write(struct.pack(">10b", *[round(x * 10) for x in g10]))
print(os.path.getsize(out), "bytes")
