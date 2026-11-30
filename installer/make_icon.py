#!/usr/bin/env python3
"""Draws the ISO 226 Loudness icon: equal-loudness contours computed from the ISO 226:2003 tables
(the same ones apo/iso226_dsp.h uses) on a rounded tile. Writes apo/iso226.ico (16-256 px, a simpler
drawing with fewer, bolder curves at the small sizes) and installer/icon-256.png.
Needs rsvg-convert (librsvg) and Pillow.  python3 installer/make_icon.py"""
import math, os, subprocess, tempfile
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
FREQ = [20, 25, 31.5, 40, 50, 63, 80, 100, 125, 160, 200, 250, 315, 400, 500, 630, 800, 1000, 1250, 1600,
        2000, 2500, 3150, 4000, 5000, 6300, 8000, 10000, 12500]
AF = [0.532, 0.506, 0.480, 0.455, 0.432, 0.409, 0.387, 0.367, 0.349, 0.330, 0.315, 0.301, 0.288, 0.276, 0.267,
      0.259, 0.253, 0.250, 0.246, 0.244, 0.243, 0.243, 0.243, 0.242, 0.242, 0.245, 0.254, 0.271, 0.301]
LU = [-31.6, -27.2, -23.0, -19.1, -15.9, -13.0, -10.3, -8.1, -6.2, -4.5, -3.1, -2.0, -1.1, -0.4, 0.0, 0.3, 0.5,
      0.0, -2.7, -4.1, -1.0, 1.7, 2.5, 1.2, -2.1, -7.1, -11.2, -10.7, -3.1]
TF = [78.5, 68.7, 59.5, 51.1, 44.0, 37.5, 31.5, 26.5, 22.1, 17.9, 14.4, 11.4, 8.6, 6.2, 4.4, 3.0, 2.2, 2.4, 3.5,
      1.7, -1.3, -4.2, -6.0, -5.4, 1.5, 6.0, 12.6, 13.9, 12.3]

def spl(i, phon):
    a = 4.47e-3 * (10 ** (0.025 * phon) - 1.15) + (0.4 * 10 ** ((TF[i] + LU[i]) / 10 - 9)) ** AF[i]
    return 10 / AF[i] * math.log10(a) - LU[i] + 94

def contour(phon, x0, x1, y_of):
    lf0, lf1 = math.log10(FREQ[0]), math.log10(FREQ[-1])
    pts = [(x0 + (math.log10(f) - lf0) / (lf1 - lf0) * (x1 - x0), y_of(spl(i, phon))) for i, f in enumerate(FREQ)]
    # Catmull-Rom through the points -> cubic Beziers (smooth, like the real curves)
    d = "M%.2f,%.2f" % pts[0]
    for k in range(len(pts) - 1):
        p0, p1, p2, p3 = pts[max(k - 1, 0)], pts[k], pts[k + 1], pts[min(k + 2, len(pts) - 1)]
        c1 = (p1[0] + (p2[0] - p0[0]) / 6, p1[1] + (p2[1] - p0[1]) / 6)
        c2 = (p2[0] - (p3[0] - p1[0]) / 6, p2[1] - (p3[1] - p1[1]) / 6)
        d += " C%.2f,%.2f %.2f,%.2f %.2f,%.2f" % (c1 + c2 + p2)
    return d

def svg(small):
    S = 256
    pad = 22 if not small else 14
    x0, x1 = pad + 8, S - pad - 8
    lo, hi = (-14, 136)
    top, bot = pad + 10, S - pad - 10
    y_of = lambda db: bot - (db - lo) / (hi - lo) * (bot - top)
    if small:
        phons, widths = [(20, "#7fe0ff", 1.0), (80, "#ffb547", 1.0)], 22
    else:
        phons, widths = [(0, "#5fb8ff", 0.6), (25, "#7fe0ff", 0.8), (50, "#a8f0ff", 0.9), (75, "#ffffff", 0.95),
                         (100, "#ffb547", 1.0)], 9
    paths = "\n".join('<path d="%s" fill="none" stroke="%s" stroke-opacity="%.2f" stroke-width="%d" '
                      'stroke-linecap="round" stroke-linejoin="round"/>' % (contour(p, x0, x1, y_of), c, o, widths)
                      for p, c, o in phons)
    grid = "" if small else "\n".join(
        '<line x1="%d" y1="%.1f" x2="%d" y2="%.1f" stroke="#ffffff" stroke-opacity="0.07" stroke-width="2"/>'
        % (pad + 4, y, S - pad - 4, y) for y in [y_of(v) for v in (0, 30, 60, 90, 120)])
    r = 52 if not small else 44
    return f'''<svg xmlns="http://www.w3.org/2000/svg" width="{S}" height="{S}" viewBox="0 0 {S} {S}">
<defs>
  <linearGradient id="bg" x1="0" y1="0" x2="1" y2="1">
    <stop offset="0" stop-color="#1d2b6b"/><stop offset="1" stop-color="#0b4a5e"/>
  </linearGradient>
  <linearGradient id="sheen" x1="0" y1="0" x2="0" y2="1">
    <stop offset="0" stop-color="#ffffff" stop-opacity="0.10"/><stop offset="0.5" stop-color="#ffffff" stop-opacity="0"/>
  </linearGradient>
</defs>
<rect x="6" y="6" width="244" height="244" rx="{r}" fill="url(#bg)"/>
<rect x="6" y="6" width="244" height="244" rx="{r}" fill="url(#sheen)"/>
{grid}
{paths}
</svg>'''

def render(text, size, tmp):
    src = os.path.join(tmp, "i.svg")
    out = os.path.join(tmp, "i%d.png" % size)
    open(src, "w").write(text)
    subprocess.run(["rsvg-convert", "-w", str(size), "-h", str(size), src, "-o", out], check=True)
    return Image.open(out).convert("RGBA")

with tempfile.TemporaryDirectory() as tmp:
    sizes = [256, 128, 64, 48, 40, 32, 24, 20, 16]
    imgs = {s: render(svg(s <= 40), s, tmp) for s in sizes}
    imgs[256].save(os.path.join(HERE, "icon-256.png"))
    ico = os.path.join(HERE, "..", "apo", "iso226.ico")
    imgs[256].save(ico, format="ICO", sizes=[(s, s) for s in sizes],
                   append_images=[imgs[s] for s in sizes[1:]])
    # a contact sheet to look at
    sheet = Image.new("RGBA", (sum(sizes) + 10 * len(sizes) + 10, 276), (240, 240, 240, 255))
    x = 10
    for s in sizes:
        sheet.alpha_composite(imgs[s], (x, 10)); x += s + 10
    sheet.save(os.path.join(tmp, "sheet.png"))   # (to look at while editing: save it somewhere visible)
print("wrote apo/iso226.ico and installer/icon-256.png")
