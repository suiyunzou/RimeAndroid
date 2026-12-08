# -*- coding: utf-8 -*-
"""Lane-based flow renderer: fixed 1600x1000 PNG, flat style, Pillow only.

Same contract as `render_figure.py`: the spec carries every number and label,
this module only does layout, fonts, colours and arrows. It never contains
business numbers, so figures stay reproducible from the spec alone.

spec fields
-----------
title      : one-line conclusion, with the numbers in the sentence
subtitle   : scope / n / device / evidence grade
lanes      : list of 1-3 lanes, each
             {name, color, note, stages: [{title, detail, kind}]}
             kind: in | step | diff | out   (diff is highlighted)
legend     : optional list of 1-3 chips shown under the lanes
             {label, detail, color}
footnote   : data file, device, generator script
"""
from __future__ import annotations

import json
import pathlib
import sys

from PIL import Image, ImageDraw, ImageFont

WIDTH, HEIGHT = 1600, 1000
MARGIN = 60

COLORS = {
    "ink": "#0F172A",
    "muted": "#64748B",
    "line": "#CBD5E1",
    "panel": "#F8FAFC",
    "panel_line": "#E2E8F0",
    "blue": "#2563EB",
    "slate": "#94A3B8",
    "green": "#16A34A",
    "red": "#DC2626",
    "amber": "#F59E0B",
    "violet": "#7C3AED",
    "white": "#FFFFFF",
}

FACE_REG = r"C:\Windows\Fonts\msyh.ttc"
FACE_BOLD = r"C:\Windows\Fonts\msyhbd.ttc"

_FONT_CACHE: dict = {}


def find_font(bold: bool) -> str:
    order = [FACE_BOLD, FACE_REG] if bold else [FACE_REG, FACE_BOLD]
    for path in order:
        if pathlib.Path(path).exists():
            return path
    raise SystemExit("no CJK font found: expected %s" % FACE_REG)


def font(size: int, bold: bool = False):
    key = (size, bold)
    if key not in _FONT_CACHE:
        _FONT_CACHE[key] = ImageFont.truetype(find_font(bold), size)
    return _FONT_CACHE[key]


def color(name: str) -> str:
    return COLORS.get(name, name if str(name).startswith("#") else COLORS["ink"])


def wrap(draw, text: str, face, max_width: float) -> list:
    """Character-level wrap that keeps ASCII words intact where possible."""
    text = str(text or "")
    lines, current = [], ""
    for ch in text:
        probe = current + ch
        if draw.textlength(probe, font=face) <= max_width or not current:
            current = probe
        else:
            lines.append(current)
            current = ch
    if current:
        lines.append(current)
    return lines


def clip(draw, text: str, face, max_width: float, max_lines: int) -> list:
    lines = wrap(draw, text, face, max_width)
    if len(lines) <= max_lines:
        return lines
    head = lines[:max_lines]
    tail = head[-1]
    while tail and draw.textlength(tail + "…", font=face) > max_width:
        tail = tail[:-1]
    head[-1] = tail + "…"
    return head


def render(spec: dict, out_path) -> dict:
    lanes = spec.get("lanes") or []
    if not 1 <= len(lanes) <= 3:
        raise SystemExit("spec.lanes must contain one to three lanes")

    image = Image.new("RGB", (WIDTH, HEIGHT), COLORS["white"])
    draw = ImageDraw.Draw(image)

    # ---- header -------------------------------------------------------
    y = 44
    title = spec.get("title") or ""
    top = clip(draw, title, font(30, True), WIDTH - 2 * MARGIN, 2)
    for line in top:
        draw.text((MARGIN, y), line, font=font(30, True), fill=COLORS["ink"])
        y += 40
    subtitle = spec.get("subtitle")
    if subtitle:
        for line in clip(draw, subtitle, font(16), WIDTH - 2 * MARGIN, 2):
            draw.text((MARGIN, y), line, font=font(16), fill=COLORS["muted"])
            y += 24
    y += 16
    draw.line([(MARGIN, y), (WIDTH - MARGIN, y)], fill=COLORS["line"], width=2)
    y += 24

    # ---- lanes --------------------------------------------------------
    legend = spec.get("legend") or []
    footer_h = 64
    legend_h = 86 if legend else 0
    lane_area = HEIGHT - y - footer_h - legend_h
    pitch = lane_area // len(lanes)

    stage_count = max(len(lane.get("stages") or []) for lane in lanes)
    stage_count = max(stage_count, 1)
    gap = 12
    box_w = int((WIDTH - 2 * MARGIN - gap * (stage_count - 1)) / stage_count)
    box_w = min(box_w, 190)
    box_h = min(132, pitch - 62)

    for index, lane in enumerate(lanes):
        lane_top = y + index * pitch
        name = lane.get("name") or ""
        note = lane.get("note") or ""
        accent = color(lane.get("color", "blue"))

        draw.rectangle(
            [MARGIN, lane_top + 4, MARGIN + 8, lane_top + 30], fill=accent
        )
        draw.text((MARGIN + 18, lane_top + 6), name, font=font(20, True), fill=COLORS["ink"])
        name_w = draw.textlength(name, font=font(20, True))
        if note:
            draw.text(
                (MARGIN + 18 + name_w + 16, lane_top + 10),
                note,
                font=font(14),
                fill=COLORS["muted"],
            )

        stages = lane.get("stages") or []
        by = lane_top + 40
        for s_index, stage in enumerate(stages):
            bx = MARGIN + s_index * (box_w + gap)
            kind = stage.get("kind", "step")
            if kind == "diff":
                fill, outline, width = "#FFF7ED", COLORS["amber"], 3
            elif kind == "in":
                fill, outline, width = "#F1F5F9", COLORS["slate"], 2
            elif kind == "out":
                fill, outline, width = "#F0FDF4", COLORS["green"], 2
            else:
                fill, outline, width = COLORS["panel"], COLORS["panel_line"], 2
            draw.rectangle([bx, by, bx + box_w, by + box_h], fill=fill, outline=outline, width=width)

            pad = 9
            text_w = box_w - 2 * pad
            ty = by + pad
            for line in clip(draw, stage.get("title", ""), font(15, True), text_w, 2):
                draw.text((bx + pad, ty), line, font=font(15, True), fill=COLORS["ink"])
                ty += 19
            ty += 3
            for line in clip(draw, stage.get("detail", ""), font(12), text_w, 4):
                draw.text((bx + pad, ty), line, font=font(12), fill=COLORS["muted"])
                ty += 16

            if s_index < len(stages) - 1:
                ax = bx + box_w + 1
                mid = by + box_h // 2
                draw.line([(ax, mid), (ax + gap - 2, mid)], fill=COLORS["line"], width=2)
                draw.polygon(
                    [(ax + gap - 1, mid), (ax + gap - 7, mid - 5), (ax + gap - 7, mid + 5)],
                    fill=COLORS["line"],
                )

    # ---- legend -------------------------------------------------------
    if legend:
        ly = HEIGHT - footer_h - legend_h + 12
        draw.line([(MARGIN, ly - 6), (WIDTH - MARGIN, ly - 6)], fill=COLORS["panel_line"], width=2)
        lx = MARGIN
        chip_w = (WIDTH - 2 * MARGIN - 24 * (len(legend) - 1)) // len(legend)
        for index, chip in enumerate(legend):
            accent = color(chip.get("color", "slate"))
            cx = MARGIN + index * (chip_w + 24)
            draw.rectangle([cx, ly + 4, cx + chip_w, ly + 62], fill=COLORS["panel"],
                           outline=COLORS["panel_line"])
            draw.rectangle([cx, ly + 4, cx + 6, ly + 62], fill=accent)
            draw.text((cx + 18, ly + 12), chip.get("label", ""), font=font(16, True), fill=COLORS["ink"])
            ty = ly + 34
            for line in clip(draw, chip.get("detail", ""), font(13), chip_w - 30, 2):
                draw.text((cx + 18, ty), line, font=font(13), fill=COLORS["muted"])
                ty += 17

    # ---- footnote -----------------------------------------------------
    fnote = spec.get("footnote")
    if fnote:
        fy = HEIGHT - 34
        for line in clip(draw, fnote, font(12), WIDTH - 2 * MARGIN, 1):
            draw.text((MARGIN, fy), line, font=font(12), fill=COLORS["muted"])

    out_path = pathlib.Path(out_path)
    out_path.parent.mkdir(parents=True, exist_ok=True)
    image.save(out_path, "PNG")
    payload = out_path.read_bytes()
    import hashlib

    return {
        "path": str(out_path),
        "bytes": len(payload),
        "sha256": hashlib.sha256(payload).hexdigest(),
        "width": WIDTH,
        "height": HEIGHT,
    }


def main(argv) -> int:
    if len(argv) != 3:
        print("usage: render_flow.py spec.json out.png")
        return 2
    spec = json.loads(pathlib.Path(argv[1]).read_text(encoding="utf-8"))
    result = render(spec, argv[2])
    print(json.dumps(result, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
