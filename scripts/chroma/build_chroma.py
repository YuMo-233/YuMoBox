#!/usr/bin/env python3
"""chroma 变体编译：自动处理 R8 dex 文件锁。

为什么需要这个包装：Windows 上 `minifyChromaWithR8` 偶发
  java.nio.file.FileSystemException: app\\build\\intermediates\\dex\\chroma\\minifyChromaWithR8\\classes.dex:
  另一个程序正在使用此文件，进程无法访问。
原因是上一个 Gradle daemon 还持有 dex 句柄。人工处理 = 停 daemon + 等 + 重跑，
已经重复踩过多次，故固化成脚本：检出该错误 → `gradlew --stop` → 退避重试。

用法：
  python scripts/chroma/build_chroma.py            # 默认 assembleChroma
  python scripts/chroma/build_chroma.py --task assembleChroma --retries 4
退出码：0 成功；非 0 失败（并打印最后 40 行输出）。
"""
import argparse
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
LOCK_SIG = "another process"  # 只看英文片段，中文系统文案编码不稳
LOCK_SIG_CN = "另一个程序正在使用此文件"


def run(cmd):
    p = subprocess.run(cmd, cwd=str(ROOT), capture_output=True,
                       text=True, encoding="utf-8", errors="replace")
    return p.returncode, (p.stdout or "") + (p.stderr or "")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--task", default="assembleChroma")
    ap.add_argument("--retries", type=int, default=4)
    args = ap.parse_args()

    gradlew = str(ROOT / ("gradlew.bat" if sys.platform == "win32" else "gradlew"))
    for attempt in range(1, args.retries + 1):
        rc, out = run([gradlew, args.task])
        if rc == 0:
            print(f"[build] {args.task} OK（第 {attempt} 次）")
            return 0
        locked = LOCK_SIG in out or LOCK_SIG_CN in out
        if not locked:
            print("\n".join(out.splitlines()[-40:]))
            print(f"[build] {args.task} 失败（非 dex 锁），不重试")
            return rc
        print(f"[build] dex 文件锁（第 {attempt}/{args.retries} 次）→ 停 daemon 后重试")
        run([gradlew, "--stop"])
        time.sleep(3)
    print(f"[build] 重试 {args.retries} 次仍失败")
    return 1


if __name__ == "__main__":
    sys.exit(main())