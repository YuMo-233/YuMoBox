# -*- coding: utf-8 -*-
"""设置页重设计视觉稿生成脚本（方案 A / B）。

规格：360x800dp，@3x 渲染 => 1080x2400px；1dp = 3px。
配色/字级/尺寸全部取自仓库现有 token（ThemeConfig.kt 薰衣草梦、Type.kt、Dimens.kt），
新增数值集中在 docs/research/settings-redesign-visuals.md 的「设计数值表」里。

用法： python scripts/gen_settings_redesign_visuals.py
"""
import os
from PIL import Image, ImageDraw, ImageFont

S = 3                      # 1dp = 3px
W, H = 360, 800            # dp
OUT = os.path.join('docs', 'research', 'settings-redesign')


def hx(s):
    s = s.lstrip('#')
    return tuple(int(s[i:i + 2], 16) for i in (0, 2, 4))


def mix(fg, bg, a):
    f, b = hx(fg), hx(bg)
    return tuple(int(round(f[i] * a + b[i] * (1 - a))) for i in range(3))


# --- 薰衣草梦浅色（ThemeConfig.lavenderDream，不随预设漂移的那 7 色取自这里） ---
BG = '#FAF5FF'        # backgroundColor
SURF = '#FFFFFF'      # surfaceColor
TXT = '#2D3436'       # textColor
AUX = '#636E72'       # auxiliaryTextColor
PRI = '#9B59B6'       # accentColor（主色）
STK = '#C3B1E1'       # primaryStrokeColor
SEC = '#F5B7B1'       # secondaryStrokeColor
ERR = '#B3261E'       # 固定错误红，不随预设
ERRBG = '#F9DEDC'     # errorContainer(light)
ONERRBG = '#410E0B'   # onErrorContainer(light)
PCONT = mix(PRI, SURF, 0.15)     # primaryContainer = accent@15% over surface
TONAL = mix(STK, SURF, 0.20)     # secondaryContainer 同款观感，用于轨道/占位
BORD = mix(STK, BG, 0.40)        # outlineVariant = stroke@40% over background
BORDS = mix(STK, SURF, 0.55)     # 卡片描边（比 outlineVariant 稍深，白底上才看得见）
ERRBORD = mix(ERR, ERRBG, 0.30)
DIM = mix('#000000', SURF, 0.32)  # 遮罩

# --- 预设色板（ThemeConfig.allPresets 原值） ---
PRESETS = [
    ('薰衣草梦', '#C3B1E1', '#F5B7B1', '#9B59B6'),
    ('薄荷奶糖', '#A8E6CF', '#FFD3B6', '#2ECC71'),
    ('蜜桃乌龙', '#F8C8DC', '#FFEAA7', '#E84393'),
    ('海盐焦糖', '#81ECEC', '#FFEAA7', '#0984E3'),
    ('奶油香草', '#DDA0DD', '#98D8C8', '#6C5CE7'),
]

FD = 'C:/Windows/Fonts/'
FPATH = {'r': 'msyh.ttc', 'b': 'msyhbd.ttc', 'l': 'msyhl.ttc',
         'm': 'NotoSansSC-VF.ttf', 'mono': 'consola.ttf', 'monob': 'consolab.ttf'}
NOSTART = '，。、；：？！）】》」』…·,.;:?!)]}%'
_fc = {}


def fnt(w, sp):
    k = (w, sp)
    if k not in _fc:
        _fc[k] = ImageFont.truetype(FD + FPATH[w], int(round(sp * S)))
    return _fc[k]


class D:
    def __init__(self, bg=BG):
        self.im = Image.new('RGB', (W * S, H * S), hx(bg))
        self.d = ImageDraw.Draw(self.im)

    def p(self, v):
        return int(round(v * S))

    def rrect(self, x, y, w, h, fill=None, rad=0, border=None, bw=1, corners=None):
        box = [self.p(x), self.p(y), self.p(x + w) - 1, self.p(y + h) - 1]
        kw = dict(fill=fill)
        if rad:
            kw['radius'] = self.p(rad)
        if corners is not None:
            kw['corners'] = corners
        if border is not None:
            kw['outline'] = border
            kw['width'] = max(1, self.p(bw))
        self.d.rounded_rectangle(box, **kw)

    def rect(self, x, y, w, h, fill=None, border=None, bw=1):
        self.d.rectangle([self.p(x), self.p(y), self.p(x + w) - 1, self.p(y + h) - 1],
                         fill=fill, outline=border,
                         width=max(1, self.p(bw)) if border is not None else 0)

    def circle(self, cx, cy, r, fill=None, border=None, bw=1):
        self.d.ellipse([self.p(cx - r), self.p(cy - r), self.p(cx + r), self.p(cy + r)],
                       fill=fill, outline=border,
                       width=max(1, self.p(bw)) if border is not None else 0)

    def arc(self, cx, cy, r, a0, a1, color, w=1.6):
        self.d.arc([self.p(cx - r), self.p(cy - r), self.p(cx + r), self.p(cy + r)],
                   a0, a1, fill=color, width=max(1, self.p(w)))

    def line(self, pts, color, w=1.6):
        self.d.line([(self.p(a), self.p(b)) for a, b in pts], fill=color,
                    width=max(1, self.p(w)), joint='curve')

    def text(self, x, y, s, sp, color=TXT, w='r', anchor='la'):
        self.d.text((self.p(x), self.p(y)), s, font=fnt(w, sp), fill=color, anchor=anchor)

    def vm(self, x, cy, s, sp, color=TXT, w='r'):
        self.d.text((self.p(x), self.p(cy)), s, font=fnt(w, sp), fill=color, anchor='lm')

    def tl(self, s, sp, w='r'):
        return self.d.textlength(s, font=fnt(w, sp)) / S

    def wrap(self, s, sp, maxw, w='r'):
        out, cur = [], ''
        for ch in s:
            if ch == '\n':
                out.append(cur)
                cur = ''
                continue
            if self.tl(cur + ch, sp, w) <= maxw:
                cur += ch
            elif ch in NOSTART and cur:
                cur += ch          # 避头点：标点悬挂在行尾，不落到下一行行首
                out.append(cur)
                cur = ''
            else:
                out.append(cur)
                cur = ch
        if cur:
            out.append(cur)
        return out

    def para(self, x, y, s, sp, lh, color=AUX, w='r', maxw=296):
        for i, ln in enumerate(self.wrap(s, sp, maxw, w)):
            self.text(x, y + i * lh, ln, sp, color, w)
        return len(self.wrap(s, sp, maxw, w)) * lh

    def fade_bottom(self, h=28):
        """底部渐隐，示意还有内容可滚动，避免文字被硬切。"""
        hp = self.p(h)
        g = Image.linear_gradient('L').resize((self.im.width, hp))
        ov = Image.new('RGB', (self.im.width, hp), hx(BG))
        self.im.paste(ov, (0, self.im.height - hp), g)

    def save(self, name, fade=True):
        if fade:
            self.fade_bottom(28)
        os.makedirs(OUT, exist_ok=True)
        path = os.path.join(OUT, name)
        self.im.save(path)
        print('wrote', path, self.im.size)

# ============================ 图标（线性，1.6dp 描边） ============================
def i_back(v, cx, cy, s, c=TXT):
    v.line([(cx + s * 0.20, cy - s * 0.34), (cx - s * 0.20, cy), (cx + s * 0.20, cy + s * 0.34)], c, 1.8)


def i_chev(v, cx, cy, s, c=AUX):
    v.line([(cx - s * 0.16, cy - s * 0.28), (cx + s * 0.16, cy), (cx - s * 0.16, cy + s * 0.28)], c, 1.8)


def i_down(v, cx, cy, s, c=AUX):
    v.line([(cx - s * 0.28, cy - s * 0.14), (cx, cy + s * 0.16), (cx + s * 0.28, cy - s * 0.14)], c, 1.8)


def i_check(v, cx, cy, s, c=PRI):
    v.line([(cx - s * 0.28, cy), (cx - s * 0.06, cy + s * 0.22), (cx + s * 0.30, cy - s * 0.24)], c, 1.8)


def i_close(v, cx, cy, s, c=AUX):
    v.line([(cx - s * 0.26, cy - s * 0.26), (cx + s * 0.26, cy + s * 0.26)], c, 1.8)
    v.line([(cx + s * 0.26, cy - s * 0.26), (cx - s * 0.26, cy + s * 0.26)], c, 1.8)


def i_warn(v, cx, cy, s, c=ERR):
    v.line([(cx, cy - s * 0.38), (cx + s * 0.42, cy + s * 0.32), (cx - s * 0.42, cy + s * 0.32),
            (cx, cy - s * 0.38)], c, 1.6)
    v.line([(cx, cy - s * 0.08), (cx, cy + s * 0.12)], c, 1.6)
    v.circle(cx, cy + s * 0.25, s * 0.035, fill=c)


def i_person(v, cx, cy, s, c=PRI):
    v.circle(cx, cy - s * 0.16, s * 0.16, border=c, bw=1.6)
    v.arc(cx, cy + s * 0.20, s * 0.30, 200, 340, c, 1.6)


def i_image(v, cx, cy, s, c=PRI):
    v.circle(cx - s * 0.14, cy + s * 0.02, s * 0.17, border=c, bw=1.5)
    v.circle(cx + s * 0.10, cy - s * 0.06, s * 0.21, border=c, bw=1.5)
    v.line([(cx - s * 0.31, cy + s * 0.19), (cx + s * 0.31, cy + s * 0.19)], c, 1.5)


def i_sync(v, cx, cy, s, c=PRI):
    v.arc(cx, cy, s * 0.30, 40, 300, c, 1.6)
    v.line([(cx + s * 0.20, cy - s * 0.30), (cx + s * 0.30, cy - s * 0.12),
            (cx + s * 0.10, cy - s * 0.08)], c, 1.6)


def i_image(v, cx, cy, s, c=PRI):
    v.rrect(cx - s * 0.34, cy - s * 0.28, s * 0.68, s * 0.56, rad=s * 0.10, border=c, bw=1.5)
    v.circle(cx - s * 0.12, cy - s * 0.09, s * 0.06, fill=c)
    v.line([(cx - s * 0.28, cy + s * 0.22), (cx - s * 0.02, cy - s * 0.02),
            (cx + s * 0.12, cy + s * 0.10), (cx + s * 0.24, cy - s * 0.02)], c, 1.5)


def i_palette(v, cx, cy, s, c=PRI):
    v.arc(cx, cy, s * 0.32, 20, 330, c, 1.6)
    for dx, dy in ((-0.10, -0.12), (0.06, -0.16), (0.16, 0.04)):
        v.circle(cx + s * dx, cy + s * dy, s * 0.055, fill=c)


def i_grid(v, cx, cy, s, c=PRI):
    for dx in (-1, 1):
        for dy in (-1, 1):
            v.rrect(cx + dx * s * 0.18 - s * 0.13, cy + dy * s * 0.18 - s * 0.13,
                    s * 0.26, s * 0.26, rad=s * 0.05, border=c, bw=1.5)


def i_trash(v, cx, cy, s, c=ERR):
    v.line([(cx - s * 0.28, cy - s * 0.22), (cx + s * 0.28, cy - s * 0.22)], c, 1.6)
    v.line([(cx - s * 0.10, cy - s * 0.32), (cx + s * 0.10, cy - s * 0.32)], c, 1.6)
    v.line([(cx - s * 0.20, cy - s * 0.22), (cx - s * 0.18, cy + s * 0.30),
            (cx + s * 0.18, cy + s * 0.30), (cx + s * 0.20, cy - s * 0.22)], c, 1.6)


def i_logout(v, cx, cy, s, c=ERR):
    x0, x1 = cx - s * 0.34, cx + s * 0.04
    v.line([(x1, cy - s * 0.34), (x0, cy - s * 0.34), (x0, cy + s * 0.34), (x1, cy + s * 0.34)], c, 1.6)
    v.line([(cx - s * 0.10, cy), (cx + s * 0.34, cy)], c, 1.6)
    v.line([(cx + s * 0.20, cy - s * 0.14), (cx + s * 0.34, cy), (cx + s * 0.20, cy + s * 0.14)], c, 1.6)


# ============================ 组件 ============================
def appbar(v, title, back=True, right=None):
    v.rect(0, 0, W, 56, fill=SURF)
    if back:
        i_back(v, 24, 28, 22)
    v.vm(56 if back else 16, 28.5, title, 22, TXT, 'b')
    if right:
        v.vm(344 - v.tl(right, 12, 'mono'), 28, right, 12, AUX, 'mono')
    v.rect(0, 56, W, 1, fill=BORD)


def seclabel(v, y, label, x=16):
    v.vm(x, y + 10, label, 14, AUX, 'm')
    return y + 20 + 8


def card(v, x, y, w, h, fill=SURF, border=BORD, rad=16):
    v.rrect(x, y, w, h, fill=fill, rad=rad, border=border, bw=1)


def sw(v, x, y, on, w=52, h=32):
    v.rrect(x, y, w, h, fill=(PRI if on else TONAL), rad=h / 2)
    k = 24
    kx = x + (w - k - 4) if on else x + 4
    v.circle(kx + k / 2, y + h / 2, k / 2, fill=SURF)


def chip(v, x, y, label, selected=False, h=32):
    tw = v.tl(label, 14, 'm') + 24
    v.rrect(x, y, tw, h, fill=(PCONT if selected else SURF), rad=8,
            border=(PRI if selected else BORDS), bw=1)
    v.vm(x + 12, y + h / 2, label, 14, (PRI if selected else AUX), 'm')
    return tw


def btn_filled(v, x, y, w, h, label, color=PRI, fg='#FFFFFF', sp=14):
    v.rrect(x, y, w, h, fill=color, rad=12)
    v.vm(x + (w - v.tl(label, sp, 'm')) / 2, y + h / 2, label, sp, fg, 'm')


def btn_outlined(v, x, y, w, h, label, color=PRI, sp=14):
    v.rrect(x, y, w, h, fill=None, rad=12, border=mix(color, SURF, 0.55), bw=1)
    v.vm(x + (w - v.tl(label, sp, 'm')) / 2, y + h / 2, label, sp, color, 'm')


def progress(v, x, y, w, p, h=8, color=PRI, track=None):
    v.rrect(x, y, w, h, fill=(track or TONAL), rad=h / 2)
    if p > 0:
        v.rrect(x, y, max(w * p, h), h, fill=color, rad=h / 2)


def badge(v, xright, cy, label, fg=PRI, bg=PCONT):
    wt = 'm' if any(ord(c) > 127 for c in label) else 'mono'
    tw = v.tl(label, 12, wt) + 16
    v.rrect(xright - tw, cy - 10, tw, 20, fill=bg, rad=10)
    v.vm(xright - tw + 8, cy, label, 12, fg, wt)
    return tw


def avatar(v, cx, cy, r, initial='Y'):
    v.circle(cx, cy, r, fill=PCONT)
    v.vm(cx - v.tl(initial, 30, 'b') / 2, cy, initial, 30, PRI, 'b')


def icon_tile(v, x, y, d_, icon, fill=PCONT, rad=12):
    v.rrect(x, y, d_, d_, fill=fill, rad=rad)
    icon(v, x + d_ / 2, y + d_ / 2, d_ * 0.55)


def divider(v, x, y, w, color=BORD):
    v.rect(x, y, w, 1, fill=color)


def dim_overlay(v, a=0.32):
    layer = Image.new('RGB', v.im.size, (0, 0, 0))
    v.im.paste(Image.blend(v.im.convert('RGB'), layer, a))
    v.d = ImageDraw.Draw(v.im)


def dialog(v, title, body, confirm='登出', cancel='取消'):
    dw, dh = 296, 208
    dx, dy = (360 - dw) / 2, 268
    card(v, dx, dy, dw, dh, fill=SURF, border=None, rad=28)
    v.text(dx + 24, dy + 24, title, 20, TXT, 'b')
    y = dy + 24 + 32
    y += v.para(dx + 24, y, body, 14, 20, AUX, 'r', dw - 48)
    by = dy + dh - 24 - 40
    bx = dx + dw - 24 - v.tl(confirm, 14, 'm') - 40
    v.vm(bx, by + 20, confirm, 14, ERR, 'm')
    cx2 = dx + dw - 24 - v.tl(confirm, 14, 'm') - 40 - 16 - v.tl(cancel, 14, 'm')
    v.vm(cx2, by + 20, cancel, 14, PRI, 'm')

# ============================ 复用块 ============================
def cloud_media_card(v, y, expanded=True, count=12):
    """方案 A 的云媒体卡：折叠=1 行摘要；展开=限高 3 条 + 查看全部入口。"""
    x, w = 16, 328
    rows = 3 if expanded else 0
    h = 16 + 24 + 4 + 32 + 12 + (rows * 64 + max(rows - 1, 0)) + (1 + 56 if expanded else 0) + 16
    card(v, x, y, w, h)
    v.vm(32, y + 28, '云媒体', 16, TXT, 'b')
    badge(v, 328, y + 28, '%d 个' % count)
    v.para(32, y + 44, '已接入云端的相册。删除云端备份会取消该相册的接入，本地文件保留。', 12, 16, AUX, 'r', 296)
    if not expanded:
        ry = y + 16 + 24 + 4 + 32 + 12
        v.rrect(32, ry, 296, 40, fill=TONAL, rad=10)
        v.vm(48, ry + 20, '已接入 %d 个相册 · 占用 3.2 GB' % count, 14, TXT, 'm')
        i_down(v, 312, ry + 20, 20, PRI)
        return h
    ry = y + 16 + 24 + 4 + 32 + 12
    names = ['旅行 2024', '家庭合影', '设计素材', '旧手机备份']
    for i in range(rows):
        cy = ry + i * 65
        icon_tile(v, 32, cy + 10, 44, i_image, fill=PCONT, rad=12)
        v.vm(88, cy + 24, names[i], 14, TXT, 'r')
        v.vm(88, cy + 44, '%d 个项目' % (12 - i * 3), 12, AUX, 'r')
        i_chev(v, 320, cy + 32, 20, AUX)
        if i < rows - 1:
            divider(v, 88, cy + 64, 240)
    fy = ry + rows * 64 + (rows - 1)
    divider(v, 32, fy, 296)
    v.vm(32, fy + 28, '查看全部 %d 个相册' % count, 14, PRI, 'm')
    i_chev(v, 320, fy + 28, 20, PRI)
    return h


def theme_grid(v, x, y, w, th=92, gap=8, selected=0):
    cw = (w - gap * 2) / 3.0
    for i, (name, c1, c2, c3) in enumerate(PRESETS):
        col, row = i % 3, i // 3
        cx = x + col * (cw + gap)
        cy = y + row * (th + gap)
        sel = (i == selected)
        v.rrect(cx, cy, cw, th, fill=(mix(c1, SURF, 0.35) if sel else SURF), rad=12,
                border=(c3 if sel else BORDS), bw=(2 if sel else 1))
        bw_ = (cw - 24 - 8) / 3.0
        for j, cc in enumerate((c1, c2, c3)):
            v.rrect(cx + 12 + j * (bw_ + 4), cy + 12, bw_, 24, fill=cc, rad=4)
        v.vm(cx + cw / 2 - v.tl(name, 12, 'm') / 2, cy + 54, name, 12, TXT, 'm')
        if sel:
            i_check(v, cx + cw / 2, cy + 76, 16, c3)
    return (len(PRESETS) // 3 + 1) * th + ((len(PRESETS) // 3 + 1) - 1) * gap


def danger_card(v, y):
    x, w, h = 16, 328, 244
    card(v, x, y, w, h, fill=ERRBG, border=ERRBORD)
    i_warn(v, 42, y + 28, 20)
    v.vm(56, y + 28, '危险操作', 16, ERR, 'b')
    v.para(32, y + 44, '以下操作会移除云端数据或退出登录，每次都要二次确认。', 12, 16, ONERRBG, 'r', 264)
    ay = y + 88
    for i, (t, s_, btn) in enumerate([('删除云端备份', '12 个相册可逐个处理', '管理'),
                                     ('登出微软账户', '本地文件与相册不受影响', '登出')]):
        v.vm(32, ay + 22, t, 14, ONERRBG, 'm')
        v.vm(32, ay + 44, s_, 12, mix(ONERRBG, ERRBG, 0.72), 'r')
        btn_outlined(v, 264, ay + 12, 64, 40, btn, ERR)
        ay += 64 + 12
    return h


def compat_card(v, y):
    card(v, 16, y, 328, 120)
    v.vm(32, y + 28, '像素画兼容', 16, TXT, 'b')
    v.para(32, y + 44, '低于阈值的图片按最近邻放大，避免糊成一团。', 12, 16, AUX, 'r', 296)
    cx = 32
    for lab, sel in (('32 px', False), ('64 px', True), ('128 px', False)):
        cx += chip(v, cx, y + 72, lab, sel) + 8
    return 120


# ============================ 方案 A ============================
def a1():
    v = D()
    appbar(v, '设置')
    y = seclabel(v, 68, '账户与同步')
    card(v, 16, y, 328, 297)
    avatar(v, 64, y + 48, 32, 'Y')
    v.vm(112, y + 38, 'YuMo', 16, TXT, 'm')
    v.vm(112, y + 60, 'yumo@outlook.com', 12, AUX, 'r')
    sy = y + 96
    v.vm(32, sy + 10, 'Microsoft 存储', 14, TXT, 'm')
    v.vm(328 - v.tl('3.2 GB / 1 TB', 12, 'mono'), sy + 10, '3.2 GB / 1 TB', 12, AUX, 'mono')
    progress(v, 32, sy + 28, 296, 0.32)
    divider(v, 32, sy + 52, 296)
    ry = sy + 69
    v.vm(32, ry + 10, '自动同步', 14, TXT, 'm')
    v.para(32, ry + 20, '约每 15 分钟一次，打开 App 时补跑。', 12, 16, AUX, 'r', 232)
    sw(v, 276, ry + 4, True)
    btn_filled(v, 32, y + 165 + 12 + 56, 296, 48, '立即同步')
    y2 = y + 297 + 12
    cloud_media_card(v, y2, expanded=False)
    y3 = y2 + 128 + 12
    card(v, 16, y3, 328, 217)
    v.vm(32, y3 + 28, '外观与显示', 16, TXT, 'b')
    v.para(32, y3 + 44, '主题色影响全应用，切换立即生效。', 12, 16, AUX, 'r', 296)
    ty = y3 + 72
    for j, cc in enumerate(('#C3B1E1', '#F5B7B1', '#9B59B6')):
        v.rrect(32 + j * 36, ty, 28, 28, fill=cc, rad=7)
    v.vm(144, ty + 16, '薰衣草梦', 14, TXT, 'm')
    v.vm(144 + v.tl('薰衣草梦', 14, 'm') + 8, ty + 16, '浅色', 12, AUX, 'r')
    i_chev(v, 320, ty + 16, 20, AUX)
    divider(v, 32, ty + 44, 296)
    ry2 = ty + 61
    v.vm(32, ry2 + 10, '滚动条常驻', 14, TXT, 'm')
    v.para(32, ry2 + 20, '长列表右侧的快滚胶囊一直显示，不用等滚动才出现。', 12, 16, AUX, 'r', 220)
    sw(v, 276, ry2 + 4, False)
    y4 = y3 + 217 + 12
    card(v, 16, y4, 328, 120)
    v.vm(32, y4 + 28, '行为与排序', 16, TXT, 'b')
    v.para(32, y4 + 44, '随机排序模式与新增图片的插入位置。', 12, 16, AUX, 'r', 296)
    cx = 32
    for lab, sel in (('完全随机', True), ('时间相关性随机', False)):
        cx += chip(v, cx, y4 + 72, lab, sel) + 8
    v.save('A1-settings-top.png')


def a2():
    v = D()
    appbar(v, '设置')
    y = seclabel(v, 68, '云媒体')
    h = cloud_media_card(v, y, expanded=True, count=12)
    y2 = y + h + 16
    y3 = seclabel(v, y2, '行为与排序')
    card(v, 16, y3, 328, 120)
    v.vm(32, y3 + 28, '行为与排序', 16, TXT, 'b')
    v.para(32, y3 + 44, '随机排序模式与新增图片的插入位置。', 12, 16, AUX, 'r', 296)
    cx = 32
    for lab, sel in (('完全随机', True), ('时间相关性随机', False)):
        cx += chip(v, cx, y3 + 72, lab, sel) + 8
    y5 = seclabel(v, y3 + 120 + 16, '兼容与清理')
    compat_card(v, y5)
    y6 = seclabel(v, y5 + 120 + 16, '标签回收站')
    card(v, 16, y6, 328, 140)
    v.vm(32, y6 + 28, '标签回收站', 16, TXT, 'b')
    v.para(32, y6 + 44, '删除图片后标签关联保留一段时间，图片回来标签自动恢复。', 12, 16, AUX, 'r', 296)
    cx = 32
    for lab, sel in (('立即', False), ('3天', False), ('7天', True), ('30天', False)):
        cx += chip(v, cx, y6 + 92, lab, sel) + 8
    v.save('A2-cloud-media-many.png')


def a3():
    v = D()
    appbar(v, '设置')
    y = seclabel(v, 68, '云媒体')
    cloud_media_card(v, y, expanded=True, count=12)
    dim_overlay(v, 0.34)
    sy = 196
    v.rrect(0, sy, W, H - sy, fill=SURF, rad=28, corners=(True, True, False, False))
    v.rrect(164, sy + 12, 32, 4, fill=BORDS, rad=2)
    v.vm(24, sy + 48, '云媒体', 22, TXT, 'b')
    v.vm(24, sy + 74, '12 个已接入相册', 12, AUX, 'r')
    v.rect(0, sy + 90, W, 1, fill=BORD)
    names = ['旅行 2024', '家庭合影', '设计素材', '旧手机备份', '插画稿', '扫描件', '壁纸',
             '相机导出', '截图归档', '旧项目', '素材库', '临时上传']
    ry = sy + 90
    for i, n in enumerate(names):
        if ry + 72 > H:
            break
        icon_tile(v, 24, ry + 16, 40, i_image, fill=PCONT, rad=10)
        v.vm(76, ry + 30, n, 14, TXT, 'r')
        v.vm(76, ry + 50, '%d 个项目 · 云端' % (12 - i), 12, AUX, 'r')
        i_chev(v, 332, ry + 36, 20, AUX)
        if i < len(names) - 1:
            divider(v, 76, ry + 71, 260)
        ry += 72
    v.save('A3-cloud-media-sheet.png', fade=False)


def a4():
    v = D()
    appbar(v, '设置')
    y = seclabel(v, 68, '外观与显示')
    card(v, 16, y, 328, 369)
    v.vm(32, y + 28, '外观与显示', 16, TXT, 'b')
    v.para(32, y + 44, '主题色影响全应用，切换立即生效。', 12, 16, AUX, 'r', 296)
    theme_grid(v, 32, y + 72, 296, selected=0)
    divider(v, 32, y + 72 + 192 + 16, 296)
    ry = y + 72 + 192 + 33
    v.vm(32, ry + 10, '滚动条常驻', 14, TXT, 'm')
    v.para(32, ry + 20, '长列表右侧的快滚胶囊一直显示，不用等滚动才出现。', 12, 16, AUX, 'r', 220)
    sw(v, 276, ry + 4, False)
    y2 = y + 369 + 16
    y3 = seclabel(v, y2, '行为与排序')
    card(v, 16, y3, 328, 120)
    v.vm(32, y3 + 28, '行为与排序', 16, TXT, 'b')
    v.para(32, y3 + 44, '随机排序模式与新增图片的插入位置。', 12, 16, AUX, 'r', 296)
    cx = 32
    for lab, sel in (('完全随机', True), ('时间相关性随机', False)):
        cx += chip(v, cx, y3 + 72, lab, sel) + 8
    y5 = seclabel(v, y3 + 120 + 16, '兼容与清理')
    compat_card(v, y5)
    y6 = seclabel(v, y5 + 120 + 16, '标签回收站')
    card(v, 16, y6, 328, 140)
    v.vm(32, y6 + 28, '标签回收站', 16, TXT, 'b')
    v.para(32, y6 + 44, '删除图片后标签关联保留一段时间，图片回来标签自动恢复。', 12, 16, AUX, 'r', 296)
    cx = 32
    for lab, sel in (('立即', False), ('3天', False), ('7天', True), ('30天', False)):
        cx += chip(v, cx, y6 + 92, lab, sel) + 8
    v.save('A4-appearance-theme.png')


def a5():
    v = D()
    appbar(v, '设置')
    y = seclabel(v, 68, '兼容与清理')
    compat_card(v, y)
    y3 = seclabel(v, y + 120 + 16, '危险操作')
    danger_card(v, y3)
    ny = y3 + 244 + 12
    v.para(32, ny, '删除云端备份只会取消该相册与 OneDrive 的接入，本地文件保留。', 12, 16, AUX, 'r', 296)
    ay = ny + 48
    card(v, 16, ay, 328, 56)
    v.vm(32, ay + 28, '关于与许可', 14, TXT, 'm')
    i_chev(v, 320, ay + 28, 20, AUX)
    v.vm(16, ay + 80, 'YumoBox 1.1.7', 12, AUX, 'mono')
    v.save('A5-danger-zone.png')

# ============================ 方案 B ============================
def b_row(v, y, icon, title, sub, h=72, danger=False):
    icon_tile(v, 32, y + h / 2 - 20, 40, icon, fill=(ERRBG if danger else PCONT), rad=12)
    v.vm(84, y + 26, title, 16, (ERR if danger else TXT), 'm')
    v.vm(84, y + 48, sub, 12, AUX, 'r')
    i_chev(v, 320, y + h / 2, 20, AUX)


def b_list(v, y, items, danger=False):
    """items = [(icon, title, sub)]，返回卡片高度。"""
    h = len(items) * 72 + (len(items) - 1)
    card(v, 16, y, 328, h, fill=(ERRBG if danger else SURF), border=(ERRBORD if danger else BORD))
    for i, (ic, t, s_) in enumerate(items):
        b_row(v, y + i * 73, ic, t, s_, danger=danger)
        if i < len(items) - 1:
            divider(v, 84, y + i * 73 + 72, 244)
    return h


def b1():
    v = D()
    appbar(v, '设置')
    y = seclabel(v, 68, '账户')
    y = y + b_list(v, y, [(i_person, 'Microsoft 账户', '已登录 yumo@outlook.com')]) + 12
    y = seclabel(v, y, '同步与云媒体')
    y = y + b_list(v, y, [(i_sync, '云端同步', '自动同步已开启 · 上次 3 分钟前'),
                          (i_image, '云媒体', '12 个相册 · 占用 3.2 GB')]) + 12
    y = seclabel(v, y, '外观与体验')
    y = y + b_list(v, y, [(i_palette, '外观主题', '薰衣草梦 · 浅色'),
                          (i_grid, '排序与行为', '完全随机 · 新增在顶部'),
                          (i_trash, '兼容与回收站', '阈值 64 px · 标签保留 7 天')]) + 12
    y = seclabel(v, y, '危险操作')
    y = y + b_list(v, y, [(i_logout, '登出与云端备份', '需二次确认')], danger=True) + 16
    v.vm(16, y, 'YumoBox 1.1.7', 12, AUX, 'mono')
    v.save('B1-settings-index.png')


def b2():
    v = D()
    appbar(v, '云媒体')
    card(v, 16, 68, 328, 72)
    v.para(32, 84, '已接入 OneDrive。删除云端备份＝取消该相册的接入，本地文件保留。', 12, 16, AUX, 'r', 296)
    y = seclabel(v, 152, '已接入 12 个相册')
    names = ['旅行 2024', '家庭合影', '设计素材', '旧手机备份', '插画稿', '扫描件', '壁纸',
             '相机导出', '截图归档', '旧项目', '素材库', '临时上传']
    h = len(names) * 72 + (len(names) - 1)
    card(v, 16, y, 328, h)
    for i, n in enumerate(names):
        ry = y + i * 73
        icon_tile(v, 32, ry + 14, 44, i_image, fill=PCONT, rad=12)
        v.vm(88, ry + 26, n, 14, TXT, 'r')
        v.vm(88, ry + 48, '%d 个项目' % (12 - i), 12, AUX, 'r')
        i_chev(v, 320, ry + 36, 20, AUX)
        if i < len(names) - 1:
            divider(v, 88, ry + 72, 240)
    v.save('B2-cloud-media-page.png')


def b3():
    v = D()
    appbar(v, '外观主题')
    card(v, 16, 68, 328, 92)
    for j, cc in enumerate(('#C3B1E1', '#F5B7B1', '#9B59B6')):
        v.rrect(32 + j * 44, 84, 36, 36, fill=cc, rad=8)
    v.vm(168, 96, '薰衣草梦', 16, TXT, 'm')
    v.vm(168, 118, '当前主题 · 浅色', 12, AUX, 'r')
    card(v, 16, 172, 328, 216)
    theme_grid(v, 32, 184, 296, selected=0)
    card(v, 16, 400, 328, 72)
    v.vm(32, 420, '滚动条常驻', 14, TXT, 'm')
    v.vm(32, 446, '长列表右侧快滚胶囊一直显示', 12, AUX, 'r')
    sw(v, 276, 420, False)
    card(v, 16, 488, 328, 128)
    v.vm(32, 512, '预览', 14, TXT, 'm')
    btn_filled(v, 32, 528, 104, 40, '示例按钮', sp=14)
    chip(v, 148, 532, '示例标签', True)
    v.vm(32, 596, '主题切换立即生效，并会随云端同步带到其他设备。', 12, AUX, 'r')
    v.save('B3-appearance-page.png')


def b4():
    v = D()
    appbar(v, '云端同步')
    card(v, 16, 68, 328, 76)
    v.para(32, 84, '把本地标签、标签组、回收站、水印与核心配置和 OneDrive 双向同步；两边都改时以修改时间较新的一方为准。',
           12, 16, AUX, 'r', 296)
    card(v, 16, 156, 328, 88)
    v.vm(32, 180, '自动同步', 14, TXT, 'm')
    v.para(32, 194, '约每 15 分钟自动同步一次，打开 App 时补跑。', 12, 16, AUX, 'r', 220)
    sw(v, 276, 174, True)
    btn_filled(v, 16, 256, 328, 48, '立即同步')
    card(v, 16, 316, 328, 100)
    v.vm(32, 336, '正在同步', 14, TXT, 'm')
    v.vm(328 - v.tl('第 3/12', 12, 'm'), 336, '第 3/12', 12, PRI, 'm')
    v.vm(32, 358, 'labels.json', 12, AUX, 'r')
    progress(v, 32, 378, 296, 0.25)
    v.vm(32, 400, '上传 2 · 下载 1 · 失败 0', 12, AUX, 'r')
    card(v, 16, 428, 328, 116, fill=ERRBG, border=ERRBORD)
    v.vm(32, 448, '2 个文件同步失败', 14, ERR, 'm')
    v.vm(32, 470, 'media_index.json、watermark.png', 12, ONERRBG, 'r')
    btn_outlined(v, 32, 484, 116, 40, '重试这 2 个', ERR)
    v.para(16, 560, '上次成功：今天 09:12', 12, 16, AUX, 'r', 328)
    card(v, 16, 592, 328, 168)
    v.vm(32, 616, '同步内容', 14, TXT, 'm')
    for i, t in enumerate(['标签与标签组', '回收站', '水印', '核心配置', '云端相册清单']):
        v.vm(32, 644 + i * 22, '· ' + t, 12, AUX, 'r')
    v.save('B4-sync-page.png')


def b5():
    v = D()
    appbar(v, '危险操作')
    card(v, 16, 68, 328, 72)
    v.para(32, 84, '这里只有两件事：取消某相册的云端接入、退出微软账户。两者都会先弹确认。', 12, 16, AUX, 'r', 296)
    danger_card(v, 152)
    v.para(32, 408, '删除云端备份只会取消该相册与 OneDrive 的接入，本地文件保留。', 12, 16, AUX, 'r', 296)
    dim_overlay(v, 0.34)
    dialog(v, '登出微软账户？', '将退出当前账户，云端相册与同步会停止。本地文件与相册不受影响。', '登出', '取消')
    v.save('B5-danger-zone-page.png', fade=False)


def main():
    for f in (a1, a2, a3, a4, a5, b1, b2, b3, b4, b5):
        f()


if __name__ == '__main__':
    main()



