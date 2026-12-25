#!/usr/bin/env python3
"""產生 FoilaRPG 技能圖示（32x32 像素圖，統一風格）。

用法（在 repo 根目錄）：python3 -I tools/skill-icons/make_icons.py
輸出：tools/skill-icons/textures/<技能 id>.png、mode_item.png、empty_slot.png，以及 preview.png（全部排成一張）。
需要 Pillow。圖全部由這支程式畫出來（沒有用任何外部素材）；想自己改圖就直接改 textures/ 裡的 PNG，
再用 tools/SkillIconPack.java 打包，不用再跑這支程式。

風格：
- 外框顏色 = 職業（戰士紅、遊俠綠、法師藍、祭司金；進階職業用相近的色）。
- 主動技能方框；被動技能外框內多一圈銀色細線；終極技能金框加四角寶石。
- 中間圖案（劍、盾、箭、火焰、雪花……）代表技能效果，1 像素深色描邊。
"""
import math
import os
import sys

from PIL import Image, ImageDraw, ImageFilter

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, "textures")
S = 32

CLASS_COLORS = {
    "warrior": (178, 48, 40), "guardian": (90, 112, 140), "berserker": (120, 20, 30),
    "ranger": (52, 140, 64), "sniper": (30, 128, 120), "trapper": (120, 100, 40),
    "mage": (52, 84, 190), "elementalist": (200, 100, 30), "chronomancer": (40, 160, 190),
    "priest": (200, 160, 50), "cleric": (220, 200, 120), "hexer": (110, 50, 140),
}

# 調色盤
RED = (220, 60, 50); DRED = (140, 20, 30); ORANGE = (240, 140, 40); YELLOW = (250, 220, 80)
GOLD = (240, 190, 60); WHITE = (240, 240, 235); STEEL = (190, 200, 210); IRON = (140, 150, 160)
BROWN = (130, 85, 45); GREEN = (80, 190, 80); LGREEN = (160, 230, 120); POISON = (130, 210, 60)
ICE = (170, 225, 255); BLUE = (70, 130, 240); CYAN = (90, 220, 230); PURPLE = (170, 90, 230)
PINK = (240, 120, 160); TEAL = (60, 190, 170); GRAY = (150, 150, 150)


def shade(c, f):
    return tuple(max(0, min(255, int(v * f))) for v in c)


# ---------- 圖案（畫在透明圖層上） ----------

def g_sword(d, c=STEEL, h=BROWN, flip=False):
    pts = [(23, 6), (26, 6), (26, 9), (14, 21), (11, 18)]
    if flip:
        pts = [(S - 1 - x, y) for x, y in pts]
    d.polygon(pts, fill=c)
    line = [(24, 8), (13, 19)] if not flip else [(7, 8), (18, 19)]
    d.line(line, fill=shade(c, 1.25))
    if not flip:
        d.line([(9, 16), (16, 23)], fill=GOLD, width=2)
        d.line([(12, 20), (7, 25)], fill=h, width=2)
        d.rectangle([5, 25, 6, 26], fill=GOLD)
    else:
        d.line([(22, 16), (15, 23)], fill=GOLD, width=2)
        d.line([(19, 20), (24, 25)], fill=h, width=2)
        d.rectangle([25, 25, 26, 26], fill=GOLD)


def g_crossed(d, c=STEEL):
    g_sword(d, c)
    g_sword(d, c, flip=True)


def g_shield(d, c=STEEL, e=RED):
    d.polygon([(8, 7), (24, 7), (24, 16), (16, 26), (8, 16)], fill=c)
    d.polygon([(10, 9), (22, 9), (22, 15), (16, 23), (10, 15)], fill=shade(c, 0.8))
    d.rectangle([15, 10, 17, 21], fill=e)
    d.rectangle([11, 13, 21, 15], fill=e)


def g_axe(d, c=STEEL, h=BROWN):
    d.line([(9, 25), (21, 8)], fill=h, width=3)
    d.pieslice([12, 4, 28, 20], 200, 380, fill=c)
    d.pieslice([15, 7, 25, 17], 200, 380, fill=shade(c, 1.2))


def g_hammer(d, c=IRON, h=BROWN):
    d.line([(10, 25), (19, 13)], fill=h, width=3)
    d.polygon([(13, 9), (20, 4), (27, 13), (20, 18)], fill=c)
    d.line([(14, 9), (20, 5)], fill=shade(c, 1.3))


def g_arrow(d, c=STEEL, s=BROWN, f=WHITE, ang=-45, cx=16, cy=16, length=20):
    a = math.radians(ang)
    dx, dy = math.cos(a), math.sin(a)
    x0, y0 = cx - dx * length / 2, cy - dy * length / 2
    x1, y1 = cx + dx * length / 2, cy + dy * length / 2
    d.line([(x0, y0), (x1, y1)], fill=s, width=2)
    px, py = -dy, dx
    d.polygon([(x1 + dx * 4, y1 + dy * 4), (x1 + px * 3, y1 + py * 3), (x1 - px * 3, y1 - py * 3)], fill=c)
    for k in (0, 2):
        bx, by = x0 + dx * k, y0 + dy * k
        d.line([(bx, by), (bx - dx * 3 + px * 3, by - dy * 3 + py * 3)], fill=f)
        d.line([(bx, by), (bx - dx * 3 - px * 3, by - dy * 3 - py * 3)], fill=f)


def g_multi(d, c=STEEL, s=BROWN):
    for cx in (9, 16, 23):
        g_arrow(d, c, s, WHITE, ang=90, cx=cx, cy=15 + (cx == 16) * 2, length=14)


def g_bow(d, c=BROWN, s=WHITE):
    d.arc([6, 4, 26, 28], 290, 70, fill=c, width=3)
    d.line([(22, 6), (22, 26)], fill=s)
    g_arrow(d, STEEL, (200, 170, 110), WHITE, ang=0, cx=16, cy=16, length=16)


def g_flame(d, c=ORANGE, inner=YELLOW, core=WHITE):
    d.polygon([(16, 3), (24, 14), (25, 20), (21, 26), (11, 26), (7, 20), (9, 13), (12, 16)], fill=c)
    d.polygon([(16, 10), (21, 18), (19, 24), (13, 24), (11, 19)], fill=inner)
    d.polygon([(16, 16), (18, 21), (16, 24), (14, 21)], fill=core)


def g_snow(d, c=ICE):
    for ang in (90, 30, -30):
        a = math.radians(ang)
        dx, dy = math.cos(a) * 11, math.sin(a) * 11
        d.line([(16 - dx, 16 - dy), (16 + dx, 16 + dy)], fill=c, width=2)
        for sgn in (1, -1):
            ex, ey = 16 + sgn * dx * 0.65, 16 + sgn * dy * 0.65
            px, py = -math.sin(a) * 3, math.cos(a) * 3
            d.line([(ex + px, ey + py), (16 + sgn * dx * 0.85, 16 + sgn * dy * 0.85)], fill=WHITE)
            d.line([(ex - px, ey - py), (16 + sgn * dx * 0.85, 16 + sgn * dy * 0.85)], fill=WHITE)
    d.rectangle([15, 15, 17, 17], fill=WHITE)


def g_bolt(d, c=YELLOW):
    d.polygon([(19, 3), (9, 17), (15, 17), (12, 29), (24, 13), (17, 13), (21, 3)], fill=c)
    d.line([(19, 4), (11, 16)], fill=WHITE)


def g_burst(d, c=ORANGE, inner=YELLOW, n=8):
    pts = []
    for i in range(n * 2):
        r = 13 if i % 2 == 0 else 6
        a = math.pi * i / n - math.pi / 2
        pts.append((16 + r * math.cos(a), 16 + r * math.sin(a)))
    d.polygon(pts, fill=c)
    d.ellipse([12, 12, 20, 20], fill=inner)


def g_cross(d, c=GREEN):
    d.rectangle([13, 6, 19, 26], fill=c)
    d.rectangle([6, 13, 26, 19], fill=c)
    d.line([(14, 7), (14, 25)], fill=shade(c, 1.35))
    d.line([(7, 14), (25, 14)], fill=shade(c, 1.35))


def g_heart(d, c=PINK):
    d.ellipse([6, 7, 17, 18], fill=c)
    d.ellipse([15, 7, 26, 18], fill=c)
    d.polygon([(7, 15), (25, 15), (16, 26)], fill=c)
    d.ellipse([9, 9, 12, 12], fill=WHITE)


def g_eye(d, c=WHITE, iris=GREEN):
    d.ellipse([4, 10, 28, 22], fill=c)
    d.ellipse([11, 10, 21, 22], fill=iris)
    d.ellipse([14, 13, 18, 19], fill=(20, 20, 20))
    d.point((15, 13), fill=WHITE)


def g_skull(d, c=WHITE):
    d.ellipse([7, 5, 25, 21], fill=c)
    d.rectangle([11, 18, 21, 25], fill=c)
    d.ellipse([10, 11, 14, 16], fill=(20, 20, 20))
    d.ellipse([18, 11, 22, 16], fill=(20, 20, 20))
    d.polygon([(16, 16), (15, 19), (17, 19)], fill=(20, 20, 20))
    for x in (13, 16, 19):
        d.line([(x, 22), (x, 25)], fill=(60, 60, 60))


def g_hourglass(d, c=GOLD, sand=YELLOW):
    d.rectangle([8, 4, 24, 6], fill=c)
    d.rectangle([8, 26, 24, 28], fill=c)
    d.polygon([(10, 7), (22, 7), (17, 16), (22, 25), (10, 25), (15, 16)], fill=(200, 230, 255))
    d.polygon([(12, 8), (20, 8), (16, 14)], fill=sand)
    d.polygon([(16, 19), (21, 24), (11, 24)], fill=sand)


def g_clock(d, c=CYAN):
    d.ellipse([5, 5, 27, 27], fill=c)
    d.ellipse([8, 8, 24, 24], fill=WHITE)
    d.line([(16, 16), (16, 10)], fill=(30, 30, 30), width=2)
    d.line([(16, 16), (21, 18)], fill=(30, 30, 30), width=2)


def g_swirl(d, c=WHITE):
    for i in range(3):
        r = 12 - i * 4
        d.arc([16 - r, 16 - r, 16 + r, 16 + r], i * 120, i * 120 + 250, fill=c, width=2)


def g_dash(d, c=WHITE):
    for x in (6, 13, 20):
        d.line([(x, 8), (x + 6, 16), (x, 24)], fill=c, width=3)


def g_up(d, c=ORANGE):
    for y in (8, 15, 22):
        d.line([(8, y + 5), (16, y - 2), (24, y + 5)], fill=c, width=3)


def g_drop(d, c=RED):
    d.polygon([(16, 4), (24, 17), (8, 17)], fill=c)
    d.ellipse([8, 11, 24, 27], fill=c)
    d.ellipse([11, 16, 14, 20], fill=WHITE)


def g_trap(d, c=IRON):
    # 張開的捕獸夾：下顎是碗形、上顎往後掀，兩排鋸齒
    d.chord([5, 8, 27, 28], 0, 180, fill=c)
    d.chord([8, 11, 24, 25], 0, 180, fill=shade(c, 0.6))
    for x in range(7, 25, 4):
        d.polygon([(x, 18), (x + 2, 12), (x + 4, 18)], fill=WHITE)
    d.arc([5, 2, 27, 18], 200, 340, fill=c, width=3)
    for x in range(9, 23, 4):
        d.polygon([(x, 6), (x + 2, 11), (x + 4, 6)], fill=WHITE)
    d.line([(27, 18), (30, 24)], fill=GRAY)


def g_crack(d, c=BROWN):
    d.rectangle([3, 18, 29, 27], fill=c)
    d.rectangle([3, 18, 29, 19], fill=(110, 170, 70))
    d.line([(16, 18), (13, 21), (17, 23), (14, 27)], fill=ORANGE, width=2)
    d.line([(6, 10), (10, 14)], fill=WHITE)
    d.line([(26, 10), (22, 14)], fill=WHITE)
    d.line([(16, 5), (16, 12)], fill=WHITE)


def g_meteor(d, c=ORANGE):
    for k in range(4):
        d.line([(4 + k * 2, 4 + k), (18, 18)], fill=shade(YELLOW, 1 - k * 0.15), width=2)
    d.ellipse([14, 14, 27, 27], fill=c)
    d.ellipse([17, 17, 21, 21], fill=YELLOW)


def g_cloud(d, c=WHITE, flake=ICE):
    d.ellipse([5, 6, 17, 16], fill=c)
    d.ellipse([13, 3, 27, 15], fill=c)
    d.rectangle([7, 11, 25, 16], fill=c)
    for x, y in ((8, 20), (15, 23), (22, 19), (11, 27), (20, 27)):
        d.line([(x - 2, y), (x + 2, y)], fill=flake)
        d.line([(x, y - 2), (x, y + 2)], fill=flake)


def g_target(d, c=RED):
    d.ellipse([5, 5, 27, 27], outline=c, width=2)
    d.ellipse([11, 11, 21, 21], outline=WHITE, width=2)
    d.line([(16, 3), (16, 29)], fill=c, width=1)
    d.line([(3, 16), (29, 16)], fill=c, width=1)
    d.rectangle([15, 15, 17, 17], fill=c)


def g_feather(d, c=WHITE):
    d.polygon([(25, 4), (28, 7), (14, 23), (8, 22), (9, 17)], fill=c)
    d.line([(26, 6), (6, 26)], fill=GRAY, width=1)
    for k in range(4):
        d.line([(21 - k * 4, 9 + k * 4), (18 - k * 4, 9 + k * 4)], fill=shade(c, 0.8))


def g_rune(d, c=PURPLE):
    d.ellipse([4, 4, 28, 28], outline=c, width=2)
    d.polygon([(16, 7), (25, 22), (7, 22)], outline=WHITE)
    d.polygon([(16, 25), (7, 10), (25, 10)], outline=c)
    d.rectangle([15, 15, 17, 17], fill=WHITE)


def g_sun(d, c=GOLD):
    for i in range(12):
        a = math.pi * i / 6
        d.line([(16 + 8 * math.cos(a), 16 + 8 * math.sin(a)), (16 + 13 * math.cos(a), 16 + 13 * math.sin(a))],
               fill=YELLOW if i % 2 else c, width=2)
    d.ellipse([9, 9, 23, 23], fill=c)
    d.ellipse([12, 11, 16, 15], fill=WHITE)


def g_sparkle(d, c=GOLD):
    for (x, y, r) in ((14, 14, 9), (24, 23, 5), (8, 25, 3)):
        d.polygon([(x, y - r), (x + r // 3, y - r // 3), (x + r, y), (x + r // 3, y + r // 3), (x, y + r),
                   (x - r // 3, y + r // 3), (x - r, y), (x - r // 3, y - r // 3)], fill=c)
    d.point((14, 14), fill=WHITE)


def g_book(d, c=PURPLE, page=(235, 225, 200)):
    d.polygon([(4, 9), (16, 12), (16, 27), (4, 24)], fill=page)
    d.polygon([(28, 9), (16, 12), (16, 27), (28, 24)], fill=shade(page, 0.9))
    d.line([(16, 12), (16, 27)], fill=c, width=2)
    for k in range(3):
        d.line([(6, 14 + k * 3), (13, 16 + k * 3)], fill=c)
        d.line([(19, 16 + k * 3), (26, 14 + k * 3)], fill=c)


def g_potion(d, c=GREEN):
    d.rectangle([13, 4, 19, 10], fill=(220, 230, 240))
    d.rectangle([12, 3, 20, 5], fill=BROWN)
    d.ellipse([7, 9, 25, 27], fill=(220, 230, 240))
    d.chord([8, 10, 24, 26], 10, 170, fill=c)
    d.point((11, 14), fill=WHITE)


def g_leaf(d, c=GREEN):
    d.polygon([(6, 26), (8, 14), (16, 6), (26, 5), (25, 15), (18, 23)], fill=c)
    d.line([(6, 26), (22, 9)], fill=shade(c, 0.6), width=1)
    for k in range(3):
        d.line([(10 + k * 4, 22 - k * 4), (10 + k * 4, 17 - k * 4)], fill=shade(c, 0.6))


def g_chest(d, c=IRON):
    d.polygon([(6, 7), (12, 5), (16, 8), (20, 5), (26, 7), (26, 14), (23, 15), (23, 27), (9, 27), (9, 15), (6, 14)],
              fill=c)
    d.line([(16, 9), (16, 26)], fill=shade(c, 0.7))
    d.line([(11, 12), (21, 12)], fill=shade(c, 1.3))


def g_waves(d, c=YELLOW):
    d.polygon([(4, 12), (10, 12), (15, 7), (15, 25), (10, 20), (4, 20)], fill=GRAY)
    for k, r in enumerate((5, 9, 13)):
        d.arc([16 - r + 2, 16 - r, 16 + r + 2, 16 + r], 300, 60, fill=c, width=2)


def g_gem(d, c=CYAN):
    d.polygon([(16, 4), (26, 12), (16, 28), (6, 12)], fill=c)
    d.polygon([(16, 4), (21, 12), (16, 28), (11, 12)], fill=shade(c, 1.3))
    d.line([(6, 12), (26, 12)], fill=WHITE)


def g_crescent(d, c=PURPLE):
    d.ellipse([5, 5, 27, 27], fill=c)
    d.ellipse([11, 3, 31, 23], fill=(0, 0, 0, 0))
    d.ellipse([16, 13, 22, 19], fill=POISON)
    d.point((19, 16), fill=(20, 20, 20))


def g_chain(d, c=CYAN):
    g_bolt(d, c)
    d.ellipse([3, 20, 9, 26], outline=WHITE)
    d.ellipse([23, 6, 29, 12], outline=WHITE)


def g_ghost(d, c=(200, 180, 255)):
    g_crossed(d, c)
    g_dash(d, (255, 255, 255, 120))


def g_mode(d):
    g_book(d, GOLD, (245, 235, 210))
    g_sparkle_small(d)


def g_sparkle_small(d):
    for x, y in ((8, 6), (24, 5), (16, 3)):
        d.line([(x - 2, y), (x + 2, y)], fill=YELLOW)
        d.line([(x, y - 2), (x, y + 2)], fill=YELLOW)


def g_empty(d):
    for i in range(6, 27, 4):
        d.point((i, 6), fill=GRAY); d.point((i, 26), fill=GRAY)
        d.point((6, i), fill=GRAY); d.point((26, i), fill=GRAY)
    d.rectangle([15, 11, 17, 21], fill=GRAY)
    d.rectangle([11, 15, 21, 17], fill=GRAY)


GLYPHS = {
    "sword": g_sword, "crossed": g_crossed, "shield": g_shield, "axe": g_axe, "hammer": g_hammer,
    "arrow": lambda d, c=STEEL: g_arrow(d, c), "multi": g_multi, "bow": g_bow, "flame": g_flame, "snow": g_snow,
    "bolt": g_bolt, "burst": g_burst, "cross": g_cross, "heart": g_heart, "eye": g_eye, "skull": g_skull,
    "hourglass": g_hourglass, "clock": g_clock, "swirl": g_swirl, "dash": g_dash, "up": g_up, "drop": g_drop,
    "trap": g_trap, "crack": g_crack, "meteor": g_meteor, "cloud": g_cloud, "target": g_target,
    "feather": g_feather, "rune": g_rune, "sun": g_sun, "sparkle": g_sparkle, "book": g_book, "potion": g_potion,
    "leaf": g_leaf, "chest": g_chest, "waves": g_waves, "gem": g_gem, "crescent": g_crescent, "chain": g_chain,
    "ghost": g_ghost,
}

# 技能 → (圖案, 主色, 背景色調)
SKILLS = {
    "iron_skin": ("chest", IRON, (60, 60, 70)), "shield_wall": ("shield", STEEL, (70, 40, 40)),
    "taunt_roar": ("waves", ORANGE, (80, 30, 20)), "fortitude": ("chest", GOLD, (70, 50, 30)),
    "last_stand": ("heart", RED, (50, 10, 10)), "aegis": ("shield", GOLD, (90, 70, 20)),
    "berserk": ("drop", RED, (60, 10, 10)), "whirlwind": ("swirl", WHITE, (90, 30, 30)),
    "bloodlust": ("drop", DRED, (90, 20, 20)), "frenzy": ("up", ORANGE, (80, 30, 10)),
    "rampage": ("burst", RED, (70, 20, 10)), "bladestorm": ("crossed", STEEL, (100, 40, 20)),
    "heavy_strike": ("hammer", IRON, (70, 40, 30)), "weapon_mastery": ("sword", GOLD, (60, 40, 20)),
    "charge": ("dash", WHITE, (90, 40, 20)), "sunder": ("axe", STEEL, (70, 30, 30)),
    "executioner": ("skull", WHITE, (40, 10, 10)), "earthshatter": ("crack", BROWN, (60, 40, 20)),
    "bulwark": ("shield", (160, 180, 210), (30, 40, 60)), "retaliation": ("crossed", (170, 190, 220), (30, 40, 70)),
    "blood_rage": ("drop", (200, 20, 40), (40, 0, 10)), "reckless_strike": ("axe", (220, 90, 90), (50, 0, 10)),
    "eagle_eye": ("eye", WHITE, (30, 60, 40)), "power_shot": ("arrow", STEEL, (30, 70, 40)),
    "piercing": ("arrow", WHITE, (40, 50, 40)), "volley": ("multi", STEEL, (30, 70, 40)),
    "deadeye": ("target", RED, (30, 50, 30)), "arrow_rain": ("multi", GOLD, (60, 70, 20)),
    "snare_trap": ("trap", IRON, (50, 50, 30)), "herbalism": ("leaf", GREEN, (30, 60, 30)),
    "venom_shot": ("drop", POISON, (30, 60, 20)), "hunters_mark": ("target", ORANGE, (60, 40, 20)),
    "trapper_instinct": ("eye", LGREEN, (40, 50, 30)), "explosive_trap": ("burst", ORANGE, (70, 40, 10)),
    "light_step": ("feather", WHITE, (30, 70, 60)), "roll": ("dash", LGREEN, (30, 60, 40)),
    "wind_walk": ("swirl", LGREEN, (30, 70, 60)), "acrobat": ("feather", LGREEN, (40, 60, 40)),
    "quick_draw": ("bow", BROWN, (40, 60, 30)), "phantom_strikes": ("ghost", (200, 180, 255), (40, 30, 70)),
    "steady_aim": ("target", TEAL, (20, 60, 60)), "headshot": ("skull", TEAL, (20, 50, 50)),
    "trap_mastery": ("trap", GOLD, (70, 60, 20)), "bear_trap": ("trap", IRON, (60, 40, 20)),
    "fireball": ("flame", ORANGE, (80, 30, 10)), "ignite": ("burst", ORANGE, (70, 20, 10)),
    "flame_wave": ("waves", ORANGE, (90, 30, 10)), "pyromancy": ("flame", GOLD, (60, 30, 10)),
    "combustion": ("burst", RED, (90, 20, 10)), "meteor": ("meteor", ORANGE, (60, 20, 40)),
    "frost_bolt": ("arrow", ICE, (20, 40, 80)), "frost_armor": ("chest", ICE, (30, 50, 80)),
    "frost_nova": ("snow", ICE, (20, 40, 90)), "ice_barrier": ("shield", ICE, (30, 50, 90)),
    "permafrost": ("snow", BLUE, (20, 30, 60)), "blizzard": ("cloud", WHITE, (30, 50, 100)),
    "blink": ("dash", PURPLE, (40, 20, 70)), "arcane_mind": ("rune", PURPLE, (40, 20, 70)),
    "arcane_missiles": ("burst", PURPLE, (40, 20, 80)), "mana_shield": ("shield", (150, 120, 240), (40, 30, 80)),
    "focus": ("gem", CYAN, (30, 30, 70)), "time_warp": ("hourglass", GOLD, (40, 30, 80)),
    "elemental_mastery": ("gem", ORANGE, (70, 40, 20)), "chain_lightning": ("chain", YELLOW, (60, 40, 20)),
    "temporal_flux": ("clock", CYAN, (20, 50, 70)), "stasis": ("hourglass", CYAN, (20, 50, 70)),
    "heal": ("cross", GREEN, (60, 50, 20)), "devotion": ("sun", GOLD, (70, 50, 20)),
    "renew": ("heart", PINK, (70, 50, 30)), "purify": ("drop", ICE, (50, 50, 60)),
    "grace": ("feather", GOLD, (70, 60, 30)), "sanctuary": ("sun", YELLOW, (90, 70, 20)),
    "blessing": ("sparkle", GOLD, (60, 50, 30)), "inner_fire": ("flame", WHITE, (70, 50, 20)),
    "holy_shield": ("shield", GOLD, (70, 60, 30)), "fortify": ("chest", GOLD, (60, 50, 30)),
    "steadfast": ("up", GOLD, (60, 50, 20)), "divine_intervention": ("cross", GOLD, (90, 70, 20)),
    "smite": ("bolt", YELLOW, (70, 60, 20)), "zeal": ("burst", GOLD, (70, 50, 20)),
    "holy_fire": ("flame", YELLOW, (80, 50, 10)), "penance": ("book", GOLD, (60, 40, 20)),
    "wrath": ("bolt", RED, (70, 30, 10)), "judgement": ("hammer", GOLD, (90, 70, 20)),
    "sacred_light": ("sun", WHITE, (80, 70, 40)), "mass_heal": ("heart", LGREEN, (70, 60, 30)),
    "curse_lore": ("book", PURPLE, (40, 20, 50)), "hex": ("crescent", PURPLE, (30, 10, 40)),
}


def background(base):
    img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    px = img.load()
    for y in range(S):
        for x in range(S):
            dist = math.hypot(x - 15.5, y - 13) / 22
            f = 1.5 - min(1.0, dist) * 0.9
            px[x, y] = shade(base, f) + (255,)
    return img


def frame(img, color, kind):
    d = ImageDraw.Draw(img)
    if kind == "ultimate":
        color = GOLD
    light, dark = shade(color, 1.35), shade(color, 0.55)
    d.rectangle([0, 0, S - 1, S - 1], outline=(20, 15, 15))
    d.line([(1, 1), (S - 2, 1)], fill=light); d.line([(1, 1), (1, S - 2)], fill=light)
    d.line([(1, S - 2), (S - 2, S - 2)], fill=dark); d.line([(S - 2, 1), (S - 2, S - 2)], fill=dark)
    d.rectangle([2, 2, S - 3, S - 3], outline=color)
    if kind == "passive":
        d.rectangle([3, 3, S - 4, S - 4], outline=(200, 205, 215))
    if kind == "ultimate":
        for x, y in ((2, 2), (S - 5, 2), (2, S - 5), (S - 5, S - 5)):
            d.rectangle([x, y, x + 2, y + 2], fill=(230, 60, 90))
            d.point((x, y), fill=WHITE)
    # 四角圓角
    for x, y in ((0, 0), (S - 1, 0), (0, S - 1), (S - 1, S - 1)):
        img.putpixel((x, y), (0, 0, 0, 0))


def glyph_layer(fn, color):
    layer = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    try:
        fn(d, color)
    except TypeError:
        fn(d)
    alpha = layer.split()[3].point(lambda a: 255 if a > 0 else 0)
    outline = alpha.filter(ImageFilter.MaxFilter(3))
    out = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    out.paste((18, 14, 22, 255), (0, 0), outline)
    out.alpha_composite(layer)
    return out


def icon(glyph, color, bg, frame_color, kind):
    img = background(bg)
    g = glyph_layer(GLYPHS[glyph] if isinstance(glyph, str) else glyph, color)
    # 圖案只畫在框內
    inner = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    inner.paste(g.crop((3, 3, S - 3, S - 3)), (3, 3))
    img.alpha_composite(inner)
    frame(img, frame_color, kind)
    return img


def main():
    try:
        import yaml
    except ImportError:
        print("需要 PyYAML 讀 skills.yml", file=sys.stderr)
        return 1
    root = os.path.abspath(os.path.join(HERE, "..", ".."))
    with open(os.path.join(root, "src", "main", "resources", "skills.yml"), encoding="utf-8") as f:
        skills = yaml.safe_load(f)["skills"]
    missing = [k for k in skills if k not in SKILLS]
    if missing:
        print("沒有設計的技能：" + ", ".join(missing), file=sys.stderr)
        return 1
    os.makedirs(OUT, exist_ok=True)
    tiles = []
    for sid, sk in skills.items():
        glyph, color, bg = SKILLS[sid]
        kind = {"passive": "passive", "ultimate": "ultimate"}.get(sk.get("type"), "active")
        img = icon(glyph, color, bg, CLASS_COLORS.get(sk.get("class"), GRAY), kind)
        img.save(os.path.join(OUT, sid + ".png"))
        tiles.append(img)
    mode = icon(g_mode, GOLD, (60, 30, 80), (150, 100, 220), "ultimate")
    mode.save(os.path.join(OUT, "mode_item.png"))
    empty = icon(g_empty, GRAY, (25, 25, 30), (70, 70, 80), "active")
    empty.save(os.path.join(OUT, "empty_slot.png"))
    tiles = [mode, empty] + tiles
    cols = 10
    rows = (len(tiles) + cols - 1) // cols
    scale = 4
    sheet = Image.new("RGBA", (cols * (S + 2) * scale, rows * (S + 2) * scale), (40, 40, 40, 255))
    for i, t in enumerate(tiles):
        big = t.resize((S * scale, S * scale), Image.NEAREST)
        sheet.alpha_composite(big, ((i % cols) * (S + 2) * scale, (i // cols) * (S + 2) * scale))
    sheet.save(os.path.join(HERE, "preview.png"))
    print("產生 %d 張圖示到 %s" % (len(tiles), OUT))
    return 0


if __name__ == "__main__":
    sys.exit(main())
