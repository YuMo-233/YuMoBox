#!/usr/bin/env python3
"""
滚动空白块量化：把截屏按相册网格切片，统计"空白块"占比。

判据（沿用本项目既有口径）：
  一个格子被判为空白 = 该块像素亮度标准差 pstdev < 12 且 平均亮度 mean > 180
  即"几乎纯色、且偏亮"的浅色块 —— 正是加载中占位/LowRes 缺失时用户看到的"白一下"。

用法：
  # 统计一个目录（或若干个）下所有 png
  python scripts/measure_blank_ratio.py docs/debug_shots/perf_lock/slowrun1
  # 多目录汇总（每次运行一个目录 = 一次采样）
  python scripts/measure_blank_ratio.py shot/a shot/b shot/c shot/d shot/e

可选参数：
  --cols 4        列数（相册网格列数）
  --rows 6        行数
  --top 140       顶部裁掉的像素（状态栏）
  --bottom 150    底部裁掉的像素（导航条）
  --detail        打印每张图的逐块结果
"""

import argparse
import os
import statistics
import sys

try:
    from PIL import Image
except ImportError:
    print("需要 Pillow：pip install Pillow", file=sys.stderr)
    sys.exit(2)

BLANK_STDDEV = 12.0
BLANK_MEAN = 180.0


def analyze_image(path, cols, rows, top, bottom, detail=False):
    im = Image.open(path).convert("L")
    w, h = im.size
    y0, y1 = top, h - bottom
    if y1 <= y0:
        print(f"  ! {os.path.basename(path)}: 裁切后高度非法", file=sys.stderr)
        return 0, 0
    cell_w = w / cols
    cell_h = (y1 - y0) / rows
    blank = 0
    total = 0
    marks = []
    for r in range(rows):
        row_marks = []
        for c in range(cols):
            box = (
                int(c * cell_w),
                int(y0 + r * cell_h),
                int((c + 1) * cell_w),
                int(y0 + (r + 1) * cell_h),
            )
            px = list(im.crop(box).getdata())
            total += 1
            sd = statistics.pstdev(px)
            mean = sum(px) / len(px)
            is_blank = sd < BLANK_STDDEV and mean > BLANK_MEAN
            if is_blank:
                blank += 1
            row_marks.append("X" if is_blank else ".")
        marks.append(" ".join(row_marks))
    if detail:
        print(f"  {os.path.basename(path)}: {blank}/{total}")
        for line in marks:
            print(f"    {line}")
    return blank, total


def collect_pngs(dirs):
    out = []
    for d in dirs:
        if os.path.isdir(d):
            for name in sorted(os.listdir(d)):
                if name.lower().endswith(".png"):
                    out.append(os.path.join(d, name))
        elif os.path.isfile(d):
            out.append(d)
        else:
            print(f"跳过不存在的路径：{d}", file=sys.stderr)
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("paths", nargs="+", help="截图目录或 png 文件")
    ap.add_argument("--cols", type=int, default=4)
    ap.add_argument("--rows", type=int, default=6)
    ap.add_argument("--top", type=int, default=140)
    ap.add_argument("--bottom", type=int, default=150)
    ap.add_argument("--detail", action="store_true")
    args = ap.parse_args()

    images = collect_pngs(args.paths)
    if not images:
        print("没找到任何 png", file=sys.stderr)
        return 2

    total_blank = 0
    total_cells = 0
    for path in images:
        b, t = analyze_image(path, args.cols, args.rows, args.top, args.bottom, args.detail)
        total_blank += b
        total_cells += t

    ratio = (total_blank / total_cells * 100.0) if total_cells else 0.0
    print(f"\n汇总：{len(images)} 张图，{total_blank}/{total_cells} 空白块 = {ratio:.1f}%")
    return 0


if __name__ == "__main__":
    sys.exit(main())
