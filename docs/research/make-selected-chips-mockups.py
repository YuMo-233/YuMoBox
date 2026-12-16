# -*- coding: utf-8 -*-
"""标签抽屉「已选标签」条视觉稿生成脚本（Item 344 分线 C）。

只产图 + 规格素材，不改产品代码。输出 360x800dp @3x 的 PNG。
配色对齐 ui/theme/Color.kt 的「薰衣草梦」浅色：主色 #9B59B6、
选中容器淡紫、Material 3 圆角。用法：python make-selected-chips-mockups.py
"""
import os
from PIL import Image, ImageDraw, ImageFont

S = 3
def dp(v):
    return int(round(v * S))

BG = "#FAF5FF"; SURFACE = "#FFFFFF"; STROKE = "#C3B1E1"; TEXT = "#2D3436"
AUX = "#636E72"; ACCENT = "#9B59B6"; CHIPBG = "#EFE7F9"; DIV = "#EDE8F6"
TINT = "#F5EDFB"; CORAL = "#E4572E"; SECONDARY = "#F5B7B1"; SOFTBG = "#F3EAFB"
PANEL_LINE = "#E6DCF2"

FONT_REG = "C:/Windows/Fonts/msyh.ttc"
FONT_BOLD = "C:/Windows/Fonts/msyhbd.ttc"

def F(size, bold=False):
    return ImageFont.truetype(FONT_BOLD if bold else FONT_REG, size, index=0)

PHONE_W = dp(360)
PHONE_H = dp(800)
STATUS_H = dp(30)

def rr(d, x0, y0, x1, y1, r, fill=None, outline=None, width=1):
    d.rounded_rectangle([x0, y0, x1, y1], radius=r, fill=fill, outline=outline, width=width)

def tx(d, x, y, s, size, fill=TEXT, bold=False, anchor="la"):
    d.text((x, y), s, font=F(size, bold), fill=fill, anchor=anchor)

def tw(d, s, size, bold=False):
    return d.textlength(s, font=F(size, bold))

def xmark(d, cx, cy, s, color, w=None):
    w = w or dp(1.6)
    d.line([cx - s, cy - s, cx + s, cy + s], fill=color, width=w)
    d.line([cx - s, cy + s, cx + s, cy - s], fill=color, width=w)

SCHEMES = {
    "A": dict(label="方案 A", title="沿用 InputChip · 推荐", bar_h=48, chip_h=32,
              chip_r=8, chip_bg=CHIPBG, chip_text=TEXT, chip_x=AUX, chip_border=None,
              gap=8, txt=14, close=18),
    "B": dict(label="方案 B", title="主色胶囊 chip", bar_h=40, chip_h=30,
              chip_r=15, chip_bg=SOFTBG, chip_text=ACCENT, chip_x=ACCENT,
              chip_border=(STROKE, 1), gap=8, txt=14, close=18),
    "C": dict(label="方案 C", title="描边方块 chip", bar_h=44, chip_h=34,
              chip_r=10, chip_bg=CHIPBG, chip_text=ACCENT, chip_x=AUX,
              chip_border=(STROKE, 1), gap=8, txt=14, close=18),
}

STATES = [
    dict(key="1-none", title="状态 1 · 0 个已选",
         proves="条完全消失，抽屉原样，不占位",
         bar=False, chips=[], bg="home"),
    dict(key="2-one", title="状态 2 · 选中 1 个",
         proves="单个 chip：文字、关闭 ×、圆角、颜色",
         bar=True, chips=[("风景", False)], bg="home"),
    dict(key="3-four", title="状态 3 · 选中 4 个",
         proves="单行横滑，右边露出半个 chip 暗示可滑；标注条高与 chip 高",
         bar=True, chips=[("风景", False), ("旅行", False), ("人像", False),
                          ("2024", False), ("会议", False)], bg="home", half=True),
    dict(key="4-excluded", title="状态 4 · 含排除项",
         proves="排除项用 删除线 + 文字灰 + × 红 三重区分",
         bar=True, chips=[("风景", False), ("旅行", False), ("会议", True)],
         bg="home"),
    dict(key="5-virtual", title="状态 5 · 虚拟相册抽屉",
         proves="同一套样式在标签虚拟相册页抽屉里一致",
         bar=True, chips=[("风景", False), ("旅行", False), ("人像", False),
                          ("2024", False), ("会议", False)], bg="virtual"),
]


def draw_bg(d, kind):
    if kind == "home":
        tx(d, dp(20), dp(46), "主页", dp(20), TEXT, True, "lm")
        tiles = ["#E9DEF7", "#F5E2E8", "#E3EEF7", "#EFF3E2"]
        x0 = dp(16); y0 = dp(96); cw = dp(150); ch = dp(110)
        gx = dp(8); gy = dp(8)
        for i in range(2):
            for j in range(3):
                x = x0 + i * (cw + gx); y = y0 + j * (ch + gy)
                rr(d, x, y, x + cw, y + ch, dp(10), fill=tiles[(i + j) % 4])
                rr(d, x + dp(14), y + dp(14), x + cw - dp(14), y + ch - dp(14),
                   dp(6), fill="#FFFFFF")
    else:
        tx(d, dp(20), dp(46), "标签虚拟相册", dp(20), TEXT, True, "lm")
        x0 = dp(16); y0 = dp(96); cw = dp(156); ch = dp(118)
        gx = dp(8); gy = dp(8)
        for i in range(2):
            for j in range(3):
                x = x0 + i * (cw + gx); y = y0 + j * (ch + gy)
                rr(d, x, y, x + cw, y + ch, dp(10), fill="#EFE7F9")
                rr(d, x + dp(14), y + dp(14), x + cw - dp(14), y + ch - dp(14),
                   dp(6), fill="#D9C8F0")


def draw_chip(d, x, y, name, sc, excl=False):
    pad = dp(12); close = dp(sc["close"]); gap = dp(8)
    w = pad + tw(d, name, dp(sc["txt"])) + gap + close + dp(10)
    h = dp(sc["chip_h"])
    rr(d, x, y, x + w, y + h, dp(sc["chip_r"]), fill=sc["chip_bg"],
       outline=(sc["chip_border"][0] if sc["chip_border"] else None),
       width=(dp(sc["chip_border"][1]) if sc["chip_border"] else 1))
    tx(d, x + pad, y + h // 2, name, dp(sc["txt"]),
       (AUX if excl else sc["chip_text"]), excl, "lm")
    if excl:
        sw = tw(d, name, dp(sc["txt"]))
        d.line([x + pad, y + h // 2 + dp(3), x + pad + sw, y + h // 2 + dp(3)],
               fill=AUX, width=dp(1.6))
    cx = x + w - dp(10) - close // 2
    cy = y + h // 2
    xmark(d, cx, cy, dp(5), (CORAL if excl else sc["chip_x"]), dp(1.8))
    return w


def draw_bar(d, sc, state, x0, y0, avail, x_limit):
    if not state["bar"]:
        return
    h = dp(sc["bar_h"])
    cx = x0
    cy = y0 + (h - dp(sc["chip_h"])) // 2
    for name, excl in state["chips"]:
        w = draw_chip(d, cx, cy, name, sc, excl)
        cx += w + dp(sc["gap"])
    if state.get("half") and cx > x_limit - dp(20):
        # 第五个 chip 只露半截：白底遮住面板右缘之外
        d.rectangle([x_limit, y0, x_limit + dp(40), y0 + h], fill=SURFACE)
        d.polygon([(x_limit - dp(10), y0 + h // 2 - dp(6)),
                   (x_limit - dp(10), y0 + h // 2 + dp(6)),
                   (x_limit - dp(2), y0 + h // 2)], fill=STROKE)


def draw_panel(d, sc, state, px0, py0):
    px1 = PHONE_W
    pw = px1 - px0
    pad = dp(16)
    rr(d, px0, py0, px1, PHONE_H, dp(16), fill=SURFACE, outline=PANEL_LINE, width=dp(1.5))
    hx = px0 + pad
    tx(d, hx, py0 + pad, "标签管理", dp(18), TEXT, True, "la")
    rx = px1 - dp(16) - dp(40); ry = py0 + pad
    xmark(d, rx + dp(11), ry + dp(11), dp(6), AUX)
    gy = py0 + pad + dp(44)
    tx(d, hx, gy, "标签分组", dp(11), AUX, True, "la")
    grp = [("风景", "#5B8DEF", "#E8EEFF"), ("人物", "#FF9500", "#FFF0E0"),
           ("时间", "#AF5DE8", "#F0E3FF")]
    gx = hx; gy2 = gy + dp(26)
    for name, acc, bg in grp:
        w = tw(d, name, dp(11)) + dp(24)
        rr(d, gx, gy2, gx + w, gy2 + dp(26), dp(13), fill=bg)
        tx(d, gx + dp(12), gy2 + dp(13), name, dp(11), acc, True, "lm")
        gx += w + dp(8)
    ybar = gy2 + dp(26) + dp(14)
    draw_bar(d, sc, state, px0 + pad, ybar, pw - 2 * pad, px1 - pad)
    ly = ybar + (dp(sc["bar_h"]) + dp(12) if state["bar"] else dp(12))
    tx(d, hx, ly, "标签列表", dp(11), AUX, True, "la")
    ly += dp(26)
    rows = [("风景", ["+3", "(5)"], True), ("旅行", ["+2"], True),
            ("人像", [], False), ("2024", ["(12)"], True), ("会议", [], False)]
    for name, counts, sel in rows:
        ry0 = ly; ry1 = ly + dp(52)
        rr(d, hx, ry0, px1 - pad, ry1, dp(8),
           fill=(TINT if sel else SURFACE), outline=(STROKE if sel else DIV), width=dp(1.6))
        bx = hx + dp(16)
        tx(d, bx, (ry0 + ry1) // 2, name, dp(15), TEXT, False, "lm")
        cxp = bx + tw(d, name, dp(15)) + dp(8)
        for c in counts:
            col = CORAL if c.startswith("+") else AUX
            lab = c[1:] if c.startswith("+") else c
            tx(d, cxp, (ry0 + ry1) // 2, lab, dp(12), col, False, "lm")
            cxp += tw(d, lab, dp(12)) + dp(6)
        cb = dp(20); cbx = px1 - pad - dp(12) - cb; cby = (ry0 + ry1) // 2 - cb // 2
        if sel:
            rr(d, cbx, cby, cbx + cb, cby + cb, dp(4), fill=ACCENT)
            d.line([cbx + dp(5), cby + dp(10), cbx + dp(8.5), cby + dp(14),
                    cbx + dp(15), cby + dp(6)], fill="#FFFFFF", width=dp(2))
        else:
            rr(d, cbx, cby, cbx + cb, cby + cb, dp(4), fill=None, outline=STROKE, width=dp(1.6))
        ly = ry1 + dp(8)
    sbar = PHONE_H - dp(16) - dp(56)
    rr(d, hx, sbar, px1 - pad, sbar + dp(40), dp(4), fill=SURFACE, outline=STROKE, width=dp(1.3))
    tx(d, hx + dp(16), sbar + dp(20), "搜索标签…", dp(15), AUX, False, "lm")
    ax = px1 - pad - dp(40)
    rr(d, ax, sbar + dp(2), ax + dp(36), sbar + dp(38), dp(8), fill=ACCENT)
    d.line([ax + dp(13), sbar + dp(20), ax + dp(23), sbar + dp(20)], fill="#FFFFFF", width=dp(2.4))
    d.line([ax + dp(18), sbar + dp(15), ax + dp(18), sbar + dp(25)], fill="#FFFFFF", width=dp(2.4))


def render_phone(sc, state):
    base = Image.new("RGB", (PHONE_W, PHONE_H), BG)
    d = ImageDraw.Draw(base)
    draw_bg(d, state["bg"])
    ov = Image.new("RGBA", (PHONE_W, PHONE_H), (0, 0, 0, 0))
    od = ImageDraw.Draw(ov)
    od.rectangle([0, 0, PHONE_W, PHONE_H], fill=(0, 0, 0, 77))
    base = Image.alpha_composite(base.convert("RGBA"), ov).convert("RGB")
    d = ImageDraw.Draw(base)
    draw_panel(d, sc, state, dp(40), STATUS_H)
    return base


def dim_v(d, x, y0, y1, label, color=TEXT):
    d.line([x, y0, x, y1], fill=color, width=2)
    for y in (y0, y1):
        d.polygon([(x, y), (x - dp(3), y - dp(4)), (x + dp(3), y - dp(4))], fill=color)
    tx(d, x + dp(6), (y0 + y1) // 2, label, dp(10), color, True, "lm")


def draw_legend(d, sc, state, x, y0, w):
    ex = x + w - dp(6)
    tx(d, x, y0, sc["label"], dp(15), ACCENT, True, "la")
    tx(d, x, y0 + dp(24), sc["title"], dp(11), TEXT, True, "la")
    tx(d, x, y0 + dp(44), state["title"], dp(12), TEXT, True, "la")
    tx(d, x, y0 + dp(64), "证明了：", dp(10), AUX, True, "la")
    tx(d, x, y0 + dp(78), state["proves"], dp(10.5), TEXT, False, "la")
    ly = y0 + dp(120)
    tx(d, x, ly, "取色（薰衣草梦·浅色）", dp(9), AUX, True, "la")
    ly += dp(18)
    sw = [(ACCENT, "主色 #9B59B6"), (sc["chip_bg"], "选中容器"),
          (AUX, "排除文字"), (CORAL, "排除 ×")]
    sxx = x
    for col, lab in sw:
        rr(d, sxx, ly, sxx + dp(14), ly + dp(14), dp(3), fill=col, outline=DIV, width=1)
        tx(d, sxx + dp(18), ly + dp(7), lab, dp(9), AUX, False, "lm")
        sxx += dp(18) + tw(d, lab, dp(9)) + dp(14)
    ly += dp(40)
    tx(d, x, ly, "尺寸（dp，按 1:1）", dp(9), AUX, True, "la")
    ly += dp(22)
    # 迷你条 + chip 尺寸示意
    bar_h = dp(sc["bar_h"])
    chip_h = dp(sc["chip_h"])
    bar_x = x
    bar_y = ly
    rr(d, bar_x, bar_y, bar_x + dp(150), bar_y + bar_h, dp(4), fill="#F3EAFB", outline=STROKE, width=1)
    chip_x = bar_x + dp(10); chip_y = bar_y + (bar_h - chip_h) // 2
    draw_chip(d, chip_x, chip_y, "风景", sc, False)
    dim_v(d, bar_x + dp(175), bar_y, bar_y + bar_h, "条高 %ddp" % sc["bar_h"])
    dim_v(d, chip_x + dp(95), chip_y, chip_y + chip_h, "chip 高 %ddp" % sc["chip_h"], ACCENT)


def make_state_png(sc_key, st_key):
    sc = SCHEMES[sc_key]
    state = [s for s in STATES if s["key"] == st_key][0]
    margin = dp(24); gap = dp(72); legend_w = dp(320)
    W = margin * 2 + PHONE_W + gap + legend_w
    H = margin * 2 + PHONE_H
    img = Image.new("RGB", (W, H), BG)
    d = ImageDraw.Draw(img)
    phone = render_phone(sc, state)
    ox = margin; oy = margin
    img.paste(phone, (ox, oy))
    rr(d, ox, oy, ox + PHONE_W, oy + PHONE_H, dp(20), outline="#E6DCF2", width=3)
    draw_legend(d, sc, state, ox + PHONE_W + gap, oy, legend_w)
    return os.path.join(OUT_DIR, "selected-chips-%s-%s.png" % (sc_key.lower(), st_key)), img


def make_compare_png():
    margin = dp(24); gap = dp(72)
    sc_keys = ["A", "B", "C"]
    st = [s for s in STATES if s["key"] == "4-excluded"][0]
    W = margin * 2 + PHONE_W * 3 + gap * 2
    H = margin * 2 + PHONE_H + dp(60)
    img = Image.new("RGB", (W, H), BG)
    d = ImageDraw.Draw(img)
    for i, k in enumerate(sc_keys):
        sc = SCHEMES[k]
        phone = render_phone(sc, st)
        ox = margin + i * (PHONE_W + gap)
        oy = margin + dp(56)
        img.paste(phone, (ox, oy))
        rr(d, ox, oy, ox + PHONE_W, oy + PHONE_H, dp(20), outline="#E6DCF2", width=3)
        tx(d, ox, margin, "%s · %s" % (sc["label"], sc["title"]), dp(15), ACCENT, True, "la")
    tx(d, margin, margin + dp(34), "三方案对比（同为「含排除项」状态）· 360x800dp @3x",
       dp(10), AUX, False, "la")
    return os.path.join(OUT_DIR, "selected-chips-compare.png"), img


def main():
    global OUT_DIR
    OUT_DIR = os.path.dirname(os.path.abspath(__file__))
    for sc_key in SCHEMES:
        for state in STATES:
            path, img = make_state_png(sc_key, state["key"])
            img.save(path)
            print("saved", os.path.relpath(path))
    path, img = make_compare_png()
    img.save(path)
    print("saved", os.path.relpath(path))


if __name__ == "__main__":
    main()

