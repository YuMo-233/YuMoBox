#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
免确认 adb 安装（vivo OriginOS 专用）。

背景：vivo 在 `adb install` 时会弹 `com.android.packageinstaller/.PackageInterceptActivity`
（"外部来源应用 / 继续安装"），`adb install` 会阻塞到用户点"继续安装"才返回。
`settings put global package_installer_activity_exist 1` 在该机型上不生效，只能模拟点击。

做法：后台起 `adb install`，同时轮询前台 Activity；一旦拦截页出现，dump 控件树
找到"继续安装"按钮（resource-id=button1）的中心点并 `input tap`。安装进程退出即结束。

用法：
    python scripts/chroma/adb_install_auto.py app/build/outputs/apk/chroma/app-chroma.apk
    python scripts/chroma/adb_install_auto.py <apk> --extra "-r -t -g"
退出码与 `adb install` 一致：0=成功，非 0=失败。全程无头，可进 CI/跑批。
"""

import argparse
import os
import re
import subprocess
import sys
import time

# git-bash 会把 /sdcard、/data 等设备路径展开成 Windows 路径；关掉 MSYS 转换。
_ENV = dict(os.environ)
_ENV["MSYS_NO_PATHCONV"] = "1"
_ENV["MSYS2_ARG_CONV_EXCL"] = "*"

INTERCEPT_ACT = "packageinstaller"

# "继续安装"按钮的文案（中/英），以及备用 resource-id
CONTINUE_TEXTS = ("继续安装", "继续", "安装", "Install", "Continue")
CONTINUE_IDS = ("button1", "btn_continue", "install_button")


def run(cmd, timeout=30):
    r = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout,
                       encoding="utf-8", errors="replace", env=_ENV)
    return ((r.stdout or "") + (r.stderr or "")).strip()


def adb(*args, timeout=30):
    return run(["adb"] + list(args), timeout=timeout)


def front_activity():
    out = adb("shell", "dumpsys activity activities | grep topResumedActivity", timeout=15)
    m = re.search(r"topResumedActivity=[^}]*?([a-zA-Z0-9_.]+/[A-Za-z0-9_.$]+)", out)
    return m.group(1) if m else ""


def center_of_bounds(bounds):
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", bounds)
    if not m:
        return None
    x1, y1, x2, y2 = map(int, m.groups())
    return (x1 + x2) // 2, (y1 + y2) // 2


def find_continue_button(xml):
    """在控件树里找"继续安装"按钮中心点。优先 resource-id，其次文案。"""
    nodes = re.findall(r"<node[^>]*>", xml)

    # 优先：resource-id 命中 CONTINUE_IDS 且 clickable
    for node in nodes:
        rid = re.search(r'resource-id="([^"]*)"', node)
        if rid and rid.group(1).split("/")[-1] in CONTINUE_IDS:
            b = re.search(r'bounds="([^"]*)"', node)
            if b:
                c = center_of_bounds(b.group(1))
                if c:
                    return c, "id:" + rid.group(1).split("/")[-1]

    # 其次：文案命中（按钮文字常在子节点，取该节点 bounds 中心）
    for node in nodes:
        t = re.search(r'text="([^"]*)"', node)
        if t and t.group(1).strip() in CONTINUE_TEXTS:
            b = re.search(r'bounds="([^"]*)"', node)
            if b:
                c = center_of_bounds(b.group(1))
                if c:
                    return c, "text:" + t.group(1).strip()
    return None, None


def dump_and_tap_continue(max_dump_tries=5):
    """dump 当前控件树，点掉"继续安装"。成功返回 True。"""
    for _ in range(max_dump_tries):
        adb("shell", "uiautomator dump /sdcard/_autoinstall.xml", timeout=20)
        # 用 exec-out cat 读，避免 Windows/adb pull 的路径与换行差异
        xml = adb("exec-out", "cat /sdcard/_autoinstall.xml", timeout=20)
        if "<node" not in xml:
            time.sleep(0.4)
            continue
        pt, how = find_continue_button(xml)
        if pt:
            adb("shell", f"input tap {pt[0]} {pt[1]}", timeout=10)
            print(f"  [auto-install] 点击继续安装 @ {pt} ({how})")
            return True
        time.sleep(0.4)
    return False


def main():
    ap = argparse.ArgumentParser(description="免确认 adb 安装（vivo 拦截页自动点继续）")
    ap.add_argument("apk", help="APK 路径")
    ap.add_argument("--extra", default="-r -t -g",
                    help='透传给 adb install 的额外参数，默认 "-r -t -g"')
    ap.add_argument("--timeout", type=int, default=180, help="总超时秒数")
    args = ap.parse_args()

    if not os.path.isfile(args.apk):
        print(f"[auto-install] APK 不存在: {args.apk}", file=sys.stderr)
        return 2

    cmd = ["adb", "install"] + args.extra.split() + [args.apk]
    print(f"[auto-install] 启动: {' '.join(cmd)}")

    proc = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                            text=True, encoding="utf-8", errors="replace", env=_ENV)

    deadline = time.time() + args.timeout
    taps = 0
    while proc.poll() is None:
        if time.time() > deadline:
            proc.kill()
            print("[auto-install] 超时，已终止安装进程", file=sys.stderr)
            return 3
        fa = front_activity()
        if INTERCEPT_ACT in fa:
            if dump_and_tap_continue():
                taps += 1
            # 点完给系统一点时间推进，避免在过渡动画里反复 dump
            time.sleep(1.2)
        else:
            time.sleep(0.5)

    out = (proc.stdout.read() if proc.stdout else "")
    rc = proc.returncode
    print(out.strip())
    print(f"[auto-install] 完成 rc={rc}，自动点击 {taps} 次")
    # adb install 成功退出码为 0；Success 字样亦为成功标志
    return 0 if (rc == 0 or "Success" in out) else (rc or 1)


if __name__ == "__main__":
    sys.exit(main())
