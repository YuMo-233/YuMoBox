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
# 只认英文稳定特征：Windows 中文系统的"另一个程序正在使用此文件"是 GBK 字节，
# 经 UTF-8 解码后变乱码，字符串匹配永远不中（实测踩过）。FileSystemException
# + classes.dex / minify 是 dex 被占用的可靠指纹。
LOCK_SIGS = ("another process", "FileSystemException", "minifyChromaWithR8")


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
        locked = "FileSystemException" in out and any(s in out for s in LOCK_SIGS)
        if not locked:
            # 只打"真正的错误"：Kotlin 编译错误(e:)、Gradle 的 What went wrong 段，
            # 或最后的若干行。整屏日志刷过来只会把错误行埋掉。
            lines = out.splitlines()
            picked = [ln for ln in lines if ln.startswith("e: ")]
            if not picked:
                try:
                    i = lines.index("FAILURE: Build failed with an exception.")
                    picked = lines[i:i + 12]
                except ValueError:
                    picked = lines[-25:]
            sys.stdout.write("\n".join(picked) + "\n")
            print(f"[build] {args.task} 失败（非 dex 锁），不重试")
            return rc
        print(f"[build] dex 文件锁（第 {attempt}/{args.retries} 次）→ 停 daemon 后重试")
        run([gradlew, "--stop"])
        time.sleep(3)
    print(f"[build] 重试 {args.retries} 次仍失败")
    return 1


if __name__ == "__main__":
    sys.exit(main())