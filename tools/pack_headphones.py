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

def add_measured(name, points, source):
    """Fits a correction for a model AutoEq doesn't have, from a lab's published response on a B&K 5128 head.

    Bass follows Harman in-ear 2019. From 500 Hz up it goes halfway between that and the Harman-filtered
    target made for the 5128, because Harman's own curve was drawn on a different type of ear simulator.
    Above 12 kHz measurements depend mostly on fit, so the correction is held level there.
    """
    f = np.array(sorted(points)); raw = np.interp(np.log(GRID), np.log(f), [points[x] for x in f])
    mid = (GRID >= 200) & (GRID <= 3000)
    level = lambda v: v - np.mean(v[mid])
    harman = level(target("Harman in-ear 2019")) - level(raw)
    rig = level(target("JM-1 with Harman filters")) - level(raw)
    w = np.clip(np.log2(GRID / 350) , 0, 1) * 0.5
    want = harman * (1 - w) + rig * w
    want = np.where(GRID > 12000, np.interp(np.log(12000), np.log(GRID), want), want)
    k = np.exp(-0.5 * (np.subtract.outer(np.log2(GRID), np.log2(GRID)) / 0.17) ** 2)  # about a third of an octave
    want = (k / k.sum(1, keepdims=True)) @ want
    kinds = [LS, PK, PK, PK, PK, PK, HS]
    x0 = [30, -1.5, .7, 220, -1, 1, 700, .5, 1, 2000, 1.5, 1.5, 3500, .5, 1.5, 6000, -1, 1.5, 9500, -3, .7]
    lo = [20, -8, .5, 100, -8, .4, 400, -8, .4, 1300, -8, .5, 2600, -8, .5, 4500, -8, .5, 8000, -8, .5]
    hi = [80, 8, .9, 400, 8, 3, 1200, 8, 3, 2600, 8, 4, 4500, 8, 4, 8000, 8, 4, 13000, 8, .9]
    model = lambda p: sum(resp(t, *p[i * 3:i * 3 + 3], GRID) for i, t in enumerate(kinds))
    p = least_squares(lambda p: model(p) - want, x0, bounds=(lo, hi)).x
    filters = [(t, round(p[i * 3]), round(p[i * 3 + 1], 1), round(p[i * 3 + 2], 2)) for i, t in enumerate(kinds)]
    g10 = np.round(np.interp(np.log(CENTRES), np.log(GRID), want), 1)
    print(f"{name} ({source}): fit error {np.sqrt(np.mean((model(p) - want) ** 2)):.2f} dB\n  {filters}\n  10-band {list(map(float, g10))}")
    rows.append((name, 0, filters, g10))

# Lab data: soundguys.com/product/samsung-galaxy-buds-4-pro (dB at each frequency in Hz).
add_measured("Samsung Galaxy Buds4 Pro", {
    20: 8.5, 25: 7.7, 32: 7.2, 40: 6.6, 50: 5.6, 63: 4.3, 80: 2.9, 100: 1.7, 125: 0.8, 160: -0.4, 200: -1.3, 250: -1.8, 315: -1.8,
    400: -1.6, 500: -1.9, 630: -2.2, 800: -2.0, 1000: -0.8, 1250: 0.7, 1600: 1.5, 2000: 3.3, 2500: 6.3, 3150: 8.6, 4000: 7.3,
    5000: 6.3, 6300: 6.5, 8000: 4.2, 10000: 2.1, 12500: -0.1, 16000: -10.6}, "SoundGuys")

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
