# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Доска Alt+B глазами клиента High Five: раскладка страницы и то, чего клиент не умеет (docs/BOARD.md, «Чего клиент не умеет»).

Размеры сняты со скриншотов автора 2026-12-26. Это прикидка, а не клиент: она ловит известные беды и считает высоту, красоту смотрят в игре.
``ops`` — что и где нарисовано: по ним data/agents/board/draw.py делает картинку."""
import re
from html.parser import HTMLParser

PAGE = 455
LINE, BR1, BR, HS12, HS15 = 15, 20, 28, 21, 26
LETTER, LETTER12, LETTER15 = 6.0, 8.6, 10.5
VOID = {"br", "br1", "img", "button", "edit"}
# Картинки кнопок, у которых в клиенте есть и «_Over», и «_Down» (имена из L2UI_CT1.utx). Нет «_Over» — под мышью кнопка чёрная. У Button_DF_Down пара есть, но это стрелка прокрутки.
WHOLE = {"button_df", "button_df_calculator", "button_df_calculator_long", "button_df_left", "button_df_right", "button_df_up", "button_df_input", "button_df_small", "button_df_large",
         "itemwindow_df_frame", "listctrl_df_title", "olympiadwnd_df_apply", "olympiadwnd_df_back", "olympiadwnd_df_buyequip", "olympiadwnd_df_buyetc", "olympiadwnd_df_heroconfirm", "olympiadwnd_df_info",
         "olympiadwnd_df_reward", "olympiadwnd_df_watch"}


class Node:
    def __init__(self, tag, attrs=(), text=""):
        self.tag, self.attrs, self.text, self.kids = tag, {k: v or "" for k, v in attrs}, text, []

    def num(self, name, default=0):
        m = re.match(r"\d+", self.attrs.get(name, ""))
        return int(m[0]) if m else default


class Tree(HTMLParser):
    def __init__(self, html):
        super().__init__(convert_charrefs=True)
        self.root = Node("root")
        self.stack = [self.root]
        self.feed(html.replace("&nbsp;", "\u00a0"))

    def handle_starttag(self, tag, attrs):
        node = Node(tag, attrs)
        self.stack[-1].kids.append(node)
        if tag not in VOID:
            self.stack.append(node)

    def handle_endtag(self, tag):
        for i in range(len(self.stack) - 1, 0, -1):
            if self.stack[i].tag == tag:
                del self.stack[i:]
                return

    def handle_data(self, data):
        if data.strip(" \n\t") or data == " ":
            self.stack[-1].kids.append(Node("text", text=data))


class Page:
    def __init__(self, html):
        self.html, self.ops, self.problems = html, [], []
        self.lint()
        self.body = next((n for n in walk(Tree(html).root) if n.tag == "body"), Node("body"))
        self.height = self.flow(self.body, 0, 0, 770, "left", {})

    def bad(self, what, near=""):
        self.problems.append(what + (f": {near[:90]}" if near else ""))

    def lint(self):
        for m in re.finditer(r"<td[^>]*height=\d+[^>]*></td>", self.html):
            self.bad("пустая ячейка с высотой схлопнется", m[0])
        for m in re.finditer(r"<a [^>]*><font[^>]*>[^<]*", self.html):
            self.bad("цвет внутри ссылки: ляжет поверх текста", m[0])
        for m in re.finditer(r"<button [^>]*>", self.html):
            for side in ("fore", "back"):
                name = (re.search(side + r'="?([^" >]+)', m[0]) or [0, ""])[1].split(".")[-1].lower()
                full = name if side == "fore" else name.removesuffix("_down")
                if name and full not in WHOLE:
                    self.bad(f"у картинки кнопки нет пары «_Over» ({side}={name})", m[0])
        for m in re.finditer(r"color=\"?([0-9A-Fa-f]{6})", self.html):
            r, g, b = (int(m[1][i:i + 2], 16) for i in (0, 2, 4))
            if m.string[m.start() - 2:m.start()] != "bg" and r * .3 + g * .6 + b * .1 < 90:
                self.bad(f"тёмный текст {m[1]}: у букв чёрная тень, на экране не прочесть")

    # ---------- Раскладка ----------

    def table(self, node, x, y, room):
        pad, gap = node.num("cellpadding"), node.num("cellspacing")
        width = min(node.num("width", 0) or 0, 2000)
        rows = [n for n in node.kids if n.tag == "tr"]
        if not width:
            width = max((sum(c.num("width", c.num("fixwidth", 0)) or self.natural(c) + 2 * pad for c in r.kids if c.tag == "td") for r in rows), default=room)
        top, mark = y, len(self.ops)
        for row in rows:
            cells = [c for c in row.kids if c.tag == "td"]
            said = [c.num("fixwidth", c.num("width", 0)) for c in cells]
            rest = max(0, width - sum(said)) // max(1, said.count(0)) if 0 in said else 0
            left, high = x, 0
            boxes = []
            if len(cells) > 1:
                for c in cells:
                    if "fixwidth" not in c.attrs and any(n.tag == "text" and n.text.strip() for n in shallow(c)):
                        self.bad("столбец с текстом без fixwidth: клиент сожмёт его", c.attrs.get("width", "?") + " " + words(c)[:50])
            for c, w in zip(cells, (s or rest for s in said)):
                at = len(self.ops)
                h = self.flow(c, left + pad, y + pad, w - 2 * pad, c.attrs.get("align", "left"), {}) + 2 * pad if c.kids else 0
                boxes.append((c, at, len(self.ops), h, left, w))
                high, left = max(high, h, c.num("height") if c.kids else 0), left + w + gap
            for c, a, b, h, cx, cw in boxes:
                if c.attrs.get("valign", "middle") != "top" and high > h:
                    for i in range(a, b):
                        self.ops[i][2] += (high - h) // 2
                if c.attrs.get("bgcolor"):
                    self.ops.insert(mark, ["fill", cx, y, cw, high, c.attrs["bgcolor"]])
                elif c.attrs.get("background"):
                    self.ops.insert(mark, ["pic", cx, y, cw, high, c.attrs["background"]])
            y += high + gap
        high = max(y - top, node.num("height"))
        for name, kind in (("bgcolor", "fill"), ("background", "pic")):
            if node.attrs.get(name):
                self.ops.insert(mark, [kind, x, top, width, high, node.attrs[name]])
        return width, high

    def natural(self, cell):
        return max([n.num("width") for n in walk(cell) if n.tag in ("img", "button", "table", "edit")] + [int(len(words(cell)) * LETTER)], default=0)

    def flow(self, node, x, y, room, align, style):
        top, state = y, {"x": 0, "high": 0, "from": len(self.ops), "line": False}

        def end(least=0):
            nonlocal y
            shift = {"center": (room - state["x"]) // 2, "right": room - state["x"]}.get(align, 0)
            for op in self.ops[state["from"]:]:
                op[1] += max(0, shift)
            y += max(state["high"], least)
            state.update(x=0, high=0, line=False)
            state["from"] = len(self.ops)

        def put(kind, w, h, *rest):
            if state["x"] and state["x"] + w > room:
                end()
            self.ops.append([kind, x + state["x"], y, w, h, *rest])
            state.update(x=state["x"] + w, high=max(state["high"], h), line=True)

        def go(kids, style):
            nonlocal y
            for n in kids:
                if n.tag == "text":
                    name = style.get("name", "")
                    high, letter = {"hs12": (HS12, LETTER12), "hs15": (HS15, LETTER15)}.get(name, (LINE, LETTER))
                    for word in re.findall(r"[^ ]+ ?| ", re.sub(r"[ \n\t]+", " ", n.text)):
                        if word == " " and not state["x"]:
                            continue
                        put("text", int(len(word) * letter), high, word, style.get("color", "FFFFFF"), name, "a" in style)
                elif n.tag == "table":
                    if state["line"]:
                        end()
                    at = len(self.ops)
                    w, h = self.table(n, x, y, room)
                    if w > room + 1:
                        self.bad(f"таблица {w} шире места {room}", words(n)[:50])
                    shift = {"center": (room - w) // 2, "right": room - w}.get(align, 0)
                    for op in self.ops[at:]:
                        op[1] += max(0, shift)
                    y += h
                    state["from"] = len(self.ops)
                elif n.tag in ("br1", "br"):
                    end(BR1 if n.tag == "br1" else BR)
                elif n.tag == "img":
                    put("blank" if "blank" in n.attrs.get("src", "").lower() else "img", n.num("width", 32), n.num("height", 32), n.attrs.get("src", ""))
                elif n.tag == "button":
                    put("button", n.num("width", 80), n.num("height", 25), n.attrs.get("value", ""), n.attrs.get("fore", ""))
                elif n.tag == "edit":
                    put("edit", n.num("width", 100), n.num("height", 15) + 4, "")
                else:
                    go(n.kids, {**style, **({"color": n.attrs["color"]} if n.attrs.get("color") else {}), **({"name": n.attrs["name"]} if n.tag == "font" and n.attrs.get("name") else {}),
                                **({"a": 1} if n.tag == "a" else {}), **({"color": "6699FF"} if n.tag == "a" and "color" not in style else {})})
        go(node.kids, style)
        if state["line"]:
            end()
        return y - top


def shallow(cell):
    for n in cell.kids:
        if n.tag != "table":
            yield n
            yield from shallow(n)


def walk(node):
    yield node
    for n in node.kids:
        yield from walk(n)


def words(node):
    return "".join(n.text for n in walk(node) if n.tag == "text").strip()


def check(html, tall=False):
    """Беды страницы; пустой список — можно показывать. {@code tall} — страница с прокруткой."""
    page = Page(html)
    return page.problems + ([f"высота {page.height} больше окна"] if not tall and "noscrollbar" in html and page.height > PAGE + 60 else [])
