from PIL import Image, ImageDraw, ImageFont

S = 3
def dp(v):
    return int(round(v * S))

BG = "#FAF5FF"
SURFACE = "#FFFFFF"
STROKE = "#C3B1E1"
TEXT = "#2D3436"
AUX = "#636E72"
ACCENT = "#9B59B6"
CHIPBG = "#EFE7F9"
YELLOW = "#FFC107"
DIV = "#EDE8F6"
TINT = "#F5EDFB"
CORAL = "#E4572E"

FONT_REG = "C:/Windows/Fonts/msyh.ttc"
FONT_BOLD = "C:/Windows/Fonts/msyhbd.ttc"

def F(size, bold=False):
    return ImageFont.truetype(FONT_BOLD if bold else FONT_REG, size, index=0)

phoneW = dp(360)
phoneH = dp(800)
margin = dp(20)
gap = dp(70)
legendW = dp(268)
W = margin * 2 + phoneW + gap + legendW
H = margin * 2 + phoneH
img = Image.new("RGB", (W, H), BG)
d = ImageDraw.Draw(img)
ox = margin
oy = margin

def rr(x0, y0, x1, y1, r, fill=None, outline=None, width=1):
    d.rounded_rectangle([x0, y0, x1, y1], radius=r, fill=fill, outline=outline, width=width)

def tx(x, y, s, size, fill=TEXT, bold=False, anchor="la"):
    d.text((x, y), s, font=F(size, bold), fill=fill, anchor=anchor)

def tw(s, size, bold=False):
    return d.textlength(s, font=F(size, bold))

rr(ox, oy, ox + phoneW, oy + phoneH, dp(20), fill=BG, outline="#E6DCF2", width=3)

tx(ox + dp(20), oy + dp(12), "9:41", dp(13), TEXT, True, "lm")
sx = ox + phoneW - dp(92)
for i in range(4):
    h = dp(3) + i * dp(2)
    d.rectangle([sx + i * dp(6), oy + dp(16) - h, sx + i * dp(6) + dp(4), oy + dp(16)], fill=TEXT)
bx = ox + phoneW - dp(34)
d.rectangle([bx, oy + dp(10), bx + dp(20), oy + dp(17)], outline=TEXT, width=2)
d.rectangle([bx + dp(2), oy + dp(12), bx + dp(15), oy + dp(15)], fill=TEXT)
d.rectangle([bx + dp(21), oy + dp(12), bx + dp(23), oy + dp(15)], fill=TEXT)

ta0 = oy + dp(24)
ta1 = oy + dp(88)
d.rectangle([ox, ta0, ox + phoneW, ta1], fill=SURFACE)
ccx = ox + dp(28)
ccy = ta0 + dp(32)
s = dp(8)
d.line([ccx - s, ccy - s, ccx + s, ccy + s], fill=TEXT, width=dp(1.6))
d.line([ccx - s, ccy + s, ccx + s, ccy - s], fill=TEXT, width=dp(1.6))
tx(ox + dp(56), ccy, "选择标签", dp(18), TEXT, True, "lm")
d.line([ox, ta1, ox + phoneW, ta1], fill=DIV, width=2)

fx0 = ox + dp(16)
fy0 = oy + dp(96)
fy1 = oy + dp(152)
fx1 = fx0 + dp(280)
rr(fx0, fy0, fx1, fy1, dp(4), fill=SURFACE, outline=STROKE, width=dp(1.3))
tx(fx0 + dp(16), (fy0 + fy1) // 2, "搜索标签…", dp(16), AUX, False, "lm")
acx = ox + dp(316)
acy = (fy0 + fy1) // 2
d.line([acx - dp(9), acy, acx + dp(9), acy], fill=ACCENT, width=dp(2.2))
d.line([acx, acy - dp(9), acx, acy + dp(9)], fill=ACCENT, width=dp(2.2))

bar0 = oy + dp(160)
chips = ["风景", "旅行", "人像", "2024", "工作"]
cx = ox + dp(16)
cy0 = bar0 + dp(8)
ch = dp(32)
maxx = ox + phoneW - dp(16) - dp(20)
overflow = False
firstx = None
for idx, name in enumerate(chips):
    namew = tw(name, dp(15))
    vpad = dp(12)
    trail = dp(28)
    cw = vpad + namew + dp(10) + trail
    if idx > 0 and cx + cw > maxx:
        overflow = True
        break
    rr(cx, cy0, cx + cw, cy0 + ch, dp(8), fill=CHIPBG)
    tx(cx + vpad, cy0 + ch // 2, name, dp(15), TEXT, False, "lm")
    xcx = cx + cw - trail + dp(11)
    xcy = cy0 + ch // 2
    xs = dp(5)
    d.line([xcx - xs, xcy - xs, xcx + xs, xcy + xs], fill=AUX, width=dp(1.6))
    d.line([xcx - xs, xcy + xs, xcx + xs, xcy - xs], fill=AUX, width=dp(1.6))
    if idx == 0:
        d.ellipse([xcx - dp(12), xcy - dp(12), xcx + dp(12), xcy + dp(12)], outline=CORAL, width=dp(1.8))
    cx += cw + dp(8)
if overflow:
    axx = ox + phoneW - dp(20)
    ay = cy0 + ch // 2
    d.line([axx - dp(4), ay - dp(6), axx + dp(3), ay], fill=STROKE, width=dp(2))
    d.line([axx + dp(3), ay, axx - dp(4), ay + dp(6)], fill=STROKE, width=dp(2))

list0 = oy + dp(208)
card_x0 = ox + dp(16)
card_x1 = ox + phoneW - dp(16)

def section_header(y, label, color):
    tx(ox + dp(16), y, label, dp(12), color, True, "lm")

def row(y, name, sel, counts):
    ry0 = y
    ry1 = y + dp(52)
    rr(card_x0, ry0, card_x1, ry1, dp(8), fill=(TINT if sel else SURFACE), outline=(STROKE if sel else DIV), width=2)
    base = ry0 + dp(26)
    tx(ox + dp(32), base, name, dp(15), TEXT, False, "lm")
    cxp = ox + dp(32) + tw(name, dp(15)) + dp(8)
    for c in counts:
        col = YELLOW if c.startswith("+") else AUX
        lab = c[1:] if c.startswith("+") else c
        tx(cxp, base, lab, dp(12), col, False, "lm")
        cxp += tw(lab, dp(12)) + dp(6)
    cb = dp(20)
    cbx = card_x1 - dp(12) - cb
    cby = base - cb // 2
    if sel:
        rr(cbx, cby, cbx + cb, cby + cb, dp(4), fill=ACCENT)
        d.line([cbx + dp(5), cby + dp(10), cbx + dp(8.5), cby + dp(14), cbx + dp(15), cby + dp(6)], fill="#FFFFFF", width=dp(2))
    else:
        rr(cbx, cby, cbx + cb, cby + cb, dp(4), fill=None, outline=STROKE, width=dp(1.6))

y = list0 + dp(8)
section_header(y + dp(10), "有引用标签的本体标签", ACCENT)
y += dp(34)
row(y, "风景", True, ["+ (3)", " (5)"]); y += dp(56)
row(y, "旅行", True, ["+ (2)"]); y += dp(56)
row(y, "人像", True, []); y += dp(56)
row(y, "2024", True, ["+ (12)"]); y += dp(56)
row(y, "美食", False, [" (4)"]); y += dp(56)
d.line([ox + dp(16), y + dp(16), ox + phoneW - dp(16), y + dp(16)], fill=DIV, width=2)
y += dp(40)
section_header(y, "无引用标签的本体标签", AUX)
y += dp(24)
row(y, "会议", False, []); y += dp(56)
row(y, "截图", False, [" (8)"])

bb0 = oy + dp(708)
bb1 = oy + dp(776)
d.rectangle([ox, bb0, ox + phoneW, bb1], fill=SURFACE)
d.line([ox, bb0, ox + phoneW, bb0], fill=DIV, width=2)
by = (bb0 + bb1) // 2
tx(ox + dp(20), by, "移除", dp(14), ACCENT, True, "lm")
tx(ox + phoneW - dp(18), by, "确定", dp(14), ACCENT, True, "rm")
tx(ox + phoneW - dp(18) - tw("确定", dp(14), True) - dp(30), by, "取消", dp(14), ACCENT, False, "rm")
pgw = dp(110)
pgx = ox + (phoneW - pgw) // 2
d.rounded_rectangle([pgx, oy + dp(786), pgx + pgw, oy + dp(790)], radius=dp(2), fill=TEXT)

lx = ox + phoneW + gap
legend_right = lx + legendW - dp(6)
tx(lx, oy + dp(4), "已选标签条 · 视觉稿", dp(16), TEXT, True, "la")
tx(lx, oy + dp(28), "推荐方案 A", dp(11), ACCENT, True, "la")
tx(lx, oy + dp(42), "基线 master 1.1.6 · 360×800dp @3x", dp(9), AUX, False, "la")

zc0 = oy + dp(232)
zc1 = oy + dp(330)
rr(lx, zc0, legend_right, zc1, dp(10), fill=SURFACE, outline=DIV, width=2)
tx(lx + dp(12), zc0 + dp(14), "点 × 或整块 chip = 取消", dp(10.5), TEXT, True, "la")
zch_x = lx + dp(12)
zch_y = zc0 + dp(34)
zname = "风景"
zpad = dp(12)
znamew = tw(zname, dp(18))
ztrail = dp(36)
zch_h = dp(42)
zch_w = zpad + znamew + dp(12) + ztrail
rr(zch_x, zch_y, zch_x + zch_w, zch_y + zch_h, dp(10), fill=CHIPBG)
tx(zch_x + zpad, zch_y + zch_h // 2, zname, dp(18), TEXT, False, "lm")
zx = zch_x + zch_w - ztrail + dp(12)
zy = zch_y + zch_h // 2
zs = dp(7)
d.line([zx - zs, zy - zs, zx + zs, zy + zs], fill=AUX, width=dp(2.2))
d.line([zx - zs, zy + zs, zx + zs, zy - zs], fill=AUX, width=dp(2.2))
d.ellipse([zx - dp(15), zy - dp(15), zx + dp(15), zy + dp(15)], outline=CORAL, width=dp(2.2))
tx(lx + dp(12), zc1 - dp(16), "整块也可点，等同取消选中", dp(9), AUX, False, "lm")

sw_title_y = oy + dp(524)
tx(lx, sw_title_y, "取色（薰衣草梦·浅色）", dp(9), AUX, False, "la")
sw_y = sw_title_y + dp(16)
swatches = [(ACCENT, "主色"), (CHIPBG, "选中容器"), (TEXT, "文字")]
sxx = lx
for col, lab in swatches:
    rr(sxx, sw_y, sxx + dp(14), sw_y + dp(14), dp(3), fill=col, outline=DIV, width=1)
    tx(sxx + dp(18), sw_y + dp(7), lab, dp(9), AUX, False, "lm")
    sxx += dp(18) + tw(lab, dp(9)) + dp(16)

leaders = [
    (1, 72, "标题栏", "选择标签（现状不变）"),
    (2, 124, "搜索行", "「确定」→ 清空并保留键盘"),
    (3, 184, "已选标签条（新增）", "单行横滑 · 点×/整块取消 · 0个隐藏"),
    (4, 456, "标签列表", "weight(1f) 自动让高，不遮挡"),
    (5, 742, "底部操作栏", "移除 / 取消 / 确定（不变）"),
]
dot_x = ox + phoneW
for num, ydp, title, desc in leaders:
    yy = oy + dp(ydp)
    d.ellipse([dot_x - dp(4), yy - dp(4), dot_x + dp(4), yy + dp(4)], fill=CORAL)
    x = dot_x + dp(6)
    while x < lx - dp(2):
        d.line([x, yy, min(x + dp(6), lx - dp(2)), yy], fill=CORAL, width=2)
        x += dp(12)
    d.ellipse([lx - dp(9), yy - dp(9), lx + dp(9), yy + dp(9)], fill=CORAL)
    tx(lx, yy, str(num), dp(11), "#FFFFFF", True, "mm")
    tx(lx + dp(16), yy - dp(7), title, dp(12), TEXT, True, "la")
    tx(lx + dp(16), yy + dp(8), desc, dp(9), AUX, False, "la")

out = "D:/app/YuMoBox-doc-tagchips/docs/tag-selection-selected-chips-mockup.png"
img.save(out)
print("SAVED", out, img.size)