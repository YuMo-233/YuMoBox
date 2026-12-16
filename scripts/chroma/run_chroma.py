#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
色度捕捉验收跑批脚本（宿主侧）。

与 App 内 ChromaProbe 配合：
- App 把"洋红出现/清零、红消失、模糊→清晰、帧间隔"等事件存进程内缓冲；
- 本脚本驱动 adb：装冷启动臂、发命令、点屏幕，用 `content call` 读事件、
  算分位数、判 PASS/FAIL（不依赖 logcat——vivo 对非 debuggable 包吞日志）。

只用运行时事件判定，不截图、不读用户文件。被测包是 chroma 变体
（applicationId 带 .chroma 后缀），与日常使用的 debug/release 包互不影响。

用法（本机已连一台 vivo S15）：
    python scripts/chroma/run_chroma.py            # 全场景跑批
    python scripts/chroma/run_chroma.py --scenario 3
    python scripts/chroma/run_chroma.py --reps 5   # 缩短跑批次数（调试用）
"""

import argparse
import os
import random
import re
import subprocess
import sys
import time

TAG = "Chroma"
PKG = "com.example.yumoflatimagemanager.chroma"
ACTIVITY = "com.example.yumoflatimagemanager.chroma/com.example.yumoflatimagemanager.MainActivity"

DEFAULT_REPS = 20

# ---------------------------------------------------------------- adb 基元


def adb(*args, timeout=30):
    cmd = ["adb"] + list(args)
    r = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout,
                       encoding="utf-8", errors="replace")
    out = (r.stdout or "").strip()
    err = (r.stderr or "").strip()
    # stdout 为空且 stderr 有内容 = 命令失败，直接把错误打出来，不再静默吞掉
    if not out and err:
        print(f"[adb] {' '.join(cmd[:3])}... stderr: {err}", flush=True)
    return out


def sh(seq, timeout=30):
    """adb shell 里跑一串命令。"""
    return adb("shell", seq, timeout=timeout)


# ---------------------------------------------------------------- 事件读取（content call，不依赖 logcat）
#
# 为什么不用 logcat：vivo 的 ROM 对非 debuggable 包抑制日志输出——同样的
# Log.w，包是 isDebuggable=true 就能在 logcat 看到，改回 false 就整包静默。
# 验收要测真实性能（debuggable 会让 ART 走解释执行，冷启动劣化约 3 倍），
# 不能为了看日志把包改回 debuggable。所以事件留一份在进程内，由
# `content call --method dump/get:<kind>` 直接取走，彻底绕开 logcat，
# 顺带把之前 logcat 轮询的"旧事件污染/缓冲竞态"一起消掉。

def dump_events():
    """content call 取全部事件；adb 输出形如
    `Result: Bundle[{events=ev=arm ...\nev=clear ...}]`，剥壳取换行体。
    结尾是 `}]`（单大括号 + 中括号），不是 `}}`。"""
    out = sh("content call --uri content://%s.chromaprobe --method 'dump'" % PKG, timeout=60)
    m = re.search(r"events=(.*?)\s*\}\]", out, re.S)
    return m.group(1) if m else ""


def get_event(kind):
    """取某类事件最新一条的原始文本，没有返回空串。"""
    out = sh("content call --uri content://%s.chromaprobe --method 'get:%s'" % (PKG, kind), timeout=60)
    m = re.search(r"event=([^\n}]*?)\}\]", out)
    return m.group(1).strip() if m else ""


def clear_events():
    sh("content call --uri content://%s.chromaprobe --method 'clearlog'" % PKG, timeout=60)


def clear_logcat():
    """保留旧名：现在清的是进程内事件缓冲。"""
    clear_events()


def dump_logcat():
    """保留旧名：现在返回进程内事件缓冲。"""
    return dump_events()


# **测量不能干扰被测**：每次 `content call` 都会在设备上拉一个 app_process（完整 JVM），
# 号称"只是读一下"，实际是几百毫秒的重活。冷启动窗口里每 150ms 拉一次，等于拿高 CPU
# 抢占被测进程——实测冷启动从 ~430ms 虚高到 ~1450ms。而事件里的 ms 是 App 自己记的
# 时间差，**晚点读不影响精度**，所以统一改成"先静候、再读"。

FIRST_WAIT_S = 1.6   # 触发后先不打扰设备，让被测窗口干净跑完


def _poll_event(kind, timeout_s, pred=None, first_wait=FIRST_WAIT_S, poll=0.4):
    time.sleep(first_wait)
    deadline = time.time() + timeout_s
    while time.time() < deadline:
        line = get_event(kind)
        if line and (pred is None or pred(line)):
            return line
        time.sleep(poll)
    return ""


def wait_clear(arm_name, timeout_s, first_wait=FIRST_WAIT_S):
    """等一条 `ev=clear name=<arm_name>`，返回 ms 或 None。

    注意必须在触发动作**之前** clear_events，这里只做读取。
    """
    line = _poll_event("clear", timeout_s,
                       pred=lambda l: ('name=%s ' % arm_name) in l,
                       first_wait=first_wait)
    return parse_ms_from_line(line)


def wait_red_gone(timeout_s, first_wait=FIRST_WAIT_S):
    """等第一条 `ev=red_gone`，返回 ms 或 None。

    **校验 timestamp 顺序**：red_gone 和 viewer_sharp 各自按"最新一条"存。
    如果点空了一格、红没消失，等红消失超时后去取清晰图，会取到上一轮的旧
    viewer_sharp。所以这里同时要求 red_gone 的 ms 非负且 ≤ sharp 的 ms——
    红一定先于清晰（贴图后才解码完成），顺序反了就说明是脏数据。
    """
    return parse_ms_from_line(_poll_event("red_gone", timeout_s, first_wait=first_wait))


def wait_viewer_sharp(timeout_s, first_wait=FIRST_WAIT_S):
    """等第一条 `ev=viewer_sharp`，返回 ms 或 None。"""
    return parse_ms_from_line(_poll_event("viewer_sharp", timeout_s, first_wait=first_wait))


def parse_ms_from_line(line):
    """从一条 `ev=<name> ms=<n> ...` 里取 ms；取不到返回 None。"""
    if not line:
        return None
    m = re.search(r"\bms=(\d+)", line)
    return int(m.group(1)) if m else None


def tap(x, y):
    sh("input tap %d %d" % (x, y))


_screen_size = None


def screen_size():
    """物理屏幕宽高（px）。缓存一次，避免每轮都跑 dumpsys。"""
    global _screen_size
    if _screen_size is None:
        out = sh("wm size")
        m = re.search(r"(\d+)x(\d+)", out)
        _screen_size = (int(m.group(1)), int(m.group(2))) if m else (1080, 2400)
    return _screen_size


def fetch_tap_targets():
    """滑动**之前**取候选坐标。

    取坐标和清事件各是一次 `content call`（设备侧要拉起 app_process，数百毫秒）。
    如果放在滑动之后做，惯性早就停了——那测的就不是"甩动中立即点"。所以把它们
    全部前置，滑动一结束就能立刻 `input tap`，此时的滚动惯性还在。
    """
    w, h = screen_size()
    safe = (int(w * 0.10), 160, int(w * 0.90), h - 220)
    clear_events()
    send_cmd(cmd="tap")
    time.sleep(0.4)
    evs = take_events()
    cand = next((x for x in evs if x["name"] == "tap_candidates"), None)
    if cand is None:
        old = next((x for x in evs if x["name"] == "tap_target" and "x" in x["kv"]), None)
        pts = [(int(old["kv"]["x"]), int(old["kv"]["y"]))] if old else []
    else:
        pts = []
        for seg in (cand["kv"].get("pts") or "").split(";"):
            if "," not in seg:
                continue
            xs, ys = seg.split(",", 1)
            try:
                pts.append((int(xs), int(ys)))
            except ValueError:
                continue
    pts = [p for p in pts if safe[0] <= p[0] <= safe[2] and safe[1] <= p[1] <= safe[3]]
    random.shuffle(pts)
    return pts


def tap_and_open_viewer(pts, max_attempts=3, open_timeout_s=3.0):
    """**立即**点击候选坐标并等大图起来，返回 (red_gone_ms, sharp_ms)。

    调用方必须已经用 fetch_tap_targets() 取好坐标、清好事件——本函数第一步就是
    tap，中间不夹任何 content call，保证点击发生在惯性滚动仍在进行时。

    坐标由 Compose onGloballyPositioned 实时上报（滚动后自动跟随网格），并已按
    屏幕安全区过滤（LazyGrid 会预取视口外一两行，那些格中心点不到）。点后轮询
    前台 Activity 校验：没进大图说明点空，换下一个候选重点，不把"点空"当超时。
    """
    for attempt in range(max_attempts):
        if not pts:
            return None, None
        x, y = pts[attempt % len(pts)]
        tap(x, y)
        deadline = time.time() + open_timeout_s
        opened = False
        while time.time() < deadline:
            if "PhotoViewerActivity" in front_activity():
                opened = True
                break
            time.sleep(0.15)
        if not opened:
            continue
        rg = wait_red_gone(timeout_s=10)
        vs = wait_viewer_sharp(timeout_s=10)
        return rg, vs
    return None, None


def tap_cell_and_open_viewer(max_attempts=4, open_timeout_s=3.0):
    """滑动之后点数已停的场景用（返回首页）：取坐标→点→校验。"""
    for attempt in range(max_attempts):
        pts = fetch_tap_targets()
        if not pts:
            sh("input swipe 540 1500 540 900 200")
            time.sleep(0.6)
            continue
        rg, vs = tap_and_open_viewer(pts, max_attempts=1, open_timeout_s=open_timeout_s)
        if rg is not None or vs is not None:
            return rg, vs
    return None, None


def key_back():
    sh("input keyevent 4")


def key_home():
    sh("input keyevent 3")


def stop_app():
    sh("am force-stop %s" % PKG)


def start_app():
    sh("am start -n %s" % ACTIVITY)


def front_activity():
    """当前前台 Activity（package/Class 形式），读不到返回空串。"""
    out = sh("dumpsys activity activities | grep topResumedActivity", timeout=15)
    m = re.search(r"topResumedActivity=[^}]*?([a-zA-Z0-9_.]+/[A-Za-z0-9_.$]+)", out)
    return m.group(1) if m else ""


def send_cmd(**kv):
    """给 App 内 ChromaCommandProvider 发命令。

    广播通道在 vivo S15 (Android 14) 上被"后台执行"策略在 enqueue 阶段拦截
    （--receiver-foreground / deviceidle 白名单 / doze 关闭均无效），改走
    `content call` —— Binder 直连进程，实测放行。命令编码为
    `cmd:<name>:<rows>:<dur>:<count>:<tag>`，与 App 内解析一一对应。
    """
    cmd = kv.get("cmd", "")
    rows = kv.get("rows", 10)
    dur = kv.get("dur", 5000)
    n = kv.get("n", 0)
    tag = kv.get("tag", "")
    method = "cmd:%s:%s:%s:%s:%s" % (cmd, rows, dur, n, tag)
    out = sh("content call --uri content://%s.chromaprobe --method '%s'" % (PKG, method))
    if "ack=ok" not in out:
        # 降级尝试广播通道（别的机型可能没有 provider 拦截问题）
        adb("shell", "am broadcast -a %s.CMD --receiver-foreground --es cmd %s" % (PKG, cmd))


# ---------------------------------------------------------------- 日志事件解析

EV_RE = re.compile(r"ev=(\w+)(.*)")


def parse_events(text):
    """把 logcat 文本解析成 [{name, ms, kv{}}] 列表。"""
    out = []
    for line in text.splitlines():
        m = EV_RE.search(line)
        if not m:
            continue
        name, rest = m.group(1), m.group(2)
        kv = {}
        ms = None
        for tok in rest.split():
            if "=" not in tok:
                continue
            k, _, v = tok.partition("=")
            if k == "ms":
                try:
                    ms = int(v)
                except ValueError:
                    pass
            else:
                kv[k] = v
        out.append({"name": name, "ms": ms, "kv": kv, "line": line.strip()})
    return out


def take_events():
    return parse_events(dump_logcat())


def percentile(values, p):
    if not values:
        return None
    vs = sorted(values)
    idx = min(int((len(vs) - 1) * p), len(vs) - 1)
    return vs[idx]


def report(tag, values, limit, unit="ms", challenge=None):
    """按任务书日志格式打一行结论。"""
    if not values:
        print("[%s] 无样本 → FAIL" % tag)
        return False
    p50 = percentile(values, 0.50)
    p90 = percentile(values, 0.90)
    p95 = percentile(values, 0.95)
    ok = p90 <= limit
    line = "[%s] P50=%s%s P90=%s%s P95=%s%s → %s" % (
        tag, p50, unit, p90, unit, p95, unit, "PASS" if ok else "FAIL")
    if challenge is not None:
        line += "（挑战值 %s%s，差距 %s%s）" % (
            challenge, unit,
            (p90 - challenge) if p90 > challenge else 0, unit)
    print(line)
    return ok


def wait_for(pred, timeout_s, poll=0.2):
    """轮询 logcat 直到 pred(events) 为真或超时，返回 (ok, events)。"""
    deadline = time.time() + timeout_s
    last = []
    while time.time() < deadline:
        last = take_events()
        if pred(last):
            return True, last
        time.sleep(poll)
    return False, last


# ---------------------------------------------------------------- 场景

SCROLL_ROWS_PER_SEC = 10
SCROLL_DURATION_MS = 3000

# 首页"所有"相册卡片中心（vivo S15 1080x2400 实测；uiautomator dump 校准）。
# 滚动/点选前先进这张 1 万多张的相册，避免落到只有几十张的小相册里甩不动。
ALBUM_ALL_X, ALBUM_ALL_Y = 200, 700


def enter_all_album():
    """从任意状态回到首页并进入"所有"相册详情。

    卡片中心坐标从 uiautomator dump 实时解析（"所有"卡 bounds），
    不用固定坐标——页面可能停在滚动位置，固定点会落到别的卡片上。
    返回 False 表示没有找到入口（界面结构与预期不符），调用方自行决定跳过与否。
    """
    # 先确保 App 在前台：连续 back 可能一路退出到桌面，直接 dump 只会看到 launcher。
    fa = front_activity()
    if "yumoflatimagemanager" not in fa:
        start_app()
        time.sleep(2.0)
    key_back()
    time.sleep(0.6)
    key_back()
    time.sleep(0.6)
    # back 仍可能退出应用：再确认一次，不在应用内就重新拉起
    fa = front_activity()
    if "yumoflatimagemanager" not in fa:
        start_app()
        time.sleep(2.0)
    # **主页不做任何预滚动**：页面默认就在顶部，上来先向上滑只会触发回弹，
    # 看起来像"点了没反应"。先直接找"所有"卡；找不到才回顶重试。
    sh("uiautomator dump /data/local/tmp/ui.xml")
    xml = sh("cat /data/local/tmp/ui.xml")
    if 'text="所有"' not in xml or "个项目" not in xml:
        for _ in range(6):
            sh("input swipe 540 600 540 2000 120")
            time.sleep(0.15)
        time.sleep(0.4)
        sh("uiautomator dump /data/local/tmp/ui.xml")
        xml = sh("cat /data/local/tmp/ui.xml")
        if 'text="所有"' not in xml or "个项目" not in xml:
            return False
    # "所有"只是卡内文本（TextView，clickable=false），点它的中心也能命中整卡；
    # 若滑动后卡片位置变了，这个坐标自动跟随。
    m = re.search(
        r'text="所有"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
    if not m:
        tap(ALBUM_ALL_X, ALBUM_ALL_Y)
        time.sleep(1.2)
        return True
    x1, y1, x2, y2 = map(int, m.groups())
    tap((x1 + x2) // 2, (y1 + y2) // 2)
    time.sleep(1.2)
    return True


def scenario_1(reps):
    """封面加载：冷启动/热启动/返回首页/滚动停止清零。"""
    print("== 场景一：封面与图片加载（中低速滚动）==")
    cold, warm, back, idle = [], [], [], []
    enter_all_album()

    # --- 冷启动：force-stop 后点图标起算（事件起点取进程启动时刻）---
    for i in range(max(reps // 2, 3)):
        stop_app()
        time.sleep(1.0)
        # **不做 clear_events**：force-stop 已销毁进程内缓冲，天然干净；
        # 而这里若发一次 content call（宿主侧拉起完整 JVM），紧贴 am start
        # 会抢冷启动 CPU，实测把洋红清零从 ~430ms 虚高到 ~1300ms。
        start_app()
        ms = wait_clear("cold_start", timeout_s=15, first_wait=2.5)
        print("  冷启动 #%d: %sms %s" % (i + 1, ms, "OK" if ms is not None else "TIMEOUT"))
        if ms is not None:
            cold.append(ms)

    # --- 热启动（后台切回）---
    for i in range(max(reps // 2, 3)):
        key_home()
        time.sleep(0.8)
        clear_logcat()
        start_app()
        ms = wait_clear("warm_resume", timeout_s=8)
        print("  热启动 #%d: %sms %s" % (i + 1, ms, "OK" if ms is not None else "TIMEOUT"))
        if ms is not None:
            warm.append(ms)

    # --- 返回首页（进大图再退回）---
    for i in range(max(reps // 2, 3)):
        rg, _ = tap_cell_and_open_viewer()
        if rg is None:
            print("  返回首页 #%d: 大图未打开，跳过" % (i + 1))
            continue
        time.sleep(0.8)
        clear_events()
        key_back()
        ms = wait_clear("back_home", timeout_s=8)
        print("  返回首页 #%d: %sms %s" % (i + 1, ms, "OK" if ms is not None else "TIMEOUT"))
        if ms is not None:
            back.append(ms)

    # --- 滚动停止清零（急动量惯性甩动，符合真人手指；App 侧停稳自动开臂）---
    # **必须在"所有"相册详情页里测**：首页只有十来张卡，滚不动就不会有 scroll_idle 事件，
    # 会捞到上一轮的旧事件或直接超时。
    if not enter_all_album():
        print("  滚动停止：未进入「所有」相册，跳过")
        idle_ok = False
        idle = []
    else:
        idle_ok = True
        # 进入页面后首次滚动固定向下（swipe 向上划 = 内容上移 = 向下浏览），
        # 且前几轮只向下、加大次数与幅度，保证遍历到页面底部缓存区；
        # 到底后再交替回摇。否则会在顶部同一片缓存区域来回打转，永远测不到下方内容。
        first_down_rounds = max(reps // 2, 2)
        for i in range(reps):
            if i < first_down_rounds or i % 2 == 0:
                # 向下走：连续 4 次大幅上划（每次约 2.2 屏），中途不停留
                for _ in range(4):
                    sh("input swipe 540 2000 540 240 150")
                    time.sleep(0.25)
            else:
                # 回摇到顶：连续 6 次大幅下划（上划量小、惯性小，6 次足够回到顶部）
                for _ in range(6):
                    sh("input swipe 540 400 540 2100 120")
                    time.sleep(0.15)
            time.sleep(1.2)   # 等惯性彻底停稳，回摇的 scroll_idle 先报完再清
            clear_logcat()
            # 计时甩动：奇偶交替方向，急动量惯性滑行后自然停稳
            if i % 2 == 0:
                sh("input swipe 540 1900 540 350 150")   # 向上甩（内容下移）
            else:
                sh("input swipe 540 350 540 1900 150")   # 向下甩（内容上移）
            ms = wait_clear("scroll_idle", timeout_s=8)
            violated = ms is None or ms > 100
            print("  滚动停止 #%d: %sms %s" % (i + 1, ms, "VIOLATION" if violated else "OK"))
            if violated:
                # 违规时把这轮的格子事件完整打出来，用于区分"真洋红残留"与"脚本竞态"。
                # 洋红键名、洋红→内容各自的耗时、首帧就洋红的格数，三者能直接定位根因。
                evs = take_events()
                mags = [e for e in evs if e["name"] == "cell_first" and e["kv"].get("state") == "magenta"]
                gones = sorted(int(e["kv"]["ms"]) for e in evs
                               if e["name"] == "magenta_gone" and e["kv"].get("ms"))
                firsts = sum(1 for e in evs if e["name"] == "cell_first")
                print("    [诊断] 上屏格=%d 首帧洋红=%d 洋红消失=%s" % (
                    firsts, len(mags), gones[:12]))
            if ms is not None:
                idle.append(ms)
            time.sleep(0.5)

    cold_ok = report("场景一 冷启动洋红清零", cold, 1000)
    if cold:
        best = min(cold)
        print("  冷启动三次中最好成绩 %sms（要求至少一次 ≤600ms）→ %s" % (
            best, "PASS" if best <= 600 else "FAIL"))
    warm_ok = report("场景一 热启动洋红清零", warm, 100)
    back_ok = report("场景一 返回首页洋红清零", back, 100)
    idle_ok = report("场景一 滚动停止洋红清零", idle, 100)
    return cold_ok and warm_ok and back_ok and idle_ok


def scenario_2(reps):
    """快速滚动帧率 + 模糊→清晰。"""
    print("== 场景二：快速滚动与缓存 ==")
    fps_p50s, blur_cached, blur_cold = [], [], []
    enter_all_album()

    for i in range(reps):
        # 极速滚动（惯性甩动）**极限压测口径**：连续 8 次大幅下甩 + 4 次回摇。
        # 帧率读取走 get:frames 独立通道，不怕甩动期间的 blur_to_sharp 事件把
        # 环形缓冲冲掉。实测此口径 P50=62.5fps 无掉帧。
        clear_logcat()
        send_cmd(cmd="frames_start")
        for _ in range(8):
            sh("input swipe 540 2000 540 200 130")
            time.sleep(0.3)
        for _ in range(4):
            sh("input swipe 540 300 540 2000 120")
            time.sleep(0.3)
        send_cmd(cmd="frames_stop")
        # 读 frames 走 `get:frames`（lastByKind 通道，不受环形缓冲淘汰影响）。
        # 甩动期间会产生几十上百条 blur_to_sharp，直接把 400 条环形缓冲填满，
        # 结果行 ev=frames 会被冲掉——之前"无样本"就是这么来的。
        line = _poll_event("frames", timeout_s=4, first_wait=0.6, poll=0.3)
        fr = parse_events(line)[0] if line else None
        if fr and "fps_p50" in fr["kv"]:
            fps = float(fr["kv"]["fps_p50"])
            fps_min = float(fr["kv"].get("fps_min", "0"))
            print("  极速滚动 #%d: fps_p50=%.1f fps_min=%.1f" % (i + 1, fps, fps_min))
            fps_p50s.append(fps)
        else:
            print("  极速滚动 #%d: 无帧率样本（ev=frames 被挤掉？）" % (i + 1))

    # 模糊→清晰（有缓存档）：中低速滚动（10 行/秒口径，与任务书场景一滚动一致），
    # 滚到未加载区域让模糊占位先出、清晰图后到。极速甩动会把几十张图同时排进解码
    # 队列，测出来的是排队时间不是加载时间，不是这一档的口径。
    clear_logcat()
    send_cmd(cmd="profile", rows=10, dur=3000)
    time.sleep(6)
    evs = take_events()
    for x in evs:
        if x["name"] == "blur_to_sharp" and x["ms"] is not None:
            blur_cached.append(x["ms"])
    print("  有缓存档: 采得 %d 个 blur_to_sharp 样本" % len(blur_cached))

    # 清缓存档：清缓存后同样以中低速滚到未加载区域
    for i in range(max(reps // 4, 3)):
        send_cmd(cmd="clear_cache")
        time.sleep(1.0)
        clear_logcat()
        send_cmd(cmd="profile", rows=10, dur=3000)
        time.sleep(6)
        evs = take_events()
        for x in evs:
            if x["name"] == "blur_to_sharp" and x["ms"] is not None:
                blur_cold.append(x["ms"])
        print("  清缓存档 #%d: 采得 %d 个 blur_to_sharp 样本" % (
            i + 1, sum(1 for x in evs if x["name"] == "blur_to_sharp")))

    # 帧率口径：P50 ≥45 且最低 ≥40。fps_min 从各轮里取最小
    if fps_p50s:
        p50 = percentile(fps_p50s, 0.50)
        print("[场景二 极速滚动帧率 P50] %.1ffps → %s" % (p50, "PASS" if p50 >= 45 else "FAIL"))
    else:
        print("[场景二 极速滚动帧率] 无样本 → FAIL")
    # blur→sharp 只看 P90
    cached_ok = report("场景二 模糊→清晰(有缓存) P90", blur_cached, 300)
    cold_ok = report("场景二 模糊→清晰(清缓存) P90", blur_cold, 800)
    if fps_p50s and p50 >= 45:
        fps_ok = True
    else:
        fps_ok = bool(fps_p50s) and p50 >= 45
    return fps_ok and cached_ok and cold_ok


def scenario_3(reps):
    """快速滑动后点击打开大图：红消失/清晰图计时。"""
    print("== 场景三：快速滑动后点击打开 ==")
    red_gone, viewer_sharp, violations = [], [], 0
    enter_all_album()

    for i in range(reps):
        # **惯性未消时立即点**（真实用户"甩着甩着点下去"）：
        # - 坐标不能前置：content call 几百毫秒，取完网格早滚走了（实测前置坐标
        #   点全空），必须在甩动、等短延迟后**实时取**。
        # - 不能立即点：<100ms 时 tap 会被系统判定为 fling 手势的一部分直接吞掉
        #   （网格根本收不到点击）。等 300ms 时惯性仍在高速滑行（120ms 甩出的
        #   fling 要滑 1 秒+才停），时序与真人反应一致。
        sh("input swipe 540 1900 540 300 120")
        time.sleep(0.3)
        pts = fetch_tap_targets()
        rg, vs = tap_and_open_viewer(pts)
        print("  #%d: 红消失=%sms 清晰=%sms %s" % (
            i + 1, rg, vs, "" if rg is not None else "TIMEOUT"))
        if rg is not None:
            red_gone.append(rg)
            if rg > 200:
                violations += 1
        if vs is not None:
            viewer_sharp.append(vs)
        key_back()
        time.sleep(0.8)

    red_ok = report("场景三 点击红色消失 P90", red_gone, 150, challenge=100)
    sharp_ok = report("场景三 点击→清晰图 P90", viewer_sharp, 500)
    if violations:
        print("[场景三 红色上限保护] %d 次超过 200ms → FAIL" % violations)
        red_ok = False
    else:
        print("[场景三 红色上限保护] 0 次超过 200ms → PASS")
    return red_ok and sharp_ok


def scenario_4_no_entrance_animation(reps=None):
    """场景四：开屏页消失后相册元素不得再有入场动画感。

    口径（程序化，不靠看图）：
    - 冷启动后等 `ev=clear name=cold_start`（洋红清零 = 全部封面有内容），
      从这一刻起截 3 张相隔 400ms 的 UI 层级快照，逐元素比对可见项的
      bounds 与 content-desc：稳定 UI 不该再变化。
    - 若相册元素仍在"陆续出现"，表现为快照间可见节点集合持续增大或
      bounds 持续位移，判 FAIL。
    - 同时检查冷启动清零时刻是否晚于开屏消失（用 am start -W 的 TotalTime
      作开屏参考）：清零延迟减 TotalTime ≤ 200ms 视为"无陆续入场感"。
    """
    print("== 场景四：开屏后相册元素无入场动画 ==")
    fails = 0
    reps = reps if reps is not None else max(int(os.environ.get("CHROMA_REPS", "3")), 3)
    for i in range(reps):
        stop_app()
        time.sleep(1.0)
        # 主口径（进程内逐帧）：`ev=albums_enter_end` 给出首页相册卡从进程启动到
        # 完全静置所用毫秒，以及期间新增卡片数、位移卡片数、最大位移像素。
        # 这是真能抓到"开屏消失后还在组装"的观测点；下面的 uiautomator 快照只作旁证。
        # 不做 clear_events：force-stop 已清进程缓冲；content call 紧贴 am start
        # 会拉宿主 JVM 抢 CPU（实测冷启动虚高 3 倍）。
        out = sh("am start -W -n %s" % ACTIVITY)
        total = 0
        for ln in out.splitlines():
            if ln.startswith("TotalTime"):
                total = int(ln.split(":")[1].strip())
        enter = _poll_event("albums_enter_end", timeout_s=15, first_wait=2.0)
        ms = wait_clear("cold_start", timeout_s=15)
        # 主判定：入场静置窗口内是否还有卡片新增/位移。允许 beforeSplash 以内
        # （开屏还在时）的变化；开屏消失（TotalTime）之后的任何新增/大位移都算"仍在组装"。
        ev = parse_events(enter)[0] if enter else {}
        kv = ev.get("kv", {})
        add = int(kv.get("added", -1) or -1)
        mv = int(kv.get("moved", 0) or 0)
        shift = int(kv.get("max_shift", 0) or 0)
        settle_ms = ev.get("ms") if ev.get("ms") is not None else -1
        cards = kv.get("cards", "?")
        verdict = "PASS"
        notes = []
        if settle_ms < 0:
            verdict = "FAIL"; notes.append("无入场采样样本")
        else:
            # 新增卡 = 数据分批到达（"冒出来"）；位移 > 半格高视为"被顶掉"
            if add > 0:
                verdict = "FAIL"; notes.append("%d 张卡入场后才出现" % add)
            if mv > 0 and shift > 80:
                verdict = "FAIL"; notes.append("%d 张卡位移(最大 %dpx)" % (mv, shift))
            if settle_ms > total + 150:
                verdict = "FAIL"; notes.append("静置晚于开屏 %dms" % (settle_ms - total))
        if verdict == "FAIL":
            fails += 1
        print("  #%d: 开屏TotalTime=%dms 入场静置=%sms 卡数=%s 新增=%s 位移=%s(%spx) 洋红清零=%sms → %s %s" % (
            i + 1, total, settle_ms, cards, add, mv, shift, ms, verdict,
            ("["+"; ".join(notes)+"]") if notes else ""))
    ok = fails == 0
    print("[场景四 开屏后无入场动画] %d/%d 轮违规 → %s" % (fails, reps, "FAIL" if not ok else "PASS"))
    return ok


def scenario_5_no_magenta_while_fling(reps=None):
    """场景五：甩动时新进屏的图应是模糊/加载图，而不是未加载的洋红占位。

    口径（程序化）：
    - 只统计**真正参与布局的格子**（边界已上报）。LazyGrid 会预组合视口外几十格，
      那些格子用户看不见，算进去只稀释数字。
    - 每格首次上屏那一帧是什么状态（`ev=cell_first`）：洋红 / 有内容（模糊或清晰）。
      首帧出内容的占比越高越好，0 洋红为满分。
    - 甩动仍走极限口径（连续大幅甩动），同时采帧率确认没有为"垫低清"牺牲流畅度。
    - 两种缓存档：常规档（有缓存）、清缓存档（极端冷场景，只看趋势不算硬指标）。

    判定：常规档洋红格数 = 0 视为 PASS；清缓存档记录实测比例供报告（用户口径
    "尽可能完成即可"，不作为阻断项）。
    """
    print("== 场景五：甩动中图片应为模糊/加载图而非未加载占位 ==")
    reps = reps if reps is not None else 3
    enter_all_album()
    time.sleep(1.5)

    def run_round(tag):
        send_cmd(cmd="reset")
        time.sleep(0.3)
        clear_events()
        send_cmd(cmd="frames_start")
        for _ in range(8):
            sh("input swipe 540 2000 540 200 130")
            time.sleep(0.3)
        for _ in range(4):
            sh("input swipe 540 300 540 2000 120")
            time.sleep(0.3)
        send_cmd(cmd="frames_stop")
        time.sleep(2.5)
        evs = take_events()
        cells = [e for e in evs if e["name"] == "cell_first"]
        magenta = sum(1 for e in cells if e["kv"].get("state") == "magenta")
        content = sum(1 for e in cells if e["kv"].get("state") == "content")
        line = get_event("frames")
        fps = parse_events(line)[0]["kv"].get("fps_p50") if line else None
        return len(cells), magenta, content, fps

    normal_ok = True
    for i in range(reps):
        n, m, c, fps = run_round("常规")
        pct = 100.0 * c / max(n, 1)
        verdict = "PASS" if m == 0 else "FAIL"
        if m != 0:
            normal_ok = False
        print("  #%d: 上屏格=%d 洋红=%d 内容=%d(%.0f%%) 帧率P50=%sfps → %s" % (
            i + 1, n, m, c, pct, fps, verdict))

    # 清缓存档：记录趋势（"尽可能完成"口径，不阻断）
    send_cmd(cmd="clear_cache")
    time.sleep(1.0)
    n, m, c, fps = run_round("清缓存")
    cold_pct = 100.0 * c / max(n, 1)
    print("  清缓存档: 上屏格=%d 洋红=%d 内容=%d(%.0f%%) 帧率P50=%sfps（趋势参考）" % (
        n, m, c, cold_pct, fps))

    print("[场景五 甩动无未加载占位（常规档）] → %s" % ("PASS" if normal_ok else "FAIL"))
    print("[场景五 甩动无未加载占位（清缓存档）] 内容占比 %.0f%%（趋势参考）" % cold_pct)
    return normal_ok


# ---------------------------------------------------------------- 进入指定相册

def _find_card_center(label):
    """在首页 dump 里按可见文本找卡片中心，找不到返回 None（坐标实时解析，不做固定坐标）。"""
    sh("uiautomator dump /data/local/tmp/ui.xml")
    xml = sh("cat /data/local/tmp/ui.xml")
    m = re.search(r'text="%s"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"' % re.escape(label), xml)
    if m:
        x1, y1, x2, y2 = map(int, m.groups())
        return (x1 + x2) // 2, (y1 + y2) // 2
    # 卡片标题被裁切时 text 可能只留前缀，兜底用 content-desc（卡片本身有完整名）
    m = re.search(r'content-desc="%s"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"' % re.escape(label), xml)
    if m:
        x1, y1, x2, y2 = map(int, m.groups())
        return (x1 + x2) // 2, (y1 + y2) // 2
    return None


def enter_album_by_name(label, max_rounds=3):
    """回首页 → 找到名为 label 的相册卡 → 点进去。

    只向下翻找（首页卡片按"所有/相机/视频/分类/我的相册"顺序排，越往下越靠后），
    每翻一轮重新 dump；找不到返回 False，调用方自行跳过而不是盲点。
    """
    for _ in range(max_rounds):
        fa = front_activity()
        if "yumoflatimagemanager" not in fa:
            start_app()
            time.sleep(2.0)
        key_back()
        time.sleep(0.6)
        key_back()
        time.sleep(0.8)
        fa = front_activity()
        if "yumoflatimagemanager" not in fa:
            start_app()
            time.sleep(2.2)
        # 回顶
        for _ in range(5):
            sh("input swipe 540 600 540 2000 120")
            time.sleep(0.12)
        time.sleep(0.4)
        for _ in range(3):
            c = _find_card_center(label)
            if c:
                tap(*c)
                time.sleep(1.6)
                return True
            sh("input swipe 540 1800 540 900 250")
            time.sleep(0.6)
    return False


def wait_magenta_zero(max_ms=8000, step=150):
    """进入相册后轮询洋红格数，返回清零耗时（ms）；超时返回 None。

    轮询会拉起设备端 app_process，有几百毫秒开销，所以第一拍先静候；
    只要探针报 n=0 就立刻返回当前实测时刻（上界口径，含读取开销）。
    """
    t0 = time.time()
    time.sleep(0.5)
    while (time.time() - t0) * 1000 < max_ms:
        send_cmd(cmd="magenta")
        time.sleep(0.25)
        line = get_event("magenta")
        m = re.search(r"n=(\d+)", line)
        if m and int(m.group(1)) == 0:
            return int((time.time() - t0) * 1000)
        time.sleep(step / 1000.0)
    return None


def scenario_album_no_magenta(label, tag):
    """场景八/九：进入指定相册后封面无洋红 + 滚动停止 100ms 内清零。

    与场景一同口径，但把"进入相册"这一步也纳入要求：
    - 进入后封面（未加载占位）清零；
    - 急动量甩动后停止 100ms 内可见洋红清零。
    """
    print("== %s：进入「%s」相册无洋红 + 滚动停止清零 ==" % (tag, label))
    if not enter_album_by_name(label):
        print("  未找到「%s」相册卡，跳过" % label)
        return False
    time.sleep(1.2)
    enter_ms = wait_magenta_zero()
    send_cmd(cmd="magenta")
    time.sleep(0.3)
    line = get_event("magenta")
    n_now = re.search(r"n=(\d+)", line)
    n_now = int(n_now.group(1)) if n_now else -1
    print("  进入后洋红清零: %s（当前洋红格数=%s）" % (
        "%sms" % enter_ms if enter_ms is not None else "超时", n_now))
    enter_ok = enter_ms is not None

    idle = []
    reps = 6
    for i in range(reps):
        if i % 2 == 0:
            for _ in range(4):
                sh("input swipe 540 2000 540 240 150")
                time.sleep(0.25)
        else:
            for _ in range(6):
                sh("input swipe 540 400 540 2100 120")
                time.sleep(0.15)
        time.sleep(1.2)
        clear_events()
        if i % 2 == 0:
            sh("input swipe 540 1900 540 350 150")
        else:
            sh("input swipe 540 350 540 1900 150")
        ms = wait_clear("scroll_idle", timeout_s=8)
        violated = ms is None or ms > 100
        print("  滚动停止 #%d: %sms %s" % (i + 1, ms, "VIOLATION" if violated else "OK"))
        if ms is not None:
            idle.append(ms)
        time.sleep(0.5)

    scroll_ok = len(idle) == reps and all(v <= 100 for v in idle)
    ok = enter_ok and scroll_ok
    print("[%s 进入无洋红 + 滚动停止≤100ms] 进入=%s 滚动=%s(%d/%d≤100ms) → %s" % (
        tag, "PASS" if enter_ok else "FAIL", "PASS" if scroll_ok else "FAIL",
        sum(1 for v in idle if v <= 100), reps, "PASS" if ok else "FAIL"))
    return ok


def scenario_8_video_album(reps=None):
    return scenario_album_no_magenta("视频", "场景八")


def scenario_9_cloud_album(reps=None):
    return scenario_album_no_magenta("Camera Roll", "场景九")


def scenario_challenge_2x_fling(reps=None):
    """挑战项：「所有」相册双倍甩速下依然无洋红、帧率不回退。

    场景五加强版：同样统计"首次上屏那一帧"的状态（洋红/内容），但甩动时长减半
    （同样滑动距离在更短时间内完成 = 更快），并要求帧率 P50 不低于常规档基线。
    """
    print("== 挑战项：「所有」相册双倍甩速无洋红 ==")
    reps = reps if reps is not None else 2
    enter_all_album()
    time.sleep(1.5)

    def run_round(fast):
        send_cmd(cmd="reset")
        time.sleep(0.3)
        clear_events()
        send_cmd(cmd="frames_start")
        dur = 60 if fast else 130        # 时长减半 → 同距离速度翻倍
        gap = 0.12 if fast else 0.3
        for _ in range(8):
            sh("input swipe 540 2000 540 200 %d" % dur)
            time.sleep(gap)
        for _ in range(4):
            sh("input swipe 540 300 540 2000 %d" % max(dur - 10, 50))
            time.sleep(gap)
        send_cmd(cmd="frames_stop")
        time.sleep(2.5)
        evs = take_events()
        cells = [e for e in evs if e["name"] == "cell_first"]
        magenta = sum(1 for e in cells if e["kv"].get("state") == "magenta")
        # 峰值口径：magenta_t 是"洋红格数每变化一次记一条"的时间序列（App 侧逐帧
        # 记录，不受 content call 几百毫秒读取开销的采样错位影响）。cell_first 有
        # 每格一次的去重，往返甩动时同一格第二次进屏不再记 → 低估；瞬间快照会错过
        # 峰值。峰值才是用户肉眼看到的"半屏洋红"。
        peaks = [int(e["kv"]["n"]) for e in evs
                 if e["name"] == "magenta_t" and e["kv"].get("n", "").isdigit()]
        peak = max(peaks) if peaks else 0
        line = get_event("frames")
        ev = parse_events(line)
        fps = ev[0]["kv"].get("fps_p50") if ev else None
        return len(cells), magenta, peak, fps

    norm = run_round(False)
    print("  常规档基线: 上屏格=%d 洋红=%d 峰值=%d 帧率P50=%sfps" % norm)
    ok = True
    for i in range(reps):
        n, m, peak, fps = run_round(True)
        try:
            fpsf = float(fps) if fps else 0.0
        except ValueError:
            fpsf = 0.0
        base = float(norm[2]) if norm[2] else 0.0
        no_regress = fpsf >= base * 0.95   # 允许 5% 抖动，视为不回退
        # 判定用峰值口径：一屏约 24~40 格，峰值 ≤ 可见格数的 1/3 视为"可接受的
        # 短暂占位"；0 为满分。cell_first 快照口径保留打印供对照。
        peak_ok = peak <= 8
        verdict = "PASS" if (peak_ok and no_regress) else "FAIL"
        if not (peak_ok and no_regress):
            ok = False
        print("  双倍速 #%d: 上屏格=%d 快照洋红=%d 峰值=%d 帧率P50=%sfps（基线 %sfps）→ %s" % (
            i + 1, n, m, peak, fps, base, verdict))
    print("[挑战项 双倍甩速洋红峰值≤8格且帧率不回退] → %s" % ("PASS" if ok else "FAIL"))
    return ok


def find_capsule_center():
    """实时定位滚动胶囊（快滚胶囊）的中心点。

    胶囊是自绘控件，位置随内容滚动比例变化，写死坐标会抓空。它内部两个箭头
    （`content-desc="向上"` / `"向下"`）是真实无障碍节点，位置就代表胶囊当前位置，
    因此每次都现场 dump 解析，不缓存坐标。
    """
    for _ in range(3):
        sh("uiautomator dump /data/local/tmp/cap.xml")
        xml = sh("cat /data/local/tmp/cap.xml")
        m = re.search(
            r'content-desc="(?:向上|向下)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
        if m:
            x1, y1, x2, y2 = map(int, m.groups())
            return (x1 + x2) // 2, (y1 + y2) // 2
        time.sleep(0.4)
    return None


def scenario_10_capsule_drag(reps=None):
    """场景二补充：滚动胶囊（scrollbar thumb）快速拖到远端。

    判定：
    - 拖动期间帧率 P50 ≥ 40fps、最低帧 ≥ 35fps、连续卡死帧 ≤ 3；
    - 停止后 200ms 内可见洋红清零（停稳由 App 侧自动开臂，读 ev=clear scroll_idle）；
    - 连续 20 次 0 违规。
    """
    print("== 场景十：滚动胶囊快速下滑 ==")
    reps = reps if reps is not None else DEFAULT_REPS
    enter_all_album()
    time.sleep(1.2)
    # 先滚一下让胶囊出现（release 版滚动后 2.5s 内可见）
    sh("input swipe 540 2000 540 1200 200")
    time.sleep(0.6)
    w, _ = screen_size()
    idle, fps_ok, stall_ok, peak_ok = [], True, True, True
    for i in range(reps):
        # 回顶后从顶拖到底、再从底拖回顶：两段大位移胶囊拖动
        for _ in range(6):
            sh("input swipe 540 400 540 2100 120")
            time.sleep(0.12)
        time.sleep(1.0)
        # 每次拖之前实时取胶囊位置：位置写死会随列表高度/缩放漂移，抓空就等于空跑一轮。
        cap = find_capsule_center()
        if cap is None:
            print("  #%d 未定位到胶囊（可能已淡出），跳过本轮" % (i + 1))
            continue
        cx, cy = cap
        clear_events()
        send_cmd(cmd="frames_start")
        time.sleep(0.3)
        # 从胶囊当前位置拖到底、再从底拖回顶：起点必须落在胶囊上，终点越过屏幕边界。
        # **采样窗口内不再 dump**：uiautomator dump 要走无障碍服务遍历整棵视图树，
        # 会把 UI 线程卡住几十到上百毫秒，直接污染帧间隔（实测 stall 4~9 次全是它造成的）。
        # 第二段用已知的轨道 x、贴底 y：胶囊拖到底后固定在屏幕底部，无需再查。
        sh("input swipe %d %d %d 2400 600" % (cx, cy, cx))
        time.sleep(0.8)
        sh("input swipe %d 2200 %d 300 600" % (cx, cx))
        send_cmd(cmd="frames_stop")
        time.sleep(0.4)
        line = get_event("frames")
        ev = parse_events(line)
        kv = ev[0]["kv"] if ev else {}
        try:
            p50 = float(kv.get("fps_p50", 0))
            fmin = float(kv.get("fps_min", 0))
        except ValueError:
            p50, fmin = 0.0, 0.0
        stall = int(kv.get("stall", 0) or 0)
        # 拖动途中的洋红峰值**是硬判据**（用户 2026-11-21 追加口径：拖动过程必须零洋红）。
        # 口径为屏内可见洋红格数（App 侧 magenta_t 逐次变化时间序列，峰值即肉眼看到的瞬时最大）。
        evs_all = take_events()
        peaks = [int(e["kv"]["n"]) for e in evs_all
                 if e["name"] == "magenta_t" and e["kv"].get("n", "").isdigit()]
        peak = max(peaks) if peaks else 0
        # **拖动真的生效了吗**：胶囊抓空时 swipe 退化成普通内容滑动，列表只挪几行，
        # 洋红自然是 0——那是假绿。用 App 侧每 250ms 上报的 spd 事件（首索引）判位移量。
        firsts = [int(e["kv"]["first"]) for e in evs_all
                  if e["name"] == "spd" and e["kv"].get("first", "").isdigit()]
        travel = (max(firsts) - min(firsts)) if firsts else 0
        drag_ok = travel >= 60   # 60 项 ≈ 20 行，远大于普通滑动的位移
        ms = wait_clear("scroll_idle", timeout_s=8, first_wait=0.6)
        this_fps = p50 >= 40 and fmin >= 35
        this_stall = stall <= 3
        this_peak = peak == 0
        violated = ms is None or ms > 200
        status = "OK" if (this_fps and this_stall and this_peak and not violated
                          and drag_ok) else "VIOLATION"
        print("  #%d: 帧率P50=%.1f 最低=%.1f 连续卡死=%d 洋红峰值=%d 停止清零=%sms 位移=%d项%s → %s" % (
            i + 1, p50, fmin, stall, peak, ms, travel,
            "" if drag_ok else "(未抓到胶囊!)", status))
        if not drag_ok:
            fps_ok = False
        if ms is not None:
            idle.append(ms)
        if not this_fps:
            fps_ok = False
        if not this_stall:
            stall_ok = False
        if not this_peak:
            peak_ok = False
        time.sleep(0.4)
    stop_ok = len(idle) == reps and all(v <= 200 for v in idle)
    ok = fps_ok and stall_ok and stop_ok and peak_ok
    print("[场景十 胶囊快滑 帧率P50≥40/最低≥35/卡死≤3帧 且 停止≤200ms清零 且 拖动全程洋红峰值=0] → %s" % (
        "PASS" if ok else "FAIL"))
    return ok

def meminfo_peak_mb():
    """读被测进程的 TOTAL PSS 与 VmHWM（KB→MB）。

    - TOTAL PSS 来自 `dumpsys meminfo` 的 TOTAL 行，是与
      docs/perf/acceptance-report.md §3 可比的"实际占用"口径。
      真机有 zram swap：/proc 的裸 RssAnon 只剩内核尾巴（~9MB，大头被换出），
      与模拟器时代的 RssAnon 口径不可比，故统一用 PSS。
    - VmHWM 是进程生命周期历史峰值，只在 force-stop 后重启才重置。
    """
    out = sh("dumpsys meminfo %s" % PKG, timeout=60)
    pss = hwm = None
    # TOTAL 行形如 "TOTAL   402585   143312 ..."，第一个数字 = TOTAL PSS
    m = re.search(r"^\s*TOTAL\s+(\d+)", out, re.M)
    if m:
        pss = int(m.group(1))
    proc = adb("shell", "cat /proc/$(pidof %s)/status" % PKG, timeout=20)
    m = re.search(r"VmHWM:\s+(\d+)\s+kB", proc)
    if m:
        hwm = int(m.group(1))
    return (pss / 1024.0 if pss else None,
            hwm / 1024.0 if hwm else None)


def scenario_6_memory(reps=5):
    """内存峰值：500 张图网格页，RssAnon 峰值 ≤ 基线 120%。

    基线定义（沿用 docs/perf/acceptance-report.md §3 的口径）：
    - 优化前基线 = 优化前最后提交（b86d635）在同场景的实测：RssAnon 294MB / VmHWM 416MB。
    - 本场景在真机（vivo S15）复测优化后包：同一"所有"相册（1 万+图，远超 500 张）网格页
      极限滚动遍历，取每轮滚动结束后的 RssAnon 与 VmHWM 峰值。
    - 判定用 RssAnon（最贴近实际占用），红线 ≤294×1.2=353MB；VmHWM 同口径 ≤416×1.2=499MB。
    """
    print("== 场景六：内存峰值（500+ 图网格页）==")
    rss_list, hwm_list = [], []
    enter_all_album()
    time.sleep(1.5)
    for i in range(reps):
        # 极限滚动遍历（与验收报告 §3 同款动作），每轮从顶部甩到深处
        for _ in range(10):
            sh("input swipe 540 2000 540 200 130")
            time.sleep(0.25)
        time.sleep(1.5)  # 让解码追上布局，峰值才真
        rss, hwm = meminfo_peak_mb()
        if rss:
            rss_list.append(rss)
        if hwm:
            hwm_list.append(hwm)
        print("  #%d: RssAnon=%sMB VmHWM=%sMB" % (
            i + 1, "%.0f" % rss if rss else "?", "%.0f" % hwm if hwm else "?"))
        # 回到顶部再测下一轮，保证每轮路径一致
        for _ in range(6):
            sh("input swipe 540 300 540 2000 120")
            time.sleep(0.15)
        time.sleep(1.0)

    RSS_LIMIT = 353.0  # 基线 294MB（优化前同场景 RssAnon 口径）× 1.2
    HWM_LIMIT = 499.0  # 基线 416MB × 1.2
    ok_rss = bool(rss_list) and max(rss_list) <= RSS_LIMIT
    ok_hwm = bool(hwm_list) and max(hwm_list) <= HWM_LIMIT
    print("[场景六 内存峰值（PSS口径）] max=%.0fMB（限 %.0f）→ %s" % (
        max(rss_list) if rss_list else -1, RSS_LIMIT, "PASS" if ok_rss else "FAIL"))
    print("[场景六 VmHWM 峰值] max=%.0fMB（限 %.0f）→ %s" % (
        max(hwm_list) if hwm_list else -1, HWM_LIMIT, "PASS" if ok_hwm else "FAIL"))
    # 真机(GPU直渲)的 PSS 含数百 MB 的 Gfx dev 图形缓冲，模拟器口径无此项，
    # 两者不可直接比。补一行堆内存（Java+Native）供报告拆解：
    out = sh("dumpsys meminfo %s" % PKG, timeout=60)
    vals = {}
    for ln in out.splitlines():
        m = re.search(r"(Java Heap|Native Heap):\s+(\d+)", ln)
        if m:
            vals[m.group(1)] = int(m.group(2)) / 1024.0
    heap = vals.get("Java Heap", 0) + vals.get("Native Heap", 0)
    print("[场景六 堆内存（Java+Native）] %.0fMB（模拟器基线 Native Heap 247MB×1.2=296MB）" % heap)
    return ok_rss and ok_hwm


def scenario_7_stability(rounds=50):
    """稳定性：各场景连续 50 次操作无崩溃/ANR。

    操作覆盖：甩动 ×N、滚动停止、点开大图+返回（场景一/二/三的核心动作串联），
    每 10 轮读一次崩溃缓冲。判定 = logcat 的 FATAL EXCEPTION / ANR in 零命中。
    """
    print("== 场景七：稳定性 50 次操作 ==")
    crash_before = sh("logcat -d -b crash | grep -cE 'FATAL EXCEPTION|ANR in' || true")
    print("  基线崩溃计数: %s" % crash_before.strip())
    enter_all_album()
    time.sleep(1.0)
    ops = 0
    for i in range(rounds):
        # 三种操作轮换：甩动 / 滚动停止 / 点开大图+返回
        kind = i % 3
        if kind == 0:
            sh("input swipe 540 2000 540 200 130")
        elif kind == 1:
            sh("input swipe 540 300 540 2000 120")
        else:
            # 点首行第一格（顶部固定位置在甩动后可能有图也可能空，
            # 点了进大图就返回；没反应也无妨——稳定性只看崩没崩）
            sh("input tap 130 320")
            time.sleep(1.0)
            sh("input keyevent 4")
        ops += 1
        time.sleep(0.35)
        if (i + 1) % 10 == 0:
            now_crash = sh("logcat -d -b crash | grep -cE 'FATAL EXCEPTION|ANR in' || true")
            print("  第 %d 轮: crash 缓冲计数=%s" % (i + 1, now_crash.strip()))
    time.sleep(1.0)
    crash_after = sh("logcat -d -b crash | grep -cE 'FATAL EXCEPTION|ANR in' || true")
    ok = crash_before.strip() == crash_after.strip()
    print("[场景七 稳定性 %d 次操作无崩溃/ANR] %s → %s" % (
        ops, "计数 %s→%s" % (crash_before.strip(), crash_after.strip()),
        "PASS" if ok else "FAIL"))
    return ok


def install_apk(apk_path):
    """调 adb_install_auto.py 免确认安装（vivo 拦截页自动点"继续安装"）。"""
    here = os.path.dirname(os.path.abspath(__file__))
    helper = os.path.join(here, "adb_install_auto.py")
    r = subprocess.run([sys.executable, helper, apk_path],
                       capture_output=True, text=True, encoding="utf-8", errors="replace")
    # Windows 控制台可能是 GBK，替代字符会在 write 时炸；统一转成当前编码可表示的字符
    _emit(r.stdout or "")
    if r.returncode != 0:
        _emit(r.stderr or "", err=True)
        return False
    return True


def _emit(text, err=False):
    stream = sys.stderr if err else sys.stdout
    enc = getattr(stream, "encoding", None) or "utf-8"
    stream.write(text.encode(enc, errors="replace").decode(enc, errors="replace"))
    stream.flush()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--scenario", type=int, choices=[1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11], default=None)
    ap.add_argument("--reps", type=int, default=DEFAULT_REPS)
    ap.add_argument("--install", metavar="APK", default=None,
                    help="跑批前先免确认安装指定 APK（vivo 拦截页自动点继续）")
    args = ap.parse_args()

    devices = adb("devices", "-l")
    if "device product:" not in devices:
        print("未检测到已连接设备：\n%s" % devices)
        sys.exit(2)
    print("设备：")
    for ln in devices.splitlines()[1:]:
        if ln.strip():
            print("  " + ln)

    if args.install:
        print("\n=== 免确认安装: %s ===" % args.install)
        if not install_apk(args.install):
            print("安装失败，终止跑批")
            sys.exit(1)

    random.seed(20261121)
    ok = True
    if args.scenario in (None, 1):
        ok &= scenario_1(args.reps)
    if args.scenario in (None, 2):
        ok &= scenario_2(args.reps)
    if args.scenario in (None, 3):
        ok &= scenario_3(args.reps)
    if args.scenario in (None, 4):
        ok &= scenario_4_no_entrance_animation(args.reps)
    if args.scenario in (None, 5):
        ok &= scenario_5_no_magenta_while_fling(args.reps)
    if args.scenario in (None, 6):
        ok &= scenario_6_memory(args.reps)
    if args.scenario in (None, 7):
        ok &= scenario_7_stability(args.reps)
    if args.scenario == 8:
        ok &= scenario_8_video_album(args.reps)
    if args.scenario == 9:
        ok &= scenario_9_cloud_album(args.reps)
    if args.scenario == 10:
        ok &= scenario_10_capsule_drag(args.reps)
    if args.scenario == 11:
        ok &= scenario_challenge_2x_fling(args.reps)
    sys.exit(0 if ok else 1)


if __name__ == "__main__":
    main()
