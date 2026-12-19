#!/usr/bin/env python3
"""Item 473: 决定本次 CI 要跑哪些单元测试（速度优先，不做全量依赖图分析）。

判定顺序（写死，Item 473 定案）：
  1. 改动集为空 / 全为 *.md 或 docs/**            -> skip（只编译，不跑测试）
  2. 只改版本号，且同 headSha 上一轮 CI 绿        -> skip（只 assembleDebug）
  3. 命中公共基础层（跨切面硬底线）               -> full（全量测试）
  4. 其余：按改动文件所在包推导 --tests 过滤       -> packages
  5. 推导不到包 / 改动落在非源码面                -> full（并在 summary 打印原因）

说明：第 2 条排在「公共基础层」之前，是因为版本号历史上一度写在
app/build.gradle.kts（属于公共基础层），不前置的话版本号豁免永远不可达。
仓库现在版本号在 app/src/main/AndroidManifest.xml（见 ADR 0017），两个位置都认。
"""

import argparse
import json
import os
import re
import subprocess
import sys

BASE_PKG = "com.example.yumoflatimagemanager"
MAIN_BASE = "app/src/main/java/" + BASE_PKG.replace(".", "/")
TEST_BASE = "app/src/test/java/" + BASE_PKG.replace(".", "/")

# 公共基础层：全局配置 / 常量 / 工具库 / 公共数据模型·协议 / 构建脚本。
# 命中就无条件全量（跨切面硬底线）。
BASELINE_EXACT = {
    "gradle.properties",
    "settings.gradle.kts",
    "build.gradle.kts",
    "gradle/libs.versions.toml",
    "gradle/wrapper/gradle-wrapper.properties",
    "gradle/wrapper/gradle-wrapper.jar",
    "gradlew",
    "gradlew.bat",
    "app/build.gradle.kts",
    "app/proguard-rules.pro",
}
BASELINE_PREFIXES = (
    MAIN_BASE + "/utils/",
    MAIN_BASE + "/data/model/",
    MAIN_BASE + "/data/local/",
)
BASELINE_SUFFIXES = (
    "/build.gradle.kts",
    "/settings.gradle.kts",
    "/libs.versions.toml",
    "/gradle.properties",
    "/gradle-wrapper.properties",
)

VERSION_FILES = {
    "app/build.gradle.kts",
    "app/src/main/AndroidManifest.xml",
}
VERSION_LINE_RE = re.compile(r"^\s*(versionCode|versionName)\b")

GRADLE = "./gradlew"
BASE_FLAGS = ["--console=plain", "--build-cache"]


def run(cmd, check=False):
    proc = subprocess.run(cmd, capture_output=True, text=True)
    if check and proc.returncode != 0:
        raise RuntimeError("%s -> %s\n%s" % (" ".join(cmd), proc.returncode, proc.stderr))
    return proc


def list_changed_files(before, sha):
    """返回改动文件列表。取不到就返回 None（调用方回退全量）。"""
    if not before or not sha:
        return None
    # 新建分支首次 push 时 before 是全 0，git diff 必然失败，直接回退全量。
    if set(before.strip()) == {"0"}:
        return None
    proc = run(["git", "diff", "--name-only", before, sha])
    if proc.returncode != 0:
        return None
    return [l for l in proc.stdout.splitlines() if l.strip()]


def is_docs(path):
    return path.endswith(".md") or path.startswith("docs/")


def is_baseline(path):
    if path in BASELINE_EXACT:
        return True
    if path.startswith(BASELINE_PREFIXES):
        return True
    if path.endswith(BASELINE_SUFFIXES):
        return True
    # 改 CI 自身 / 选择脚本 / 构建辅助脚本：影响所有测试的选择口径，按跨切面处理。
    if path.startswith(".github/"):
        return True
    if path.startswith("scripts/"):
        return True
    return False


def only_version_lines(before, sha, path):
    """该文件的 diff 是否只动 versionCode / versionName。"""
    proc = run(["git", "diff", "-U0", before, sha, "--", path])
    if proc.returncode != 0:
        return False
    touched = 0
    for line in proc.stdout.splitlines():
        if line.startswith("+++") or line.startswith("---"):
            continue
        if line.startswith("+") or line.startswith("-"):
            touched += 1
            if not VERSION_LINE_RE.match(line[1:]):
                return False
    return touched > 0


def prior_run_green(branch, sha):
    """同 headSha 的上一轮 CI 是否绿。查不到 / 未绿 -> False（不豁免）。"""
    if not branch or not sha:
        return False
    proc = run([
        "gh", "run", "list",
        "--branch", branch,
        "--limit", "20",
        "--json", "headSha,conclusion,workflowName,databaseId",
    ])
    if proc.returncode != 0:
        sys.stderr.write("gh run list 失败，按未绿处理：%s\n" % proc.stderr.strip())
        return False
    try:
        runs = json.loads(proc.stdout)
    except ValueError:
        return False
    for item in runs:
        if item.get("headSha") != sha:
            continue
        if item.get("conclusion") == "success":
            return True
    return False


def test_dirs():
    """测试源码里实际存在「测试类」（*Test.kt）的目录集合（相对 TEST_BASE，含空串）。

    只看 *Test.kt：只含测试公用设施（TestApplication/Rule/testutil）的目录不算
    可裁剪的测试面，否则 --tests 会匹配到 0 个类，Gradle 直接报
    "No tests found for given includes" 把流水线判红。
    """
    dirs = set()
    root = TEST_BASE
    if not os.path.isdir(root):
        return dirs
    for cur, _dirnames, filenames in os.walk(root):
        if any(f.endswith("Test.kt") for f in filenames):
            rel = os.path.relpath(cur, root).replace(os.sep, "/")
            dirs.add("" if rel == "." else rel)
    return dirs


def longest_test_prefix(rel_dir, dirs):
    """从改动文件的目录往上找最近的有测试的目录；空串代表测试根（=全量）。"""
    parts = [p for p in rel_dir.split("/") if p]
    for i in range(len(parts), -1, -1):
        cand = "/".join(parts[:i])
        if cand in dirs:
            return cand
    return None


def plan_packages(changed):
    """按包推导 --tests 过滤。返回 (filters, reason_or_None)。"""
    dirs = test_dirs()
    filters = []
    unresolved = []
    for path in changed:
        if path.startswith(TEST_BASE + "/"):
            rel = path[len(TEST_BASE) + 1:]
            filename = rel.rsplit("/", 1)[-1]
            rel_dir = rel.rsplit("/", 1)[0] if "/" in rel else ""
            if not filename.endswith("Test.kt"):
                # 测试公用设施（TestApplication/Rule/testutil 等）：跨切面，回退全量。
                return None, "改动 %s 属测试公用设施，无法限定到单个测试类" % path
            if rel_dir.split("/")[0] == "testutil":
                return None, "改动测试公用工具 %s，回退全量" % path
            fqn = BASE_PKG + ("." + rel_dir.replace("/", ".") if rel_dir else "") + "." + filename[:-3]
            filters.append(fqn)
            continue
        if not path.startswith(MAIN_BASE + "/"):
            # 资源、清单、assets、macrobenchmark 等：影响面无法按包收窄。
            return None, "改动 %s 不在单测源码树内，无法按包收窄" % path
        rel = path[len(MAIN_BASE) + 1:]
        rel_dir = rel.rsplit("/", 1)[0] if "/" in rel else ""
        prefix = longest_test_prefix(rel_dir, dirs)
        if prefix is None:
            unresolved.append(path)
            continue
        if prefix == "":
            return None, "改动 %s 属于源码根包面（无同名测试包），回退全量" % path
        filters.append(BASE_PKG + "." + prefix.replace("/", ".") + ".*")
    deduped = sorted(set(filters))
    if not deduped:
        if unresolved:
            return None, "改动 %d 个文件推导不到任何测试包（示例：%s），回退全量" % (len(unresolved), unresolved[0])
        return None, "没有可用的 --tests 过滤条件，回退全量"
    return deduped, None


def build_command(mode, filters):
    args = [GRADLE, "assembleDebug"]
    if mode != "skip":
        args.append("testDebugUnitTest")
    for f in filters:
        args.extend(["--tests", f])
    args.extend(BASE_FLAGS)
    return args


def shell_script(args):
    quoted = " ".join("\"%s\"" % a if any(c in a for c in "* $#") else a for a in args)
    return "#!/usr/bin/env bash\nset -euo pipefail\n%s\n" % quoted


def emit(key, value):
    out = os.environ.get("GITHUB_OUTPUT")
    if out:
        with open(out, "a", encoding="utf-8") as fh:
            fh.write("%s=%s\n" % (key, value))
    else:
        print("[%s=%s]" % (key, value))


def summarize(rows, mode, reason, changed, args):
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    md = ["## 测试范围判定", "", "| 项 | 值 |", "| --- | --- |"]
    md.append("| 改动文件数 | %d |" % len(changed))
    md.append("| 判定分支 | `%s` |" % mode)
    md.append("| 判定依据 | %s |" % reason)
    md.append("| 实际命令 | `%s` |" % " ".join(args))
    md.append("| 生效 --tests | %d 条 |" % sum(1 for a in args if a == "--tests"))
    md.extend(["", "<details><summary>改动文件</summary>", "", "```"])
    md.extend(changed if changed else ["(空)"])
    md.extend(["```", "", "</details>", ""])
    text = "\n".join(md)
    if summary:
        with open(summary, "a", encoding="utf-8") as fh:
            fh.write(text + "\n")
    else:
        print(text)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--changed-files", help="自测用：从文件读改动列表，不调 git")
    ap.add_argument("--before", default=os.environ.get("BEFORE_SHA", ""))
    ap.add_argument("--sha", default=os.environ.get("BASE_SHA", ""))
    ap.add_argument("--branch", default=os.environ.get("BRANCH", ""))
    ap.add_argument("--out-script", default=os.path.join(os.environ.get("RUNNER_TEMP", "/tmp"), "gradle-cmd.sh"))
    ap.add_argument("--dry-run", action="store_true", help="只打印，不写 GH 输出")
    args_cli = ap.parse_args()

    if args_cli.dry_run:
        os.environ.pop("GITHUB_OUTPUT", None)
        os.environ.pop("GITHUB_STEP_SUMMARY", None)

    before = (args_cli.before or "").strip()
    sha = (args_cli.sha or "").strip()

    if args_cli.changed_files:
        with open(args_cli.changed_files, encoding="utf-8") as fh:
            changed = [l.strip() for l in fh if l.strip()]
        fetch_ok = True
    else:
        changed = list_changed_files(before, sha)
        fetch_ok = changed is not None

    mode = "full"
    reason = ""
    filters = []

    if not fetch_ok:
        mode = "full"
        reason = "取不到改动集（workflow_dispatch 无 before / force-push / 历史缺失），回退全量"
        changed = []
    elif not changed:
        mode = "skip"
        reason = "改动集为空，跳过测试，仅编译打包"
    elif all(is_docs(p) for p in changed):
        mode = "skip"
        reason = "改动全部为 *.md / docs/**（纯文档），跳过测试，仅编译打包"
    elif (len(changed) == 1 and changed[0] in VERSION_FILES
          and before and only_version_lines(before, sha, changed[0])):
        # 版本号豁免必须在公共基础层之前判定：app/build.gradle.kts 本身属于公共基础层。
        if prior_run_green(args_cli.branch, sha):
            mode = "skip"
            reason = "只改版本号（%s）且同提交上一轮 CI 绿，跳过测试，仅编译打包" % changed[0]
        else:
            mode = "full"
            reason = "只改版本号（%s），但同提交查不到绿色上一轮 run，不豁免，跑全量" % changed[0]
    else:
        hits = [p for p in changed if is_baseline(p)]
        if hits:
            mode = "full"
            reason = "命中公共基础层（%s），跨切面硬底线跑全量" % ", ".join(sorted(set(hits))[:3])
        else:
            filters, fallback = plan_packages(changed)
            if fallback:
                mode = "full"
                filters = []
                reason = fallback
            else:
                mode = "packages"
                reason = "按改动所在包裁剪（%d 个包），多包取并集" % len(filters)

    cmd = build_command(mode, filters)
    script = shell_script(cmd)
    out_dir = os.path.dirname(args_cli.out_script)
    if out_dir:
        os.makedirs(out_dir, exist_ok=True)
    with open(args_cli.out_script, "w", encoding="utf-8", newline="\n") as fh:
        fh.write(script)

    emit("mode", mode)
    emit("reason", reason)
    emit("changed_count", str(len(changed)))
    emit("test_filter_count", str(len(filters)))
    emit("command", " ".join(cmd))
    summarize(None, mode, reason, changed, cmd)
    return 0


if __name__ == "__main__":
    sys.exit(main())
