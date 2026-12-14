#!/usr/bin/env python3
"""把 app 的测试类按历史耗时均衡分成 N 片，输出第 K 片的 surefire -Dtest 值（逗号分隔的类全名）。

GitHub Actions 的 backend-app 矩阵每片跑一份（.github/workflows/ci.yml）。
- 测试类：app/src/test/java 下按 surefire 缺省规则命名的类（Test* / *Test / *Tests / *TestCase），
  不含中国站整链测试 com.yuanyuan.cnsite（它们在 cn-site-test 执行里单独一个 JVM，只在第 1 片跑）
- 耗时：scripts/ci/app-test-timings.tsv；表里没有的类按缺省耗时（表中位数）估算
- 分法：按耗时从大到小，每次放进当前总耗时最小的一片（贪心）；同一输入总是得到同一结果

用法：shard_app_tests.py <片数> <第几片，从 1 起> [--list]（--list 每行一个类并附耗时，便于查看）
"""
import os
import re
import statistics
import sys

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
TEST_ROOT = os.path.join(ROOT, "app", "src", "test", "java")
TIMINGS = os.path.join(ROOT, "scripts", "ci", "app-test-timings.tsv")
NAME = re.compile(r"^(Test\w*|\w+Test|\w+Tests|\w+TestCase)\.java$")
EXCLUDED_PACKAGES = ("com.yuanyuan.cnsite.",)


def test_classes(test_root=TEST_ROOT):
    found = []
    for dirpath, _, files in os.walk(test_root):
        for f in files:
            if not NAME.match(f):
                continue
            rel = os.path.relpath(os.path.join(dirpath, f), test_root)
            fqn = rel[: -len(".java")].replace(os.sep, ".")
            if not fqn.startswith(EXCLUDED_PACKAGES):
                found.append(fqn)
    return sorted(found)


def load_timings(path=TIMINGS):
    timings = {}
    if os.path.exists(path):
        with open(path, encoding="utf-8") as fh:
            for line in fh:
                if line.startswith("#") or not line.strip():
                    continue
                name, secs = line.rstrip("\n").split("\t")
                timings[name] = float(secs)
    return timings


def shard(classes, timings, n):
    default = statistics.median(timings.values()) if timings else 10.0
    weighted = sorted(((timings.get(c, default), c) for c in classes), key=lambda t: (-t[0], t[1]))
    shards = [[0.0, i, []] for i in range(n)]
    for secs, c in weighted:
        target = min(shards, key=lambda s: (s[0], s[1]))
        target[0] += secs
        target[2].append((c, secs))
    return [s[2] for s in shards]


def main(argv):
    args = [a for a in argv if not a.startswith("--")]
    if len(args) != 2:
        print(__doc__, file=sys.stderr)
        return 2
    n, k = int(args[0]), int(args[1])
    if n < 1 or not 1 <= k <= n:
        print("片数须 ≥ 1，第几片须在 1..片数", file=sys.stderr)
        return 2
    part = shard(test_classes(), load_timings(), n)[k - 1]
    if "--list" in argv:
        for c, secs in part:
            print(f"{c}\t{secs:.0f}")
        print(f"# 合计约 {sum(s for _, s in part):.0f} 秒，{len(part)} 个类", file=sys.stderr)
    else:
        print(",".join(c for c, _ in part))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
