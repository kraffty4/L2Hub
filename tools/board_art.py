# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Рисунки «Вестника Адена» для доски Alt+B (docs/BOARD.md, «Рисунки»): гравюры под бумагу газеты, всё нарисовано кодом, чужих картинок нет.

Рисунок 256×128 режется на две полосы 256×64: крупнее в пакете эмблемы High Five никто не слал. Полоса — DDS DXT1, заголовок как у DDSConverter Mobius.
Клиент помнит картинку по номеру, поэтому у изменившейся полосы номер новый, а у прежней остаётся: их помнит index.txt.

  python -X utf8 tools/board_art.py                      записать phantoms/ct26_highfive/dist/game/data/L2HubBoardArt
  python -X utf8 tools/board_art.py --sheet лист.png     ещё и общий лист для просмотра
"""
import hashlib
import math
import struct
import sys
from pathlib import Path

from PIL import Image, ImageChops, ImageDraw

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "phantoms/ct26_highfive/dist/game/data/L2HubBoardArt"
FIRST = 7_100_000  # эмблемы идут с 1, капча — 19000–25000
WIDTH, HEIGHT, STRIP = 256, 128, 64
S = 6  # рисуем крупнее и уменьшаем: края гладкие

PAPER = (205, 189, 149)
LIGHT = (222, 208, 170)
WASH = (173, 154, 109)
MID = (134, 114, 73)
INK = (43, 32, 20)
RED = (138, 52, 26)
GLOW = (236, 214, 150)


def curve(points, closed=False, steps=10):
    """Плавная линия через точки (Катмулл — Ром)."""
    n = len(points)
    out = []
    for i in range(n if closed else n - 1):
        p = [points[(i + k) % n] if closed else points[max(0, min(n - 1, i + k))] for k in (-1, 0, 1, 2)]
        for s in range(steps):
            t = s / steps
            out.append(tuple(0.5 * (2 * p[1][a] + (p[2][a] - p[0][a]) * t + (2 * p[0][a] - 5 * p[1][a] + 4 * p[2][a] - p[3][a]) * t * t
                                    + (3 * p[1][a] - p[0][a] - 3 * p[2][a] + p[3][a]) * t ** 3) for a in (0, 1)))
    return out if closed else [*out, points[-1]]


def noise(seed):
    """Повторяемая случайность: одни и те же числа на любой машине."""
    x = (seed * 0x9E3779B1 + 0x7F4A7C15) & 0xFFFFFFFF
    x = ((x ^ (x >> 15)) * 0x85EBCA6B) & 0xFFFFFFFF
    return ((x ^ (x >> 13)) & 0xFFFF) / 0xFFFF


class Plate:
    """Доска гравюры. Все координаты — в точках готового рисунка."""

    def __init__(self, sky=0.45, horizon=78):
        self.im = Image.new("RGB", (WIDTH * S, HEIGHT * S), PAPER)
        self.draw = ImageDraw.Draw(self.im)
        # Небо — горизонтальный штрих: вверху гуще, к горизонту сходит на нет.
        for i, y in enumerate(range(5, horizon, 4)):
            thick = sky * (1 - (y - 5) / (horizon - 5)) * 2.6
            if thick > 0.2:
                wave = [(x, y + 0.5 * math.sin(x / 19 + i * 1.7)) for x in range(0, WIDTH + 8, 8)]
                self.line(wave, thick, WASH)

    def at(self, points):
        return [(x * S, y * S) for x, y in points]

    def fill(self, points, color=INK):
        self.draw.polygon(self.at(points), fill=color)

    def blob(self, points, color=INK):
        self.fill(curve(points, True), color)

    def line(self, points, width=1.0, color=INK):
        w = max(1, round(width * S))
        pts = self.at(points)
        self.draw.line(pts, fill=color, width=w, joint="curve")
        if w > 3:
            for x, y in (pts[0], pts[-1]):
                self.draw.ellipse((x - w / 2, y - w / 2, x + w / 2, y + w / 2), fill=color)

    def limb(self, points, start, end, color=INK):
        """Рука, нога, хвост: линия, которая сужается."""
        path = curve(points) if len(points) > 2 else points
        n = len(path) - 1
        for i in range(n):
            w = start + (end - start) * i / n
            self.line([path[i], path[i + 1]], w, color)

    def dot(self, x, y, r, color=INK, ry=None):
        ry = r if ry is None else ry
        self.draw.ellipse(((x - r) * S, (y - ry) * S, (x + r) * S, (y + ry) * S), fill=color)

    def ring(self, x, y, r, width, color=INK):
        self.draw.ellipse(((x - r) * S, (y - r) * S, (x + r) * S, (y + r) * S), outline=color, width=max(1, round(width * S)))

    def hatch(self, points, angle, step, width, color, smooth=False):
        """Штриховка внутри фигуры."""
        mask = Image.new("L", self.im.size, 0)
        ImageDraw.Draw(mask).polygon(self.at(curve(points, True) if smooth else points), fill=255)
        lines = Image.new("L", self.im.size, 0)
        d = ImageDraw.Draw(lines)
        c, s = math.cos(math.radians(angle)), math.sin(math.radians(angle))
        reach = 300
        k = -reach
        while k < reach:
            x, y = 128 - s * k, 64 + c * k
            d.line(self.at([(x - c * reach, y - s * reach), (x + c * reach, y + s * reach)]), fill=255, width=max(1, round(width * S)))
            k += step
        self.im.paste(Image.new("RGB", self.im.size, color), mask=ImageChops.multiply(mask, lines))

    def rays(self, x, y, near, far, count, color=GLOW, share=0.4, start=0.0, sweep=360.0):
        for i in range(count):
            a = math.radians(start + sweep * i / count)
            w = math.radians(sweep / count * share / 2)
            f = far * (0.82 + 0.18 * (i % 2))
            self.fill([(x + near * math.cos(a - w), y + near * math.sin(a - w)), (x + f * math.cos(a), y + f * math.sin(a)), (x + near * math.cos(a + w), y + near * math.sin(a + w))], color)

    def sun(self, x, y, r, rays=28, far=None):
        self.rays(x, y, r + 3, far or r * 2.6, rays, LIGHT, 0.5)
        self.dot(x, y, r, LIGHT)
        self.ring(x, y, r, 0.8, MID)
        self.ring(x, y, r + 2.2, 0.5, MID)

    def hills(self, seed, base, high, color=WASH, shade=MID, steps=9):
        """Горы с теневой стороной в штрихах."""
        pts = [(-6, base + 20)]
        peaks = []
        for i in range(steps + 1):
            x = -6 + (WIDTH + 12) * i / steps
            y = base - (high * (0.35 + 0.65 * noise(seed * 31 + i)) if i % 2 else high * 0.18 * noise(seed * 17 + i))
            pts.append((x, y))
            peaks.append((x, y))
        pts.append((WIDTH + 6, base + 20))
        self.fill(pts, color)
        for i in range(1, len(peaks) - 1, 2):
            top, right = peaks[i], peaks[i + 1]
            self.hatch([top, right, (right[0], base + 6), (top[0] - 3, base + 6), (top[0] + 3, (top[1] + base) / 2)], 62, 3.2, 1.1, shade)

    def ground(self, y, color=INK, lines=True, rough=1.6, seed=3):
        pts = [(-2, HEIGHT + 2)] + [(x, y + rough * (noise(seed * 97 + x) - 0.5) * 2) for x in range(-2, WIDTH + 8, 7)] + [(WIDTH + 6, HEIGHT + 2)]
        self.fill(pts, color)
        if lines:
            for i in range(26):
                x, w = WIDTH * noise(seed * 11 + i), 6 + 18 * noise(seed * 13 + i)
                yy = y + 4 + (HEIGHT - y - 7) * noise(seed * 19 + i)
                self.line([(x, yy), (x + w, yy + 0.4)], 0.7, MID)

    def grass(self, y, seed=5, count=26, color=INK):
        for i in range(count):
            x = WIDTH * noise(seed * 7 + i)
            for k in (-2, 0, 2):
                self.line([(x + k * 0.4, y + 1), (x + k, y - 3 - 2 * noise(seed + i + k))], 0.6, color)

    def birds(self, spots, color=INK):
        for x, y, r in spots:
            self.line(curve([(x - r, y - r * 0.4), (x - r * 0.45, y - r * 0.55), (x, y), (x + r * 0.45, y - r * 0.55), (x + r, y - r * 0.4)]), 0.9, color)

    def cloud(self, x, y, w):
        for i, (dx, r) in enumerate(((-0.34, 0.16), (-0.1, 0.24), (0.16, 0.2), (0.36, 0.13))):
            self.dot(x + dx * w, y - r * w * 0.35, r * w, LIGHT, r * w * 0.62)
        self.fill([(x - w * 0.5, y), (x + w * 0.5, y), (x + w * 0.42, y + 1.8), (x - w * 0.42, y + 1.8)], LIGHT)
        self.line([(x - w * 0.5, y + 1.8), (x + w * 0.5, y + 1.8)], 0.6, MID)

    # ---------- Люди и вещи ----------

    def flag(self, x, y, pole, w=20, h=11, color=RED, side=1, mark=False):
        self.line([(x, y), (x, y - pole)], 1.3)
        top = y - pole + 1
        cloth = curve([(x, top), (x + side * w * 0.35, top - 1.5), (x + side * w * 0.7, top + 1), (x + side * w, top - 0.8)])
        low = curve([(x + side * w, top + h - 0.8), (x + side * w * 0.72, top + h * 0.5 + 0.6), (x + side * w * 0.95, top + h * 0.42)][:1] + [(x + side * w * 0.7, top + h + 1), (x + side * w * 0.35, top + h - 1.5), (x, top + h)])
        self.fill(cloth + low, color)
        if mark:
            self.dot(x + side * w * 0.45, top + h * 0.5, h * 0.22, LIGHT)
        self.dot(x, y - pole, 1.3)

    def sword(self, grip, tip, width=2.6, color=INK, shine=True, guard=4.2):
        dx, dy = tip[0] - grip[0], tip[1] - grip[1]
        size = math.hypot(dx, dy)
        ux, uy = dx / size, dy / size
        nx, ny = -uy, ux
        w = width / 2
        near = (grip[0] + ux * size * 0.16, grip[1] + uy * size * 0.16)
        far = (tip[0] - ux * width * 1.6, tip[1] - uy * width * 1.6)
        self.fill([(near[0] + nx * w, near[1] + ny * w), (far[0] + nx * w * 0.8, far[1] + ny * w * 0.8), tip, (far[0] - nx * w * 0.8, far[1] - ny * w * 0.8), (near[0] - nx * w, near[1] - ny * w)], color)
        if shine:
            self.line([(near[0] + nx * w * 0.3, near[1] + ny * w * 0.3), (far[0] + nx * w * 0.2, far[1] + ny * w * 0.2)], width * 0.22, LIGHT)
        self.line([grip, near], width * 0.62, color)
        self.line([(near[0] + nx * guard, near[1] + ny * guard), (near[0] - nx * guard, near[1] - ny * guard)], width * 0.5, color)
        self.dot(*grip, width * 0.5, color)

    def spear(self, x, y, top, lean=0.0, color=INK):
        tip = (x + lean, top)
        self.line([(x, y), tip], 0.9, color)
        self.fill([(tip[0] - 1.6, top + 1), (tip[0] + lean * 0.05, top - 5.5), (tip[0] + 1.6, top + 1)], color)

    def man(self, x, y, h, side=1, legs=0.5, arms=(), cape=0.0, helmet="", color=INK, lean=0.0, trim=True):
        """Человек ростом h, стоит на y, смотрит в сторону side. arms — точки кисти от плеча в долях роста; cape — насколько развевается плащ."""
        def p(dx, dy):
            return x + side * (dx + lean * dy) * h, y - dy * h

        if cape:
            self.blob([p(-0.02, 0.8), p(-0.12, 0.74), p(-0.2 - cape * 0.5, 0.42), p(-0.24 - cape, 0.12), p(-0.12 - cape * 0.6, 0.2), p(-0.06 - cape * 0.3, 0.1), p(0.03, 0.4)], color)
        for foot in (-0.24 * legs, 0.26 * legs):
            self.limb([p(foot * 0.25, 0.46), p(foot * 0.8 + 0.03, 0.25), p(foot, 0.02)], h * 0.15, h * 0.085, color)
            self.limb([p(foot - 0.02, 0.018), p(foot + 0.085, 0.018)], h * 0.06, h * 0.045, color)
        self.blob([p(-0.12, 0.8), p(0.11, 0.8), p(0.125, 0.66), p(0.085, 0.5), p(0.11, 0.38), p(-0.11, 0.38), p(-0.09, 0.52), p(-0.13, 0.68)], color)
        self.line([p(0, 0.78), p(0.01, 0.88)], h * 0.075, color)
        self.dot(*p(0.015, 0.915), h * 0.068, color, h * 0.078)
        for dx, dy in arms:
            bend = (dx * 0.5 + (0.03 if dy > 0 else 0.05), 0.75 + dy * 0.5 - 0.05)
            self.limb([p(0.06 if dx > 0 else -0.08, 0.765), p(*bend), p(dx, 0.75 + dy)], h * 0.085, h * 0.055, color)
        if helmet == "plume":
            self.limb([p(0.01, 0.98), p(-0.07, 1.06), p(-0.17, 0.99), p(-0.2, 0.88)], h * 0.07, h * 0.025, RED)
            self.line([p(0.03, 0.93), p(0.075, 0.93)], h * 0.018, LIGHT)
        elif helmet == "horns":
            for k in (-1, 1):
                self.limb([p(0.015 + k * 0.05, 0.95), p(0.015 + k * 0.13, 0.98), p(0.015 + k * 0.13, 1.07)], h * 0.04, h * 0.012, color)
        elif helmet == "hood":
            self.blob([p(-0.09, 0.8), p(-0.1, 0.92), p(-0.05, 1.02), p(0.05, 1.02), p(0.1, 0.92), p(0.07, 0.82)], color)
        elif helmet == "hat":
            self.line([p(-0.13, 0.965), p(0.16, 0.965)], h * 0.03, color)
            self.fill([p(-0.06, 0.96), p(-0.03, 1.1), p(0.02, 1.12), p(0.09, 0.96)], color)
        if trim:
            # Свет ложится с лица: тонкий блик по груди и поясу.
            self.line([p(0.088, 0.76), p(0.095, 0.66), p(0.065, 0.53)], h * 0.018, MID)
            self.line([p(-0.075, 0.49), p(0.075, 0.49)], h * 0.018, MID)

    def shield(self, x, y, r, mark=RED):
        self.dot(x, y, r)
        self.ring(x, y, r * 0.78, r * 0.12, MID)
        self.dot(x, y, r * 0.32, mark)

    def crowd(self, left, right, y, h, seed, spears=True, color=INK, side=1):
        """Строй: головы, плечи и лес копий."""
        n = max(2, int((right - left) / (h * 0.34)))
        for i in range(n):
            x = left + (right - left) * (i + 0.5) / n
            hh = h * (0.9 + 0.2 * noise(seed + i))
            if spears and i % 2 == 0:
                self.spear(x + 1.5, y, y - hh * 1.75 - 5 * noise(seed * 3 + i), side * (1.5 + 2 * noise(seed * 5 + i)), color)
            self.dot(x, y - hh + h * 0.1, h * 0.13, color, h * 0.15)
            self.blob([(x - h * 0.2, y + 3), (x - h * 0.22, y - hh * 0.6), (x, y - hh * 0.78), (x + h * 0.22, y - hh * 0.6), (x + h * 0.2, y + 3)], color)
            if i % 3 == 1:
                self.line([(x - h * 0.08, y - hh + h * 0.03), (x + h * 0.1, y - hh + h * 0.03)], h * 0.035, MID)

    def tower(self, x, base, w, h, teeth=4, color=INK, roof=False, window=True):
        self.fill([(x - w / 2, base), (x - w / 2 + 1, base - h), (x + w / 2 - 1, base - h), (x + w / 2, base)], color)
        if roof:
            self.fill([(x - w * 0.66, base - h), (x, base - h - w * 1.15), (x + w * 0.66, base - h)], color)
            self.hatch([(x, base - h - w * 1.05), (x + w * 0.56, base - h - 0.6), (x + 1, base - h - 0.6)], 75, 2.4, 0.6, MID)
        else:
            self.fill([(x - w * 0.6, base - h + 3), (x - w * 0.6, base - h - 2), (x + w * 0.6, base - h - 2), (x + w * 0.6, base - h + 3)], color)
            step = w * 1.2 / (teeth * 2 - 1)
            for i in range(teeth):
                left = x - w * 0.6 + i * 2 * step
                self.fill([(left, base - h - 1), (left, base - h - 5.5), (left + step, base - h - 5.5), (left + step, base - h - 1)], color)
        # Освещённая сторона: ряды камня.
        for i in range(int(h / 6)):
            yy = base - 4 - i * 6
            self.line([(x + w * 0.08, yy), (x + w * 0.4, yy)], 0.55, MID)
            self.line([(x + w * (0.18 if i % 2 else 0.3), yy), (x + w * (0.18 if i % 2 else 0.3), yy - 6)], 0.5, MID)
        if window:
            self.fill([(x - w * 0.2, base - h * 0.62), (x - w * 0.2, base - h * 0.75), (x - w * 0.08, base - h * 0.8), (x + w * 0.02, base - h * 0.75), (x + w * 0.02, base - h * 0.62)], GLOW)

    def wall(self, left, right, base, h, color=INK):
        self.fill([(left, base), (left, base - h), (right, base - h), (right, base)], color)
        x = left
        while x < right - 2:
            self.fill([(x, base - h + 1), (x, base - h - 4), (x + 4, base - h - 4), (x + 4, base - h + 1)], color)
            x += 7.5
        for i in range(int(h / 5.5)):
            yy = base - 3 - i * 5.5
            x = left + 3 + (i % 2) * 5
            while x < right - 8:
                self.line([(x, yy), (x + 5, yy)], 0.5, MID)
                x += 13

    def gate(self, x, base, w, h, back=GLOW):
        self.fill([(x - w / 2, base)] + [(x - w / 2 * math.cos(a), base - h * 0.55 - h * 0.45 * math.sin(a)) for a in (i * math.pi / 14 for i in range(15))] + [(x + w / 2, base)], back)
        for i in range(1, 5):
            xx = x - w / 2 + w * i / 5
            self.line([(xx, base), (xx, base - h * 0.86)], 0.8)
        for k in (0.3, 0.6):
            self.line([(x - w / 2, base - h * k), (x + w / 2, base - h * k)], 0.8)

    def fire(self, x, y, h, smoke=False):
        self.blob([(x, y - h), (x + h * 0.2, y - h * 0.5), (x + h * 0.36, y - h * 0.25), (x + h * 0.22, y), (x - h * 0.22, y), (x - h * 0.36, y - h * 0.3), (x - h * 0.14, y - h * 0.52)], RED)
        self.blob([(x + h * 0.02, y - h * 0.55), (x + h * 0.15, y - h * 0.2), (x, y - h * 0.02), (x - h * 0.15, y - h * 0.2)], GLOW)
        if smoke:
            self.limb([(x, y - h), (x + h * 0.4, y - h * 1.6), (x + h * 0.1, y - h * 2.2), (x + h * 0.7, y - h * 3)], h * 0.16, h * 0.5, WASH)

    def coin(self, x, y, r):
        self.dot(x, y, r, INK, r * 0.62)
        self.dot(x, y - r * 0.2, r * 0.9, GLOW, r * 0.52)
        self.line([(x - r * 0.35, y - r * 0.2), (x + r * 0.35, y - r * 0.2)], r * 0.16, MID)

    def done(self):
        # Рамка из двух линий, как у клише.
        for inset, w in ((0, 2.0), (3.2, 0.8)):
            self.draw.rectangle((inset * S, inset * S, (WIDTH - inset) * S - 1, (HEIGHT - inset) * S - 1), outline=INK, width=round(w * S))
        return self.im.resize((WIDTH, HEIGHT), Image.LANCZOS)


# ---------- Рисунки ----------

def quarrel():
    p = Plate()
    p.hills(4, 84, 46)
    p.birds([(40, 22, 5), (55, 16, 4), (214, 25, 5)])
    # Трещина между двоими.
    p.fill([(122, 12), (139, 12), (128, 37), (141, 37), (113, 80), (122, 47), (110, 47)], RED)
    p.line([(122, 12), (110, 47), (122, 47), (113, 80)], 0.9)
    p.ground(104)
    p.grass(104, 8)
    p.man(76, 106, 74, 1, 0.9, ((0.36, 0.05), (-0.2, -0.26)), 0.1, "plume", lean=0.05)
    p.line([(103, 47), (108, 46)], 1.8)
    p.man(182, 106, 70, -1, 0.8, ((0.33, 0.2), (0.3, -0.12)), 0.0, "horns", lean=0.06)
    p.line([(159, 39), (156, 33)], 2.2)
    # Предмет спора: моб лапами кверху.
    p.blob([(108, 104), (113, 98), (125, 96), (138, 98), (145, 103), (138, 108), (116, 108)], INK)
    p.dot(148, 102, 5)
    p.fill([(149, 98), (153, 92), (153, 100)])
    for x, k in ((116, -2), (122, 1), (131, -1), (137, 3)):
        p.limb([(x, 99), (x + k, 88)], 3, 1.8)
    p.line([(147, 101), (150, 104)], 0.8, LIGHT)
    p.line([(150, 101), (147, 104)], 0.8, LIGHT)
    return p.done()


def duel():
    p = Plate(0.5)
    p.sun(128, 52, 27, 36, 78)
    p.hills(11, 92, 26)
    p.ground(106)
    p.grass(106, 21)
    p.man(74, 108, 72, 1, 1.35, ((0.34, 0.06), (0.3, 0.0)), 0.22, "plume", lean=0.12)
    p.man(182, 108, 72, -1, 1.35, ((0.34, 0.06), (0.3, 0.0)), 0.22, "horns", lean=0.12)
    p.sword((105, 53), (150, 18), 4.4)
    p.sword((151, 53), (106, 18), 4.4)
    p.rays(128, 35, 1, 15, 8, RED, 0.5, 22)
    p.dot(128, 35, 3.4, LIGHT)
    return p.done()


def siege():
    p = Plate(0.55, 70)
    p.hills(7, 82, 40)
    p.cloud(44, 26, 40)
    p.cloud(216, 20, 34)
    base = 100
    p.wall(74, 186, base, 34)
    p.tower(128, base, 34, 66, 4)
    p.tower(76, base, 24, 50, 3)
    p.tower(182, base, 24, 50, 3)
    p.tower(104, base, 14, 56, 0, roof=True)
    p.tower(154, base, 14, 56, 0, roof=True)
    p.gate(128, base, 20, 28)
    p.flag(128, 31, 20, 24, 12, mark=True)
    p.flag(76, 47, 13, 13, 7)
    p.flag(182, 47, 13, 13, 7)
    p.fire(166, 64, 12, True)
    # Лестница у стены и тот, кто уже лезет.
    for dx in (0, 7):
        p.line([(38 + dx, 104), (60 + dx, 52)], 1.4)
    for i in range(10):
        p.line([(40 + i * 2.1, 100 - i * 5), (47 + i * 2.1, 100 - i * 5)], 1.0)
    p.man(47, 86, 22, 1, 0.8, ((0.26, 0.22), (0.2, 0.05)), 0, "horns", trim=False)
    p.ground(99, seed=9)
    p.crowd(4, 40, 106, 23, 3)
    p.crowd(196, 252, 106, 23, 8, side=-1)
    # Требушет.
    p.line([(222, 100), (232, 74), (242, 100)], 2)
    p.line([(212, 88), (246, 62)], 2.2)
    p.fill([(207, 86), (216, 86), (215, 96), (208, 96)])
    p.line([(246, 62), (250, 72)], 0.8)
    return p.done()


def fort():
    p = Plate(0.5, 72)
    p.hills(15, 86, 50)
    p.birds([(196, 22, 5), (212, 30, 4), (180, 32, 3)])
    base = 104
    # Частокол.
    for i in range(27):
        x = 52 + i * 6
        top = 70 - 3 * noise(i * 5 + 2)
        p.fill([(x, base), (x, top), (x + 2.7, top - 6), (x + 5.4, top), (x + 5.4, base)])
        p.line([(x + 4.2, base - 2), (x + 4.2, top + 2)], 0.6, MID)
    p.line([(52, 80), (214, 80)], 2, INK)
    p.line([(52, 81), (214, 81)], 0.6, MID)
    # Две вышки.
    for x, k in ((66, 1), (200, -1)):
        for dx in (-9, 9):
            p.line([(x + dx * 1.2, base), (x + dx * 0.8, 46)], 2.6)
        p.line([(x - 10, 90), (x + 9, 66)], 1.4)
        p.line([(x + 10, 90), (x - 9, 66)], 1.4)
        p.fill([(x - 14, 50), (x + 14, 50), (x + 13, 40), (x - 13, 40)])
        for i in range(5):
            p.line([(x - 10 + i * 5, 49), (x - 10 + i * 5, 41)], 0.6, MID)
        p.fill([(x - 17, 28), (x, 15), (x + 17, 28)])
        p.hatch([(x, 17), (x + 14, 27), (x + 1, 27)], 60, 2.6, 0.6, MID)
        for dx in (-11, 11):
            p.line([(x + dx, 40), (x + dx, 28)], 1.4)
        p.man(x, 42, 17, k, 0.4, trim=False)
    p.gate(133, base, 30, 40, WASH)
    p.fill([(114, 66), (152, 66), (150, 58), (133, 50), (116, 58)])
    p.shield(133, 59, 5)
    p.flag(133, 50, 28, 26, 13, mark=True)
    p.fire(106, 66, 9)
    p.fire(160, 66, 9)
    p.ground(106, seed=12)
    p.crowd(6, 44, 114, 25, 14)
    p.man(232, 112, 40, -1, 1.1, ((0.32, 0.25),), 0.12, "plume")
    p.sword((219, 73), (204, 50), 2.6)
    return p.done()


def epic():
    p = Plate(0.95, 92)
    p.rays(128, 50, 20, 150, 30, LIGHT, 0.45, 4)
    p.hills(23, 100, 22, MID, INK)
    # Дракон: крылья, шея, голова, хвост.
    for k in (-1, 1):
        def q(x, y, k=k):
            return 128 + k * x, y
        wing = [q(6, 52), q(20, 30), q(46, 10), q(70, 8), q(112, 22), q(98, 30), q(104, 52), q(84, 44), q(80, 66), q(62, 52), q(52, 72), q(40, 58), q(20, 76)]
        p.fill([*curve([q(6, 52), q(20, 28), q(46, 10), q(70, 8), q(112, 22)]), *curve([q(112, 22), q(100, 34), q(104, 54)]), *curve([q(104, 54), q(88, 47), q(80, 68)]), *curve([q(80, 68), q(66, 56), q(52, 76)]), *curve([q(52, 76), q(38, 62), q(20, 78)])])
        for end in (q(104, 52), q(80, 66), q(52, 74)):
            p.line(curve([q(48, 13), ((q(48, 13)[0] + end[0]) / 2 + k * 5, (13 + end[1]) / 2 - 3), end]), 0.9, MID)
        p.fill([q(46, 12), q(50, 3), q(54, 10)])
        p.hatch([q(60, 14), q(100, 24), q(96, 34), q(66, 34)], 12 * k, 3.4, 0.6, MID)
        del wing
    p.blob([(116, 60), (128, 44), (141, 60), (146, 84), (136, 101), (120, 101), (110, 84)])
    p.limb([(128, 60), (117, 44), (124, 28), (140, 24)], 17, 9)
    p.limb([(142, 92), (176, 100), (206, 92), (226, 100), (238, 88)], 13, 2)
    p.fill([(232, 91), (246, 76), (244, 94)])
    p.fill([(134, 17), (150, 17), (170, 27), (168, 31), (150, 31), (134, 31)])
    p.fill([(144, 32), (165, 36), (163, 39), (142, 37)])
    for x, y in ((134, 18), (140, 17)):
        p.fill([(x, y + 3), (x - 16, y - 9), (x + 7, y - 1)])
    for i in range(6):
        p.fill([(116 - i * 0.6, 34 + i * 7), (107 - i * 0.4, 31 + i * 7), (114 - i * 0.6, 41 + i * 7)])
    p.dot(149, 22.5, 2, RED)
    p.dot(149.6, 22, 0.8, GLOW)
    for i in range(4):
        p.fill([(150 + i * 4.4, 31), (152 + i * 4.4, 35), (154 + i * 4.4, 31)], LIGHT)
    p.hatch([(120, 62), (134, 62), (138, 96), (118, 96)], 0, 4.2, 1.0, MID)
    p.limb([(172, 36), (186, 43), (200, 56)], 5, 15, RED)
    p.limb([(174, 37), (188, 45), (198, 55)], 2, 8, GLOW)
    p.ground(106, seed=31)
    for x, h, k, c in ((36, 30, 1, 0.15), (60, 27, 1, 0.0), (84, 29, 1, 0.12), (206, 28, -1, 0.0), (228, 30, -1, 0.15)):
        p.man(x, 114, h, k, 1.1, ((0.3, 0.22),), c, "plume" if c else "", trim=False)
        p.sword((x + k * h * 0.31, 114 - h * 0.98), (x + k * h * 0.62, 114 - h * 1.6), 1.8, shine=False, guard=2.4)
    return p.done()


def raid():
    p = Plate(0.7, 84)
    p.sun(150, 44, 30, 34, 82)
    p.hills(33, 94, 30, WASH)
    # Рогатый великан с дубиной.
    p.blob([(120, 104), (114, 78), (116, 52), (132, 36), (152, 32), (174, 36), (188, 52), (190, 78), (182, 104), (166, 108), (158, 88), (148, 88), (138, 108)])
    p.blob([(138, 36), (138, 22), (148, 14), (158, 14), (168, 22), (166, 36), (152, 42)])
    for k in (-1, 1):
        p.limb([(152 + k * 11, 22), (152 + k * 25, 20), (152 + k * 31, 6)], 6.5, 1.2)
    p.fill([(143, 26), (150, 29), (149, 25.5)], RED)
    p.fill([(161, 26), (154, 29), (155, 25.5)], RED)
    p.line([(145, 34), (159, 34)], 1.2, MID)
    for x in (147, 156):
        p.fill([(x - 1.2, 34), (x + 0.4, 29.5), (x + 1.8, 34)], LIGHT)
    p.limb([(180, 48), (204, 40), (212, 20)], 17, 11)
    p.limb([(206, 28), (222, 8)], 5, 8)
    p.blob([(212, 20), (212, 6), (228, -4), (244, 2), (240, 16), (224, 24)])
    for x, y in ((214, 10), (226, 1), (239, 6), (232, 18)):
        p.fill([(x - 2.4, y - 2), (x + 2.6, y + 2), (x + (x - 226) * 0.45, y + (y - 10) * 0.55)], MID)
    p.limb([(124, 48), (104, 60), (102, 80)], 16, 11)
    for i in range(3):
        p.limb([(99 + i * 4, 82), (97 + i * 4, 90)], 3, 1.2)
    p.hatch([(130, 50), (176, 50), (178, 80), (132, 80)], 8, 5, 0.9, MID)
    p.line([(120, 82), (186, 82)], 3, MID)
    p.shield(153, 83, 5)
    p.ground(106, seed=41)
    p.man(34, 112, 46, 1, 1.2, ((0.34, 0.12), (0.24, -0.06)), 0.18, "plume", lean=0.06)
    p.sword((50, 71), (76, 50), 3)
    p.man(66, 114, 40, 1, 1.0, ((0.3, 0.02),), 0.0, "horns")
    p.shield(80, 84, 8.5)
    p.man(12, 113, 40, 1, 0.4, ((0.26, 0.3),), 0.1, "hood")
    p.line([(23, 114), (23, 58)], 1.4)
    p.dot(23, 57, 3.4, RED)
    p.ring(23, 57, 5.2, 0.8, GLOW)
    p.man(224, 113, 36, -1, 1.0, ((0.32, 0.1), (0.02, 0.06)), 0.0, "hood")
    p.line(curve([(206, 72), (202, 84), (208, 97)]), 1.5)
    p.line([(206, 72), (216, 84), (208, 97)], 0.5)
    p.line([(218, 84), (194, 78)], 0.9)
    return p.done()


def clan():
    p = Plate(0.5, 80)
    p.rays(128, 46, 10, 170, 32, LIGHT, 0.45, 5)
    p.hills(52, 96, 18)
    # Знамя клана.
    p.line([(128, 112), (128, 8)], 3)
    p.line([(94, 14), (162, 14)], 2.6)
    p.dot(94, 14, 2.6)
    p.dot(162, 14, 2.6)
    p.fill([(128, 2), (132, 9), (128, 14), (124, 9)])
    cloth = [(98, 16), (158, 16), (158, 72), (143, 64), (128, 80), (113, 64), (98, 72)]
    p.fill(cloth, RED)
    p.hatch([(144, 16), (158, 16), (158, 72), (144, 65)], 90, 2.6, 0.7, INK)
    p.line([*cloth, cloth[0]], 1.2)
    p.line([(102, 20), (154, 20), (154, 65), (143, 59), (128, 74), (113, 59), (102, 65), (102, 20)], 0.7, GLOW)
    # Эмблема: лев заменён грифоньим крылом и мечом — просто и читается.
    p.sword((128, 62), (128, 24), 4, LIGHT, False, 7)
    for k in (-1, 1):
        for i in range(4):
            p.limb([(128 + k * 4, 44 + i * 3), (128 + k * (12 + i * -0.5), 38 + i * 3.4), (128 + k * (20 - i * 2.6), 28 + i * 6)], 3.2, 1, LIGHT)
    p.ground(108, seed=51)
    for x, h, k, hat in ((28, 46, 1, "plume"), (56, 50, 1, "horns"), (84, 46, 1, "hood"), (172, 46, -1, "plume"), (200, 50, -1, "horns"), (228, 46, -1, "plume")):
        p.man(x, 114, h, k, 0.8, ((0.22, 0.32),), 0.08 if hat == "plume" else 0, hat)
        if hat != "hood":
            p.sword((x + k * h * 0.22, 114 - h * 1.08), (x + k * h * 0.44, 114 - h * 1.78), 2.6)
        else:
            p.line([(x + h * 0.22, 114), (x + h * 0.24, 114 - h * 1.5)], 1.3)
            p.dot(x + h * 0.24, 114 - h * 1.52, 3, GLOW)
            p.ring(x + h * 0.24, 114 - h * 1.52, 3, 0.8)
    return p.done()


def war():
    p = Plate(0.85, 80)
    p.hills(61, 90, 34)
    p.birds([(118, 20, 5), (132, 28, 4), (144, 16, 4)])
    p.ground(100, seed=61)
    p.crowd(4, 96, 104, 24, 5, color=MID)
    p.crowd(160, 252, 104, 24, 15, color=MID, side=-1)
    p.flag(38, 100, 82, 34, 20, RED, mark=True)
    p.flag(218, 100, 82, 34, 20, INK, -1, mark=True)
    p.crowd(2, 78, 116, 34, 25)
    p.crowd(178, 254, 116, 34, 35, side=-1)
    p.man(100, 114, 54, 1, 1.4, ((0.36, 0.1), (0.24, -0.04)), 0.2, "plume", lean=0.14)
    p.sword((124, 62), (142, 38), 3.6)
    p.man(158, 114, 54, -1, 1.4, ((0.32, 0.02), (0.26, 0.24)), 0.16, "horns", lean=0.14)
    p.shield(138, 76, 9)
    p.sword((139, 53), (118, 34), 3.4)
    p.rays(130, 48, 1, 9, 8, RED, 0.5)
    return p.done()


def enchant():
    p = Plate(0.9, 118)
    p.rays(128, 46, 12, 132, 36, LIGHT, 0.5, 5)
    p.dot(128, 46, 26, GLOW)
    p.ring(128, 46, 26, 0.9, MID)
    p.ring(128, 46, 31, 0.6, MID)
    # Наковальня.
    p.fill([(84, 84), (166, 84), (164, 92), (150, 97), (144, 104), (152, 114), (104, 114), (112, 104), (106, 97), (92, 94)])
    p.fill([(166, 84), (184, 84), (166, 92)])
    p.line([(88, 86.5), (170, 86.5)], 1, MID)
    p.hatch([(114, 96), (142, 96), (138, 112), (118, 112)], 0, 4, 0.8, MID)
    # Меч вниз остриём.
    p.fill([(121, 14), (135, 14), (134, 74), (128, 86), (122, 74)])
    p.fill([(128.6, 16), (133, 16), (132.4, 73), (128.6, 82)], LIGHT)
    p.line([(125, 18), (125, 72)], 0.8, MID)
    p.fill([(106, 9), (150, 9), (152, 14), (128, 17), (104, 14)])
    p.line([(128, 10), (128, -3)], 5)
    p.dot(128, 11.5, 2.8, RED)
    for a, near, far in ((200, 12, 46), (216, 14, 32), (232, 10, 26), (308, 10, 26), (324, 14, 34), (340, 12, 48), (188, 20, 34), (352, 20, 36)):
        c, s = math.cos(math.radians(a)), math.sin(math.radians(a))
        p.limb([(128 + near * c, 83 + near * s), (128 + far * c, 83 + far * s)], 2.6, 0.8, RED)
        p.dot(128 + (far + 4) * c, 83 + (far + 4) * s, 1.1, RED)
    # Свиток и молот.
    p.fill([(22, 82), (66, 76), (70, 106), (26, 112)], LIGHT)
    p.line([(22, 82), (66, 76), (70, 106), (26, 112), (22, 82)], 0.9)
    for i in range(5):
        p.line([(30 + i * 0.6, 87 + i * 4.4), (60 + i * 0.6, 83 + i * 4.4)], 0.9, MID)
    p.limb([(20, 81), (68, 74.5)], 5, 5)
    p.limb([(25, 113), (73, 106.5)], 5, 5)
    p.dot(60, 100, 4, RED)
    p.limb([(196, 114), (222, 70)], 4, 4)
    p.fill([(204, 60), (216, 54), (240, 66), (234, 78), (212, 70)])
    p.line([(214, 58), (236, 69)], 1, MID)
    p.line([(0, 116), (256, 116)], 2)
    p.fill([(0, 116), (256, 116), (256, 128), (0, 128)])
    return p.done()


def record():
    p = Plate(0.8, 120)
    p.rays(128, 50, 14, 150, 40, LIGHT, 0.5, 4)
    # Кубок.
    cup = [(96, 22), (160, 22), (156, 48), (142, 64), (133, 68), (133, 80), (148, 88), (108, 88), (123, 80), (123, 68), (114, 64), (100, 48)]
    for k in (-1, 1):
        p.line(curve([(128 + k * 30, 27), (128 + k * 47, 25), (128 + k * 46, 44), (128 + k * 24, 54)]), 4)
    p.fill(cup)
    p.fill([(92, 18), (164, 18), (162, 24), (94, 24)])
    p.line([(97, 20.5), (159, 20.5)], 0.9, GLOW)
    p.hatch([(136, 26), (155, 26), (150, 48), (138, 60)], 78, 3, 1, MID)
    p.fill([(128, 28), (131.6, 37), (141, 37.4), (133.8, 43.4), (136.4, 52.4), (128, 47), (119.6, 52.4), (122.2, 43.4), (115, 37.4), (124.4, 37)], GLOW)
    p.dot(128, 41, 2.6, RED)
    # Лавр.
    for k in (-1, 1):
        stem = curve([(128 + k * 8, 104), (128 + k * 44, 98), (128 + k * 66, 72), (128 + k * 64, 34), (128 + k * 54, 16)])
        p.line(stem, 1.6)
        for i in range(3, len(stem) - 1, 4):
            (x, y), (xx, yy) = stem[i], stem[i + 1]
            a = math.atan2(yy - y, xx - x)
            for turn in (-0.75, 0.75):
                b = a + turn
                p.blob([(x, y), (x + 8 * math.cos(b - 0.3), y + 8 * math.sin(b - 0.3)), (x + 14 * math.cos(b), y + 14 * math.sin(b)), (x + 8 * math.cos(b + 0.3), y + 8 * math.sin(b + 0.3))])
                p.line([(x + 3 * math.cos(b), y + 3 * math.sin(b)), (x + 10 * math.cos(b), y + 10 * math.sin(b))], 0.7, MID)
    p.fill([(98, 88), (158, 88), (164, 112), (92, 112)])
    p.fill([(84, 112), (172, 112), (172, 128), (84, 128)])
    p.line([(100, 92), (156, 92)], 0.8, MID)
    p.fill([(116, 95), (140, 95), (142, 108), (114, 108)], RED)
    p.line([(120, 101.5), (136, 101.5)], 1.4, GLOW)
    # Ленты.
    for k in (-1, 1):
        p.fill([(128 + k * 6, 102), (128 + k * 36, 110), (128 + k * 52, 124), (128 + k * 38, 121), (128 + k * 32, 126), (128 + k * 22, 114)], RED)
    return p.done()


def seven():
    p = Plate(0.0)
    # Закат — правая половина ночная.
    p.fill([(128, 0), (256, 0), (256, 128), (128, 128)], INK)
    for i, y in enumerate(range(6, 88, 4)):
        p.line([(0, y), (122, y)], 0.9 * (1 - y / 100), WASH)
        p.line([(134, y), (256, y)], 1.1 * (1 - y / 130), (74, 58, 36))
    p.sun(56, 42, 17, 28, 46)
    p.dot(202, 42, 18, LIGHT)
    p.dot(210, 37, 16, INK)
    for i in range(26):
        x, y = 140 + 112 * noise(i * 3 + 1), 8 + 66 * noise(i * 7 + 2)
        if math.hypot(x - 202, y - 42) > 24:
            p.dot(x, y, 0.6 + 0.7 * noise(i), LIGHT)
    # Храм со шпилем между светом и тьмой: каждая половина — силуэтом на своём небе.
    half = [(128, 6), (125.4, 34), (118, 40), (118, 58), (108, 62), (100, 56), (92, 62), (92, 70), (78, 74), (78, 110), (128, 110)]
    p.fill(half, INK)
    p.fill([(256 - x, y) for x, y in half], LIGHT)
    for x, y, h in ((86, 82, 20), (100, 74, 26), (114, 70, 28)):
        for k, color in ((1, GLOW), (-1, INK)):
            xx = 128 - (128 - x) * k
            p.fill([(xx - 3, y + h), (xx - 3, y + 5), (xx, y), (xx + 3, y + 5), (xx + 3, y + h)], color)
    p.fill([(121, 110), (121, 88), (128, 80), (128, 110)], GLOW)
    p.fill([(135, 110), (135, 88), (128, 80), (128, 110)], INK)
    p.dot(128, 50, 5.4, RED)
    p.ring(128, 50, 5.4, 0.9, GLOW)
    p.fill([(0, 110), (128, 110), (128, 128), (0, 128)], INK)
    p.fill([(128, 110), (256, 110), (256, 128), (128, 128)], WASH)
    # Семь печатей в ряд.
    for i in range(7):
        x = 32 + i * 32
        p.dot(x, 118, 7.4, LIGHT if i < 4 else INK)
        p.dot(x, 118, 6.2, RED)
        p.ring(x, 118, 4.4, 0.7, GLOW)
        p.rays(x, 118, 0.4, 4, 3 + i % 3, GLOW, 0.8, i * 25)
    p.fill([(24, 110), (34, 82), (44, 110)], INK)
    p.man(34, 110, 34, 1, 0.3, ((0.26, 0.3),), 0, "hood")
    p.fill([(212, 110), (222, 82), (232, 110)], LIGHT)
    p.man(222, 110, 34, -1, 0.3, ((0.26, 0.3),), 0, "hood", LIGHT, trim=False)
    p.dot(43, 73, 3, GLOW)
    p.dot(213, 73, 3, RED)
    return p.done()


def event():
    p = Plate(0.75, 60)
    # Салют.
    for x, y, r, c in ((52, 26, 19, RED), (204, 22, 17, RED), (92, 14, 11, MID), (164, 16, 11, MID)):
        p.rays(x, y, 3, r, 14, c, 0.42, 6)
        p.dot(x, y, 2, GLOW)
        for i in range(14):
            a = math.radians(6 + 360 * i / 14)
            p.dot(x + (r + 3) * math.cos(a), y + (r + 3) * math.sin(a), 0.8, c)
    # Арена: два яруса арок, светлая, чтобы бегущие читались.
    p.fill([*curve([(6, 62), (60, 51), (128, 47), (196, 51), (250, 62)]), (250, 96), (6, 96)], WASH)
    p.line(curve([(6, 62), (60, 51), (128, 47), (196, 51), (250, 62)]), 2.4)
    for row, (y, h) in enumerate(((61, 13), (79, 16))):
        for i in range(15):
            x = 15 + i * 16.1
            yy = y + 6 * abs((x - 128) / 122) ** 2 * (1 - row * 0.8)
            p.fill([(x - 4.6, yy + h)] + [(x - 4.6 * math.cos(a), yy + 4 - 4.6 * math.sin(a)) for a in (k * math.pi / 8 for k in range(9))] + [(x + 4.6, yy + h)], MID)
            p.fill([(x - 4.6, yy + h)] + [(x - 4.6 * math.cos(a), yy + 4 - 4.6 * math.sin(a)) for a in (k * math.pi / 8 for k in range(5))] + [(x - 1.4, yy + h)], INK)
        p.line([(6, y + h + 2.5), (250, y + h + 2.5)], 1.2, INK if row else MID)
    for x, c, k in ((34, RED, 1), (92, RED, 1), (164, RED, -1), (222, RED, -1)):
        p.flag(x, 56 - 5 * (1 - abs(x - 128) / 128), 19, 15, 8, c, k)
    # Песок, флаг посреди арены и двое, что бегут к нему.
    p.fill([(-2, 96), (258, 96), (258, 130), (-2, 130)], LIGHT)
    for i in range(20):
        x, y = 250 * noise(i * 3 + 71), 100 + 24 * noise(i * 5 + 72)
        p.line([(x, y), (x + 12, y)], 0.7, WASH)
    p.dot(128, 114, 17, MID, 4)
    p.flag(128, 113, 78, 34, 20, mark=True)
    p.man(70, 121, 54, 1, 1.7, ((0.36, 0.06), (-0.28, -0.12)), 0.24, "plume", lean=0.2)
    p.man(190, 121, 54, -1, 1.7, ((0.36, 0.06), (-0.28, -0.12)), 0.24, "horns", lean=0.2)
    return p.done()


def market():
    p = Plate(0.5, 66)
    # Дома города.
    for x, w, h in ((16, 34, 48), (50, 28, 38), (214, 36, 50), (244, 30, 40)):
        p.fill([(x - w / 2, 100), (x - w / 2, 100 - h), (x, 100 - h - 16), (x + w / 2, 100 - h), (x + w / 2, 100)], WASH)
        p.hatch([(x, 100 - h - 16), (x + w / 2, 100 - h), (x + w / 2, 100), (x + 2, 100)], 60, 3.4, 0.9, MID)
        for k in (-0.22, 0.2):
            p.fill([(x + w * k - 2.4, 74), (x + w * k - 2.4, 66), (x + w * k + 2.4, 66), (x + w * k + 2.4, 74)], MID)
    p.fill([(-2, 99), (258, 99), (258, 130), (-2, 130)], MID)
    # Навес в полоску.
    n = 9
    for i in range(n):
        a, b = 62 + i * 14.6, 62 + (i + 1) * 14.6
        c, d = 74 + i * 12, 74 + (i + 1) * 12
        color = RED if i % 2 == 0 else LIGHT
        p.fill([(c, 24), (d, 24), (b, 46), (a, 46)], color)
        p.dot((a + b) / 2, 46, 7.3, color, 5.4)
        p.line([(c, 24), (a, 46)], 0.7)
    p.line([(74, 24), (182, 24)], 2.4)
    for x in (68, 188):
        p.line([(x, 46), (x, 110)], 3)
    # Прилавок.
    p.fill([(58, 86), (198, 86), (196, 110), (60, 110)])
    p.fill([(54, 82), (202, 82), (202, 88), (54, 88)])
    p.line([(56, 84), (200, 84)], 0.8, MID)
    for i in range(9):
        p.line([(70 + i * 15, 91), (70 + i * 15, 109)], 0.7, MID)
    # Весы.
    p.line([(128, 82), (128, 54)], 2)
    p.line([(108, 60), (148, 56)], 1.7)
    p.dot(128, 54, 2.4, RED)
    for x, y in ((108, 60), (148, 56)):
        p.line([(x, y), (x - 7, y + 14)], 0.6)
        p.line([(x, y), (x + 7, y + 14)], 0.6)
        p.fill([(x - 8.5, y + 14), (x + 8.5, y + 14), (x + 4, y + 18), (x - 4, y + 18)])
    p.coin(105, 72.4, 4)
    p.coin(111, 71.4, 4)
    p.fill([(144, 69), (148, 62), (152, 69)], RED)
    # Гном-торговец и товар.
    p.blob([(72, 84), (72, 72), (79, 66), (93, 66), (100, 72), (100, 84)])
    p.dot(86, 60, 6.4, WASH)
    p.fill([(78, 59), (80, 52.5), (92, 52.5), (94, 59)])
    p.line([(76, 59), (96, 59)], 1.6)
    p.blob([(78.6, 62), (79, 72), (86, 82), (93, 72), (93.4, 62), (89, 65), (83, 65)], LIGHT)
    p.line(curve([(80, 65), (81, 73), (86, 81), (91, 73), (92, 65)]), 0.6)
    p.line([(86, 67), (86, 77)], 0.5, MID)
    p.dot(83.4, 61.6, 0.9)
    p.dot(88.6, 61.6, 0.9)
    p.limb([(97, 72), (105, 78), (108, 83)], 6, 4)
    for x, y in ((162, 80), (172, 80), (182, 80), (167, 75), (177, 75), (172, 70)):
        p.dot(x, y, 4.8, INK)
        p.dot(x - 0.6, y - 0.6, 3.6, GLOW if (x + y) % 2 else RED)
    p.ground(108, seed=81)
    # Бочка, мешок монет, покупатель.
    p.blob([(26, 114), (22, 98), (26, 84), (46, 84), (50, 98), (46, 114)])
    for y in (89, 99, 109):
        p.line(curve([(24, y), (36, y + 2), (48, y)]), 1.1, MID)
    p.blob([(216, 116), (208, 106), (214, 94), (222, 90), (232, 94), (238, 106), (230, 116)])
    p.line([(217, 92), (229, 92)], 2, RED)
    for x, y in ((206, 116), (198, 118), (240, 117), (212, 119), (204, 112)):
        p.coin(x, y, 4)
    return p.done()


def first():
    p = Plate(0.35, 60)
    # Рассвет над долиной.
    p.rays(150, 66, 22, 190, 44, LIGHT, 0.5, 0)
    p.dot(150, 66, 24, GLOW)
    p.ring(150, 66, 24, 1.0, MID)
    p.ring(150, 66, 28, 0.6, MID)
    p.cloud(66, 24, 46)
    p.cloud(222, 28, 40)
    p.birds([(108, 30, 6), (122, 22, 5), (196, 40, 4), (96, 40, 4)])
    p.hills(91, 78, 34)
    p.fill([(-2, 74), (90, 72), (170, 74), (258, 70), (258, 130), (-2, 130)], MID)
    # Замок вдали и дорога к нему.
    for x, w, h in ((192, 7, 20), (204, 9, 28), (216, 7, 20)):
        p.tower(x, 76, w, h, 0, roof=True, window=False)
    p.fill([(190, 76), (190, 64), (218, 64), (218, 76)])
    road = curve([(204, 76), (186, 82), (200, 90), (160, 98), (150, 112), (112, 130)])
    edge = curve([(207, 76), (196, 82), (216, 90), (186, 99), (188, 113), (178, 130)])
    p.fill(road + edge[::-1], LIGHT)
    p.line(road, 0.7)
    p.line(edge, 0.7)
    for i in range(20):
        x, y = 110 + 146 * noise(i * 3 + 91), 80 + 44 * noise(i * 5 + 92)
        p.line([(x, y), (x + 9, y)], 0.7, INK)
    # Утёс и путник с посохом.
    p.fill([(-2, 130), (-2, 86), (22, 90), (60, 88), (92, 93), (98, 99), (88, 108), (94, 116), (84, 130)])
    p.hatch([(60, 90), (92, 94), (96, 99), (86, 108), (92, 116), (84, 128), (66, 128)], 74, 4, 0.9, MID)
    p.grass(90, 93, 12)
    p.man(56, 90, 58, 1, 0.7, ((0.24, 0.1),), 0.26, "", lean=0.0)
    p.line([(71, 92), (69, 30)], 1.8)
    p.dot(69, 30, 2.6, RED)
    p.blob([(40, 62), (37, 50), (42, 42), (50, 44), (51, 60)])
    p.line([(38, 52), (50, 52)], 1, MID)
    p.sword((44, 68), (32, 88), 2.4, shine=False, guard=3)
    # Дерево на краю.
    p.limb([(16, 92), (14, 70), (20, 52), (16, 34)], 7, 2.4)
    p.limb([(15, 66), (4, 54)], 3, 1.4)
    p.limb([(18, 56), (30, 46)], 3, 1.4)
    for x, y, r in ((10, 26, 13), (26, 24, 12), (18, 14, 12), (2, 42, 9), (34, 40, 7)):
        p.dot(x, y, r, INK, r * 0.72)
        p.hatch([(x - r * 0.6, y - r * 0.4), (x + r * 0.7, y - r * 0.4), (x + r * 0.5, y + r * 0.3), (x - r * 0.4, y + r * 0.3)], 18, 3, 0.7, MID)
    return p.done()


def wanted():
    p = Plate(0.0)
    # Доска.
    p.fill([(0, 0), (256, 0), (256, 128), (0, 128)], MID)
    for i in range(6):
        y = i * 22
        p.line([(0, y), (256, y)], 1.6)
        for k in range(5):
            x = 256 * noise(i * 9 + k)
            p.line(curve([(x, y + 6 + k * 3), (x + 20, y + 5 + k * 3), (x + 46, y + 7 + k * 3)]), 0.6, INK)
    # Лист.
    sheet = [(76, 8), (181, 5), (184, 118), (172, 121), (120, 119), (74, 122), (77, 60)]
    p.fill([(x + 4, y + 4) for x, y in sheet], INK)
    p.fill(sheet, LIGHT)
    p.line([*sheet, sheet[0]], 0.8)
    for x, y in ((82, 13), (176, 11)):
        p.dot(x, y, 2.6)
        p.dot(x - 0.6, y - 0.6, 0.9, GLOW)
    p.line([(92, 15), (166, 13)], 4.2)
    p.line([(100, 22), (158, 21)], 1)
    # Лицо под капюшоном.
    p.fill([(94, 28), (166, 28), (166, 88), (94, 88)], WASH)
    p.hatch([(94, 28), (166, 28), (166, 88), (94, 88)], 45, 3.4, 0.7, MID)
    p.blob([(98, 88), (102, 70), (108, 52), (116, 38), (130, 31), (144, 38), (152, 52), (158, 70), (162, 88), (130, 90)])
    p.blob([(116, 60), (120, 46), (130, 41), (140, 46), (144, 60), (138, 74), (130, 78), (122, 74)], (74, 56, 34))
    p.fill([(119, 56), (128, 59), (127, 62), (120, 60)], RED)
    p.fill([(141, 56), (132, 59), (133, 62), (140, 60)], RED)
    p.fill([(118, 66), (142, 66), (138, 78), (130, 82), (122, 78)])
    p.line([(94, 28), (166, 28), (166, 88), (94, 88), (94, 28)], 1.4)
    for i, w in enumerate((60, 48)):
        p.line([(130 - w / 2, 96 + i * 7), (130 + w / 2, 96 + i * 7)], 1.8)
    for x in (112, 130, 148):
        p.coin(x, 113, 4.6)
    # Кинжал в доске и фонарь.
    p.sword((206, 28), (178, 74), 6, guard=9)
    p.dot(206, 28, 4.2, RED)
    p.rays(38, 58, 10, 36, 16, WASH, 0.5)
    p.line([(38, 0), (38, 30)], 1.6)
    p.ring(38, 33, 4, 1.4)
    p.fill([(26, 46), (32, 36), (44, 36), (50, 46)])
    p.fill([(28, 46), (48, 46), (46, 76), (30, 76)], GLOW)
    p.fire(38, 74, 20)
    for x, xx in ((28, 30), (38, 38), (48, 46)):
        p.line([(x, 46), (xx, 76)], 1.6)
    p.fill([(26, 76), (50, 76), (48, 83), (28, 83)])
    # След когтей.
    for i in range(3):
        p.limb([(214 + i * 9, 84), (209 + i * 9, 100), (201 + i * 9, 116)], 3.4, 0.8)
    return p.done()


def road():
    p = Plate(0.95, 88)
    p.dot(186, 38, 21, LIGHT)
    p.ring(186, 38, 21, 0.9, MID)
    p.ring(186, 38, 25, 0.5, MID)
    for x, y, r in ((180, 32, 4), (193, 44, 5), (178, 47, 2.6), (196, 30, 2)):
        p.dot(x, y, r, PAPER)
    p.birds([(150, 24, 5), (138, 32, 4)])
    p.hills(105, 88, 36)
    p.fill([(-2, 86), (60, 82), (130, 86), (200, 82), (258, 86), (258, 130), (-2, 130)])
    left = curve([(178, 84), (160, 88), (166, 94), (120, 102), (96, 112), (78, 132)])
    right = curve([(182, 84), (172, 88), (188, 95), (164, 104), (166, 114), (182, 132)])
    p.fill(left + right[::-1], PAPER)
    for i in range(14):
        x, y = 100 + 60 * noise(i * 3 + 5), 100 + 26 * noise(i * 5 + 6)
        p.line([(x, y), (x + 6, y)], 0.6, MID)
    # Путник уходит, за ним следы.
    p.man(140, 112, 50, 1, 0.8, ((0.2, -0.1),), 0.2, "hat")
    p.line([(151, 113), (157, 66)], 1.6)
    p.line([(128, 84), (112, 62)], 1.6)
    p.blob([(104, 66), (100, 56), (108, 49), (117, 54), (117, 64), (111, 69)], RED)
    p.line([(104, 58), (116, 60)], 0.8)
    # Указатель.
    p.line([(48, 118), (50, 34)], 4.6)
    p.fill([(28, 40), (74, 37), (84, 45), (75, 54), (28, 54)])
    p.line([(35, 44.6), (68, 42.6)], 1.2, WASH)
    p.line([(35, 49.4), (60, 48.4)], 1.2, WASH)
    p.fill([(70, 60), (30, 60), (20, 67), (30, 75), (71, 73)])
    p.line([(34, 65), (63, 64.6)], 1.2, WASH)
    p.line([(34, 69.6), (56, 69)], 1.2, WASH)
    p.blob([(44, 34), (43, 27), (50, 22), (57, 27), (55, 34)])
    p.fill([(55, 26), (62, 28.4), (55, 30)], RED)
    p.dot(52.6, 26.6, 0.9, GLOW)
    # Голое дерево справа.
    p.limb([(232, 122), (230, 92), (236, 64), (228, 40)], 9, 2.6)
    for a, b, c in (((232, 78), (218, 66), (208, 66)), ((235, 66), (248, 52), (250, 38)), ((231, 52), (218, 42), (214, 30)), ((229, 42), (234, 28), (230, 16))):
        p.limb([a, b, c], 3.4, 0.9)
    p.grass(122, 107, 20, MID)
    return p.done()


ARTS = {f.__name__: f for f in (quarrel, duel, siege, fort, epic, raid, clan, war, enchant, record, seven, event, market, first, wanted, road)}


# ---------- DXT1 ----------

def pack(color):
    return (round(color[0] * 31 / 255) << 11) | (round(color[1] * 63 / 255) << 5) | round(color[2] * 31 / 255)


def unpack(value):
    return (value >> 11) * 255 / 31, ((value >> 5) & 63) * 255 / 63, (value & 31) * 255 / 31


def block(pixels):
    """Блок 4×4: крайние краски — по самому длинному направлению, затем одна подгонка."""
    mean = [sum(c[i] for c in pixels) / 16 for i in range(3)]
    axis = max(pixels, key=lambda c: sum((c[i] - mean[i]) ** 2 for i in range(3)))
    axis = [axis[i] - mean[i] for i in range(3)]
    size = sum(a * a for a in axis) or 1
    spots = [sum((c[i] - mean[i]) * axis[i] for i in range(3)) / size for c in pixels]
    low, high = min(spots), max(spots)
    best = None
    for trim in (0.0, 0.06):
        a = pack([max(0, min(255, mean[i] + axis[i] * (high - (high - low) * trim))) for i in range(3)])
        b = pack([max(0, min(255, mean[i] + axis[i] * (low + (high - low) * trim))) for i in range(3)])
        if a < b:
            a, b = b, a
        first, last = unpack(a), unpack(b)
        # Равные краски — трёхцветный блок с дырой: там берём только первую.
        table = [first] if a == b else [first, last, [(2 * first[i] + last[i]) / 3 for i in range(3)], [(first[i] + 2 * last[i]) / 3 for i in range(3)]]
        error, bits = 0, 0
        for n, c in enumerate(pixels):
            far = [(c[0] - t[0]) ** 2 + (c[1] - t[1]) ** 2 + (c[2] - t[2]) ** 2 for t in table]
            pick = far.index(min(far))
            error += far[pick]
            bits |= pick << (2 * n)
        if best is None or error < best[0]:
            best = error, struct.pack("<HHI", a, b, bits)
    return best[1]


def dds(image):
    width, height = image.size
    px = image.load()
    head = struct.pack("<4sIIIIIII44xII4s20xI16x", b"DDS ", 124, 0xA1007, height, width, width * height // 2, 0, 0, 32, 4, b"DXT1", 4096)
    return head + b"".join(block([px[x + i, y + j] for j in range(4) for i in range(4)]) for y in range(0, height, 4) for x in range(0, width, 4))


# ---------- Номера и файлы ----------

def numbers(old, fresh, last):
    """old — имя → [(номер, сумма)], fresh — имя → [сумма]. Полоса не изменилась — номер прежний, иначе следующий после last: занятый раньше номер второй раз не выдаём."""
    out = {}
    for name, sums in fresh.items():
        kept = old.get(name, [])
        out[name] = []
        for i, digest in enumerate(sums):
            if i < len(kept) and kept[i][1] == digest:
                out[name].append(kept[i][0])
            else:
                last += 1
                out[name].append(last)
    return out


def read_index():
    old, last = {}, FIRST
    if (OUT / "index.txt").is_file():
        for line in (OUT / "index.txt").read_text(encoding="utf-8").splitlines():
            if line.startswith("# last "):
                last = int(line.split()[2])
            elif line and not line.startswith("#"):
                name, number, _, _, digest = line.split()
                old.setdefault(name, []).append((int(number), digest))
    return old, last


def main():
    pictures = {name: draw() for name, draw in ARTS.items()}
    strips = {name: [dds(im.crop((0, y, WIDTH, y + STRIP))) for y in range(0, HEIGHT, STRIP)] for name, im in pictures.items()}
    old, last = read_index()
    sums = {name: [hashlib.sha256(d).hexdigest()[:16] for d in parts] for name, parts in strips.items()}
    ids = numbers(old, sums, last)
    OUT.mkdir(parents=True, exist_ok=True)
    keep = {n for row in ids.values() for n in row}
    for file in OUT.glob("*.dds"):
        if int(file.stem) not in keep:
            file.unlink()
    rows = [f"# Рисунки доски Alt+B, пишет tools/board_art.py: имя, номер картинки, ширина, высота, сумма. Полосы одного имени идут сверху вниз.", f"# last {max(last, *keep)}"]
    for name, parts in strips.items():
        for number, digest, data in zip(ids[name], sums[name], parts):
            (OUT / f"{number}.dds").write_bytes(data)
            rows.append(f"{name} {number} {WIDTH} {STRIP} {digest}")
    (OUT / "index.txt").write_bytes(("\n".join(rows) + "\n").encode("utf-8"))
    print(f"{len(pictures)} рисунков, {sum(map(len, strips.values()))} полос по {len(next(iter(strips.values()))[0])} байт")
    if "--sheet" in sys.argv:
        sheet(ids, Path(sys.argv[sys.argv.index("--sheet") + 1]))


def sheet(ids, target):
    """Общий лист: рисунки читаются обратно из DDS, то есть такими, какими придут клиенту."""
    cols, gap = 3, 22
    rows = -(-len(ids) // cols)
    page = Image.new("RGB", (cols * (WIDTH * 2 + gap) + gap, rows * (HEIGHT * 2 + gap + 14) + gap), PAPER)
    d = ImageDraw.Draw(page)
    for i, (name, parts) in enumerate(ids.items()):
        whole = Image.new("RGB", (WIDTH, HEIGHT))
        for k, number in enumerate(parts):
            whole.paste(Image.open(OUT / f"{number}.dds").convert("RGB"), (0, k * STRIP))
        x, y = gap + (i % cols) * (WIDTH * 2 + gap), gap + (i // cols) * (HEIGHT * 2 + gap + 14)
        page.paste(whole.resize((WIDTH * 2, HEIGHT * 2), Image.LANCZOS), (x, y))
        d.text((x, y + HEIGHT * 2 + 3), name, fill=INK)
    target.parent.mkdir(parents=True, exist_ok=True)
    page.save(target)


if __name__ == "__main__":
    main()
