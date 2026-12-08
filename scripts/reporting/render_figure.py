#!/usr/bin/env python3
"""Render a data-driven report figure from a small JSON spec.

The project's human-facing reports must carry figures whose numbers come from
result files, not from hand-edited drawing code.  This renderer is deliberately
domain-neutral: a report supplies titles, two bar panels, optional target lines,
chips and a footnote; the script owns layout, fonts and colours.

Spec (UTF-8 JSON)::

    {
      "title": "一句话结论",
      "subtitle": "口径、n、数据来源",
      "panels": [
        {
          "title": "700 全拼 top1",
          "unit": "%",
          "max": 70,
          "target": 59.98,
          "target_label": "目标带 59.98",
          "bars": [
            {"label": "引擎", "value": 30.43, "display": "30.43", "color": "slate"},
            {"label": "产品", "value": 50.0, "display": "50.00", "color": "blue", "highlight": true}
          ],
          "note": "产品 = 短行索引规则 + 长行引擎"
        }
      ],
      "chips": [{"label": "30/30", "detail": "抽样短词", "color": "green"}],
      "footnote": "数据：reports/*.json；图为脚本生成。"
    }

Exactly one or two panels are supported.  ``target`` is optional and draws a
dashed amber line; ``display`` is optional and only changes the printed value.
Colours are names from ``COLORS`` or ``#RRGGBB``.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import pathlib
import sys

from PIL import Image, ImageDraw, ImageFont

WIDTH = 1600
HEIGHT = 1000
MARGIN = 80
PANEL_GAP = 40
FONT_DIRS = [
    pathlib.Path("C:/Windows/Fonts"),
    pathlib.Path("/usr/share/fonts/truetype"),
    pathlib.Path("/System/Library/Fonts"),
]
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


def resolve_color(value: str) -> str:
    return COLORS.get(value, value)


def find_font(bold: bool) -> pathlib.Path:
    names = ["msyhbd.ttc", "msyh.ttc"] if bold else ["msyh.ttc", "msyhbd.ttc"]
    for directory in FONT_DIRS:
        for name in names:
            candidate = directory / name
            if candidate.is_file():
                return candidate
    for name in ("DejaVuSans-Bold.ttf", "DejaVuSans.ttf"):
        for directory in FONT_DIRS:
            candidate = directory / name
            if candidate.is_file():
                return candidate
    raise SystemExit("no usable font found; install Microsoft YaHei or DejaVu Sans")


def font(size: int, bold: bool = False) -> ImageFont.FreeTypeFont:
    return ImageFont.truetype(str(find_font(bold)), size=size)


def text_width(draw: ImageDraw.ImageDraw, text: str, face: ImageFont.FreeTypeFont) -> float:
    return draw.textlength(text, font=face)


def wrap(draw: ImageDraw.ImageDraw, text: str, face: ImageFont.FreeTypeFont, width: int) -> list[str]:
    """Wrap by words when possible, otherwise by character (CJK)."""
    if not text:
        return []
    if " " in text:
        words = text.split(" ")
        lines: list[str] = []
        current = ""
        for word in words:
            candidate = word if not current else current + " " + word
            if text_width(draw, candidate, face) <= width:
                current = candidate
            else:
                if current:
                    lines.append(current)
                current = word
        if current:
            lines.append(current)
        return lines
    lines = []
    current = ""
    for char in text:
        candidate = current + char
        if text_width(draw, candidate, face) <= width:
            current = candidate
        else:
            lines.append(current)
            current = char
    if current:
        lines.append(current)
    return lines


def fit_label(
    draw: ImageDraw.ImageDraw,
    text: str,
    max_width: int,
    max_lines: int = 2,
) -> tuple[ImageFont.FreeTypeFont, list[str]]:
    """Shrink and wrap a bar label so it never overlaps its neighbours."""
    for size in (19, 18, 17, 16, 15, 14, 13, 12, 11, 10):
        face = font(size)
        lines = wrap(draw, text, face, max_width)
        if lines and len(lines) <= max_lines and all(text_width(draw, line, face) <= max_width for line in lines):
            return face, lines
    face = font(10)
    lines = wrap(draw, text, face, max_width) or [text]
    if len(lines) > max_lines:
        lines = lines[:max_lines]
    if text_width(draw, lines[-1], face) > max_width:
        clipped = lines[-1]
        while clipped and text_width(draw, clipped + "…", face) > max_width:
            clipped = clipped[:-1]
        lines[-1] = clipped + "…"
    return face, lines


def dashed_line(draw: ImageDraw.ImageDraw, points: tuple[int, int, int, int], fill: str, width: int = 3) -> None:
    x1, y1, x2, y2 = points
    dash, gap = 14, 10
    x = x1
    while x < x2:
        draw.line((x, y1, min(x + dash, x2), y2), fill=fill, width=width)
        x += dash + gap


def draw_panel(draw: ImageDraw.ImageDraw, panel: dict, box: tuple[int, int, int, int]) -> None:
    x1, y1, x2, y2 = box
    draw.rounded_rectangle(box, radius=22, fill=COLORS["panel"], outline=COLORS["panel_line"], width=2)
    draw.text((x1 + 30, y1 + 24), panel["title"], font=font(28, True), fill=COLORS["ink"])

    bars = panel.get("bars", [])
    if not bars:
        return
    maximum = float(panel.get("max") or max(float(bar["value"]) for bar in bars) * 1.25 or 1)
    unit = panel.get("unit", "")
    plot_left = x1 + 64
    plot_right = x2 - 40
    plot_width = plot_right - plot_left
    slot = plot_width / len(bars)
    bar_width = min(96, slot * 0.56)

    # Lay the x-axis labels out first: their height decides how much room the
    # chart must leave below the baseline.
    label_layout = [fit_label(draw, bar["label"], slot - 8) for bar in bars]
    label_lines = max(len(lines) for _, lines in label_layout)
    line_height = 26
    chart_top = y1 + 110
    chart_bottom = y2 - 96 - (label_lines - 1) * line_height
    chart_height = chart_bottom - chart_top

    # Horizontal grid and scale labels.
    steps = 4
    for step in range(steps + 1):
        value = maximum * step / steps
        y = chart_bottom - chart_height * step / steps
        draw.line((plot_left, y, plot_right, y), fill="#E2E8F0", width=1)
        draw.text((x1 + 22, y - 12), f"{value:g}", font=font(16), fill=COLORS["muted"])

    target = panel.get("target")
    target_y = None
    if target is not None:
        target_y = chart_bottom - chart_height * (float(target) / maximum)
        dashed_line(draw, (plot_left, target_y, plot_right, target_y), COLORS["amber"], 3)

    for index, bar in enumerate(bars):
        value = float(bar["value"])
        height = 0 if maximum <= 0 else chart_height * max(0.0, value) / maximum
        center = plot_left + slot * (index + 0.5)
        left = center - bar_width / 2
        top = chart_bottom - height
        color = resolve_color(bar.get("color", "blue"))
        draw.rounded_rectangle((left, top, left + bar_width, chart_bottom), radius=10, fill=color)
        if bar.get("highlight"):
            draw.rounded_rectangle(
                (left - 3, top - 3, left + bar_width + 3, chart_bottom + 3),
                radius=12,
                outline=COLORS["ink"],
                width=3,
            )
        shown = bar.get("display")
        if shown is None:
            shown = f"{value:g}{unit}"
        draw.text(
            (center - text_width(draw, shown, font(24, True)) / 2, top - 38),
            shown,
            font=font(24, True),
            fill=COLORS["ink"],
        )
        label_face, lines = label_layout[index]
        for line_index, line in enumerate(lines):
            draw.text(
                (
                    center - text_width(draw, line, label_face) / 2,
                    chart_bottom + 16 + line_index * line_height,
                ),
                line,
                font=label_face,
                fill=COLORS["muted"],
            )

    if target_y is not None:
        label = panel.get("target_label") or f"目标 {target:g}{unit}"
        label_width = text_width(draw, label, font(17, True))
        draw.rounded_rectangle(
            (plot_left + 6, target_y - 31, plot_left + 6 + label_width + 16, target_y - 7),
            radius=7,
            fill="#FEF3C7",
        )
        draw.text((plot_left + 14, target_y - 29), label, font=font(17, True), fill="#92400E")

    note = panel.get("note")
    if note:
        draw.text((x1 + 30, y2 - 52), note, font=font(17), fill=COLORS["muted"])


def draw_chip(draw: ImageDraw.ImageDraw, chip: dict, box: tuple[int, int, int, int]) -> None:
    x1, y1, x2, y2 = box
    draw.rounded_rectangle(box, radius=16, fill="#F1F5F9", outline="#E2E8F0", width=1)
    color = resolve_color(chip.get("color", "blue"))
    draw.ellipse((x1 + 18, y1 + (y2 - y1) / 2 - 7, x1 + 32, y1 + (y2 - y1) / 2 + 7), fill=color)
    label = chip["label"]
    draw.text((x1 + 44, y1 + 12), label, font=font(23, True), fill=COLORS["ink"])
    detail = chip.get("detail")
    if detail:
        draw.text((x1 + 44, y1 + 42), detail, font=font(16), fill=COLORS["muted"])


def render(spec: dict, out: pathlib.Path) -> dict:
    image = Image.new("RGB", (WIDTH, HEIGHT), COLORS["white"])
    draw = ImageDraw.Draw(image)
    draw.rectangle((0, 0, WIDTH, 8), fill=COLORS["ink"])

    title_lines = wrap(draw, spec["title"], font(40, True), WIDTH - 2 * MARGIN)
    y = 48
    for line in title_lines:
        draw.text((MARGIN, y), line, font=font(40, True), fill=COLORS["ink"])
        y += 50
    subtitle_lines = wrap(draw, spec.get("subtitle", ""), font(21), WIDTH - 2 * MARGIN)
    for line in subtitle_lines:
        draw.text((MARGIN, y + 2), line, font=font(21), fill=COLORS["muted"])
        y += 29

    panels = spec.get("panels", [])
    if not 1 <= len(panels) <= 2:
        raise SystemExit("spec.panels must contain one or two panels")
    panel_top = max(220, y + 20)
    panel_bottom = 760 if spec.get("chips") else 835
    if len(panels) == 1:
        boxes = [(MARGIN, panel_top, WIDTH - MARGIN, panel_bottom)]
    else:
        panel_width = (WIDTH - 2 * MARGIN - PANEL_GAP) // 2
        boxes = [
            (MARGIN, panel_top, MARGIN + panel_width, panel_bottom),
            (MARGIN + panel_width + PANEL_GAP, panel_top, WIDTH - MARGIN, panel_bottom),
        ]
    for panel, box in zip(panels, boxes):
        draw_panel(draw, panel, box)

    chips = spec.get("chips", [])
    if chips:
        chip_top = 792
        chip_bottom = 864
        gap = 14
        chip_width = (WIDTH - 2 * MARGIN - gap * (len(chips) - 1)) // len(chips)
        for index, chip in enumerate(chips):
            x1 = MARGIN + index * (chip_width + gap)
            draw_chip(draw, chip, (x1, chip_top, x1 + chip_width, chip_bottom))

    footnote = spec.get("footnote", "")
    if footnote:
        lines = wrap(draw, footnote, font(17), WIDTH - 2 * MARGIN)
        y = HEIGHT - 48 - 24 * len(lines)
        for line in lines:
            draw.text((MARGIN, y), line, font=font(17), fill=COLORS["muted"])
            y += 24

    out.parent.mkdir(parents=True, exist_ok=True)
    image.save(out, "PNG", optimize=True)
    payload = out.read_bytes()
    return {
        "path": str(out),
        "bytes": len(payload),
        "sha256": hashlib.sha256(payload).hexdigest(),
        "width": WIDTH,
        "height": HEIGHT,
    }


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("spec", type=pathlib.Path)
    parser.add_argument("out", type=pathlib.Path)
    args = parser.parse_args()
    spec = json.loads(args.spec.read_text(encoding="utf-8"))
    print(json.dumps(render(spec, args.out), ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
