"""The Android apps' user manuals as PDFs, from their Markdown (docs/*.md, the text GitHub shows) and the emulator
screenshots in docs/img/android (docs/screens/take_screens.sh). Same look as the Windows program's manual
(docs/make_manual.py on main). Usage: python3 docs/make_android_manuals.py  -> docs/*.pdf beside the .md files.

Markdown understood: # title, ## and ### headings, paragraphs, - and 1. lists (nested by indent, continuation lines),
``` code blocks, **bold**, *italic*, `code`, [links](url), and image lines ![caption](path) (consecutive ones share
a row)."""
import os
import re
import sys

from PIL import Image as PILImage
from reportlab.lib import colors
from reportlab.lib.enums import TA_CENTER
from reportlab.lib.pagesizes import A4
from reportlab.lib.styles import ParagraphStyle, getSampleStyleSheet
from reportlab.lib.units import mm
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFont
from reportlab.platypus import (BaseDocTemplate, Frame, Image, KeepTogether, ListFlowable, ListItem, PageBreak,
                                PageTemplate, Paragraph, Spacer, Table, TableStyle)

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = "https://github.com/willpaulsmith-maker/iso226-loudness-eq"
BRANCH = "android"

MANUALS = [  # (markdown, pdf, footer name, accent colour, cover screenshot)
    ("ISO226_Loudness_Android_Manual.md", "ISO226_Loudness_Android_Manual.pdf", "ISO 226 Loudness for Android",
     "#8e2b21", "loud-settings"),
    ("Headphone_Virtualiser_Manual.md", "Headphone_Virtualiser_Manual.pdf", "Headphone Virtualiser for Android",
     "#1f6f78", "hpv-measured"),
    ("ISO226_Player_Manual.md", "ISO226_Player_Manual.pdf", "ISO 226 Player for Android", "#3f3d99",
     "player-playing"),
]

# Fonts: Liberation Sans (Helvetica's metrics, and the Unicode the manuals use), DejaVu Sans Mono for code
FD = "/usr/share/fonts/truetype"
pdfmetrics.registerFont(TTFont("Sans", f"{FD}/liberation/LiberationSans-Regular.ttf"))
pdfmetrics.registerFont(TTFont("Sans-Bold", f"{FD}/liberation/LiberationSans-Bold.ttf"))
pdfmetrics.registerFont(TTFont("Sans-Italic", f"{FD}/liberation/LiberationSans-Italic.ttf"))
pdfmetrics.registerFont(TTFont("Sans-BoldItalic", f"{FD}/liberation/LiberationSans-BoldItalic.ttf"))
pdfmetrics.registerFont(TTFont("Mono", f"{FD}/dejavu/DejaVuSansMono.ttf"))
pdfmetrics.registerFontFamily("Sans", normal="Sans", bold="Sans-Bold", italic="Sans-Italic", boldItalic="Sans-BoldItalic")
GLYPHS = set(TTFont("x", f"{FD}/liberation/LiberationSans-Regular.ttf").face.charToGlyph.keys())

INK = colors.HexColor("#222222")
MUTED = colors.HexColor("#666666")
SOFT = colors.HexColor("#f4efec")
RULE = colors.HexColor("#d8cfca")


def styles(accent):
    ss = getSampleStyleSheet()
    body = ParagraphStyle("body", parent=ss["Normal"], fontName="Sans", fontSize=10, leading=14.5, textColor=INK,
                          spaceAfter=6)
    return {
        "body": body,
        "item": ParagraphStyle("item", parent=body, spaceAfter=2),
        "small": ParagraphStyle("small", parent=body, fontSize=8.5, leading=12, textColor=MUTED),
        "cap": ParagraphStyle("cap", parent=body, fontSize=8, leading=10.5, textColor=MUTED, alignment=TA_CENTER,
                              spaceAfter=0),
        "h1": ParagraphStyle("h1", parent=body, fontName="Sans-Bold", fontSize=16, leading=20, textColor=accent,
                             spaceBefore=14, spaceAfter=6, keepWithNext=1),
        "h2": ParagraphStyle("h2", parent=body, fontName="Sans-Bold", fontSize=11.5, leading=15, spaceBefore=8,
                             spaceAfter=3, keepWithNext=1),
        "title": ParagraphStyle("title", parent=body, fontName="Sans-Bold", fontSize=28, leading=33,
                                textColor=accent, spaceAfter=4),
        "subtitle": ParagraphStyle("subtitle", parent=body, fontSize=13, leading=18, textColor=MUTED, spaceAfter=14),
        "mono": ParagraphStyle("mono", parent=body, fontName="Mono", fontSize=8.5, leading=12, spaceAfter=0),
    }


def safe(text):
    """Characters the font lacks, swapped for near equivalents."""
    swap = {"▸": "›", "✓": "+", "✗": "x"}
    return "".join(swap.get(c, c) if ord(c) not in GLYPHS and c not in "\n" else c for c in text)


def url_of(u):
    if re.match(r"[a-z]+://", u):
        return u
    path = os.path.normpath(os.path.join("docs", u)).replace("\\", "/")
    kind = "raw" if path.endswith((".apk", ".pdf", ".png", ".exe", ".wav")) else "blob"
    return f"{REPO}/{kind}/{BRANCH}/{path}"


def inline(t, accent_hex):
    t = t.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    codes = []

    def keep(m):
        codes.append(m.group(1))
        return f"\x00{len(codes) - 1}\x00"
    t = re.sub(r"`([^`]+)`", keep, t)
    t = re.sub(r"\[([^\]]+)\]\(([^)]+)\)", lambda m: f'<a href="{url_of(m.group(2))}" color="{accent_hex}">{m.group(1)}</a>', t)
    t = re.sub(r"\*\*(.+?)\*\*", r"<b>\1</b>", t)
    t = re.sub(r"(?<![\w*])\*(?!\s)(.+?)(?<!\s)\*(?![\w*])", r"<i>\1</i>", t)
    t = re.sub("\x00(\\d+)\x00", lambda m: f'<font face="Mono" size="8.8">{codes[int(m.group(1))]}</font>', t)
    return safe(t)


def shot(path, width):
    """A phone screenshot without the status and navigation bars, framed."""
    im = PILImage.open(path)
    w, h = im.size
    top, bottom = int(h * 0.027), int(h * 0.054)
    crop = im.crop((0, top, w, h - bottom)).convert("RGB")
    out = path.replace(".png", ".crop.jpg").replace("/android/", "/android/.crop/")
    os.makedirs(os.path.dirname(out), exist_ok=True)
    crop.save(out, quality=88)
    ch = width * crop.size[1] / crop.size[0]
    img = Image(out, width=width, height=ch)
    t = Table([[img]], colWidths=[width + 2])
    t.setStyle(TableStyle([("BOX", (0, 0), (-1, -1), 0.6, RULE), ("LEFTPADDING", (0, 0), (-1, -1), 1),
                           ("RIGHTPADDING", (0, 0), (-1, -1), 1), ("TOPPADDING", (0, 0), (-1, -1), 1),
                           ("BOTTOMPADDING", (0, 0), (-1, -1), 1)]))
    return t


def image_row(items, st):
    n = len(items)
    width = {1: 62, 2: 58, 3: 50}.get(n, 50) * mm
    cells, caps = [], []
    for cap, path in items:
        p = os.path.normpath(os.path.join(HERE, path))
        cells.append(shot(p, width) if os.path.exists(p) else Paragraph(f"(missing {path})", st["small"]))
        caps.append(Paragraph(safe(cap), st["cap"]))
    t = Table([cells, caps], colWidths=[width + 8 * mm] * n)
    t.setStyle(TableStyle([("ALIGN", (0, 0), (-1, -1), "CENTER"), ("VALIGN", (0, 0), (-1, -1), "TOP"),
                           ("TOPPADDING", (0, 1), (-1, 1), 3), ("BOTTOMPADDING", (0, 1), (-1, 1), 8)]))
    return KeepTogether([Spacer(1, 4), t])


def build(md, pdf, name, accent_hex, cover):
    accent = colors.HexColor(accent_hex)
    st = styles(accent)
    lines = open(os.path.join(HERE, md), encoding="utf-8").read().split("\n")
    story = []
    # title: "<name> — user manual (version x)"
    m = re.match(r"#\s+(.*?)\s+[—-]\s+user manual\s*\((.*)\)", lines[0])
    title, version = (m.group(1), m.group(2)) if m else (lines[0].lstrip("# "), "")
    story += [Spacer(1, 18 * mm), Paragraph(safe(title), st["title"]),
              Paragraph(safe("User manual" + (" · " + version if version else "")), st["subtitle"])]
    i = 1
    # the intro (up to the first heading) on the cover, beside a screenshot
    intro = []
    while i < len(lines) and not lines[i].startswith("## "):
        intro.append(lines[i])
        i += 1
    intro_flow = blocks(intro, st, accent_hex)
    cp = os.path.join(HERE, "img/android", cover + ".png")
    if os.path.exists(cp):
        t = Table([[intro_flow, shot(cp, 60 * mm)]], colWidths=[100 * mm, 70 * mm])
        t.setStyle(TableStyle([("VALIGN", (0, 0), (-1, -1), "TOP"), ("LEFTPADDING", (0, 0), (0, 0), 0),
                               ("RIGHTPADDING", (0, 0), (0, 0), 8 * mm)]))
        story.append(t)
    else:
        story += intro_flow
    story.append(PageBreak())
    story += blocks(lines[i:], st, accent_hex)

    def footer(canv, doc):
        canv.saveState()
        canv.setFont("Sans", 8)
        canv.setFillColor(MUTED)
        canv.drawString(20 * mm, 12 * mm, f"{name} - User Manual")
        canv.drawRightString(A4[0] - 20 * mm, 12 * mm, "Page %d" % doc.page)
        canv.setStrokeColor(RULE)
        canv.line(20 * mm, 16 * mm, A4[0] - 20 * mm, 16 * mm)
        canv.setFillColor(accent)
        canv.rect(0, A4[1] - 6 * mm, A4[0], 6 * mm, stroke=0, fill=1)
        canv.restoreState()

    doc = BaseDocTemplate(os.path.join(HERE, pdf), pagesize=A4, leftMargin=20 * mm, rightMargin=20 * mm,
                          topMargin=18 * mm, bottomMargin=22 * mm, title=f"{name} - User Manual", author="")
    doc.addPageTemplates([PageTemplate(id="p", frames=[Frame(doc.leftMargin, doc.bottomMargin, doc.width, doc.height)],
                                       onPage=footer)])
    doc.build(story)
    print("wrote", pdf)


LIST_RE = re.compile(r"^(\s*)(-|\d+\.)\s+(.*)$")
IMG_RE = re.compile(r"^\s*!\[([^\]]*)\]\(([^)]+)\)\s*$")


def blocks(lines, st, accent_hex):
    out = []
    i = 0
    para = []

    def flush():
        if para:
            out.append(Paragraph(inline(" ".join(s.strip() for s in para), accent_hex), st["body"]))
            para.clear()
    while i < len(lines):
        ln = lines[i]
        if not ln.strip():
            flush(); i += 1; continue
        if ln.startswith("## "):
            flush(); out.append(Paragraph(inline(ln[3:], accent_hex), st["h1"])); i += 1; continue
        if ln.startswith("### "):
            flush(); out.append(Paragraph(inline(ln[4:], accent_hex), st["h2"])); i += 1; continue
        if ln.strip().startswith("```"):
            flush(); out.append(code_block(lines, i, st)); i = skip_code(lines, i); continue
        if IMG_RE.match(ln):
            flush()
            items = []
            while i < len(lines) and IMG_RE.match(lines[i]):
                m = IMG_RE.match(lines[i]); items.append((m.group(1), m.group(2))); i += 1
            for k in range(0, len(items), 3):
                out.append(image_row(items[k:k + 3], st))
            continue
        if LIST_RE.match(ln):
            flush()
            lst, i = parse_list(lines, i, st, accent_hex)
            out.append(lst)
            continue
        para.append(ln); i += 1
    flush()
    return out


def skip_code(lines, i):
    i += 1
    while i < len(lines) and not lines[i].strip().startswith("```"):
        i += 1
    return i + 1


def code_block(lines, i, st):
    j = i + 1
    code = []
    while j < len(lines) and not lines[j].strip().startswith("```"):
        code.append(lines[j].strip())
        j += 1
    p = Paragraph("<br/>".join(c.replace("&", "&amp;").replace("<", "&lt;") for c in code), st["mono"])
    t = Table([[p]], colWidths=[150 * mm])
    t.setStyle(TableStyle([("BACKGROUND", (0, 0), (-1, -1), SOFT), ("LEFTPADDING", (0, 0), (-1, -1), 8),
                           ("TOPPADDING", (0, 0), (-1, -1), 6), ("BOTTOMPADDING", (0, 0), (-1, -1), 6)]))
    return KeepTogether([Spacer(1, 2), t, Spacer(1, 6)])


def parse_list(lines, i, st, accent_hex):
    """A list starting at line i (its indent sets the level); returns (flowable, next line)."""
    base = len(LIST_RE.match(lines[i]).group(1))
    numbered = LIST_RE.match(lines[i]).group(2)[0].isdigit()
    items = []
    while i < len(lines):
        ln = lines[i]
        m = LIST_RE.match(ln)
        if not ln.strip():
            # a blank line ends the list unless the next text is indented into it
            k = i + 1
            while k < len(lines) and not lines[k].strip():
                k += 1
            if k < len(lines) and (len(lines[k]) - len(lines[k].lstrip())) > base:
                if items and items[-1]["sub"] and isinstance(items[-1]["sub"][-1], list):
                    items[-1]["sub"].append(None)   # ends that paragraph
                i = k
                continue
            break
        indent = len(ln) - len(ln.lstrip())
        if m and indent == base:
            items.append({"text": [m.group(3)], "sub": []})
            i += 1
        elif m and indent > base and items:
            sub, i = parse_list(lines, i, st, accent_hex)
            items[-1]["sub"].append(sub)
        elif indent > base and items:
            if ln.strip().startswith("```"):
                items[-1]["sub"].append(code_block(lines, i, st))
                i = skip_code(lines, i)
            elif IMG_RE.match(ln):
                m2 = IMG_RE.match(ln)
                items[-1]["sub"].append(image_row([(m2.group(1), m2.group(2))], st))
                i += 1
            elif items[-1]["sub"]:   # text after a code block or sub-list: one paragraph per run of lines
                sub = items[-1]["sub"]
                if sub and isinstance(sub[-1], list):
                    sub[-1].append(ln.strip())
                else:
                    sub.append([ln.strip()])
                i += 1
            else:
                items[-1]["text"].append(ln.strip())
                i += 1
        else:
            break
    accent = st["h1"].textColor
    li = []
    for it in items:
        fl = [Paragraph(inline(" ".join(it["text"]), accent_hex), st["item"])] + \
             [Paragraph(inline(" ".join(x), accent_hex), st["item"]) if isinstance(x, list) else x
              for x in it["sub"] if x is not None]
        li.append(ListItem(fl, leftIndent=14, bulletColor=accent))
    kw = dict(bulletType="1", bulletFontName="Sans-Bold", bulletFontSize=9) if numbered else \
        dict(bulletType="bullet", start="•", bulletFontSize=9)
    return ListFlowable(li, leftIndent=14, **kw), i


if __name__ == "__main__":
    only = sys.argv[1:]
    for m in MANUALS:
        if not only or any(o in m[0] for o in only):
            build(*m)
