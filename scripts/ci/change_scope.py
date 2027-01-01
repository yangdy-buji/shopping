#!/usr/bin/env python3
"""门禁按改动范围的模式判定（用户 2026-11-19 批准；设计变更 platform-spi #80；「相关」与 images 按需：用户 2026-11-30 批准，#930）。

用法：
  change_scope.py <基线分支>            第一行输出模式：`frontend`（仅前端）、`backend`（仅后端）、`related`（相关）、
                                        `related-frontend`（相关含前端）或 `full`（全量），
                                        其后几行是理由；退出 0。
  change_scope.py --images <基线分支>   第一行输出 `images`（要跑镜像构建）或 `skip`（未改镜像相关），其后是理由；退出 0。
在仓库根目录执行，比对 `git diff --name-status -z -M <基线>...HEAD`。git 出错等无法判定时退出 2（调用方一律按全量 / 要跑镜像处理）。
纯文档另由同目录的 docs_only.py 判定，local-ci 先判纯文档、再用本脚本。

三级后端模式 related ⊂ backend ⊂ full：
- 「相关」：除文档外，每个改动都能落到一个“可相关单元”（related_unit）：非全局的业务模块 modules/<m>/、接口模块 web/<w>/、
  不随集成测试缺省加载的接入包、app 里具体的测试类（不含共享夹具）。此时 backend-verify 只跑改动模块及其下游模块的单测、
  app 里引用改动模块的集成测试与固定核心集（选择器 select_app_tests.py）。
- 「仅后端」：只改后端，但有改动落不到可相关单元（全局影响路径，见 GLOBAL_IMPACT 的说明，或 scripts/ops、deploy/ 等未登记路径），
  backend-verify 照旧整套。
- 「相关含前端」（用户 2026-12-01 批准放宽，platform-spi #931）：后端改动同「相关」都落在可相关单元，另有前端改动和 / 或
  OpenAPI 快照（frontend/api-client/openapi/**）。前端两道照跑，backend-verify 只跑相关测试；快照与代码的一致性由核心集里的
  AppIntegrationTest 比对。改接口的 PR（web/* + 快照 + 前端客户端）因此不再强制全量。
- 提示文案资源（common-core 的 i18n/messages*.properties，I18N_FILES）是可相关单元 `i18n`（#931）：只跑读文案资源的测试与
  引用改动 key / 旧文案的测试（选择器 select_app_tests.py），不再因 common-core 是全局路径而跑整套。
- 「全量」：见下。

每个改动路径归为四类之一：
- 文档：docs_only.is_doc_path 为真，不影响模式；
- 前端：frontend/ 下（含 frontend/ 下的 .md）；
- 后端：其余一切（Java、pom、db、scripts、deploy、.github、根目录配置……）；
- 两端：改了会让对方的测试或门禁结果变化的文件，全量（OpenAPI 快照例外，见「相关含前端」）：
  · 后端测试读取的前端文件 FRONTEND_READ_BY_BACKEND（OpenAPI 快照由 AppIntegrationTest 比对；admin-web 菜单由
    MenuPermissionAlignmentTest 比对）。改了对外接口必然改 OpenAPI 快照，因此“改了对外接口”一律全量；
  · 前端测试读取的后端文件 backend_read_by_frontend（buyer-web 的政策页测试读 db/migration 里政策页迁移）；
  · 门禁自身 GATE_FILES（scripts/ci/ 与 diff-coverage.sh：改了会改变各道的执行方式）。
新增、修改、复制看目标路径，删除看被删路径，重命名两端都算；类型变更（T）等其他状态一律全量。
全部是前端（可夹文档）为仅前端；全部是后端（可夹文档）为仅后端或相关；前端 / 快照与可相关的后端改动同时有为相关含前端；
其余（前端与有全局影响的后端都有、有“两端”文件、空 diff、全是文档）为全量。

各模式跳过的门禁由 local-ci.sh / merge-check.sh 定义：仅前端跳过 backend-verify、diff-coverage-backend；
仅后端跳过 frontend、diff-coverage-frontend。test_change_scope.py 另有守护：后端测试与前端测试里读对方目录的文件
都须在上面的清单里，新增这类读取而忘了登记会让脚本自测失败。
"""
from __future__ import annotations

import importlib.util
import subprocess
import sys
from pathlib import Path, PurePosixPath

_spec = importlib.util.spec_from_file_location("docs_only", Path(__file__).resolve().parent / "docs_only.py")
docs_only = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(docs_only)

DOC, FRONTEND, BACKEND, BOTH = "doc", "frontend", "backend", "both"

# 后端测试读取的前端文件（前缀匹配）
FRONTEND_READ_BY_BACKEND = (
    "frontend/api-client/openapi/",  # AppIntegrationTest：已提交的 OpenAPI 快照须与代码一致
    "frontend/admin-web/src/menu.tsx",  # MenuPermissionAlignmentTest：后台菜单与权限码对齐
)
# 改了可按「相关含前端」处理的“两端”文件：OpenAPI 快照（AppIntegrationTest 在核心集里，必跑）
RELATED_BOTH = ("frontend/api-client/openapi/",)
# 提示文案资源：可相关单元 `i18n`（#931）
I18N_FILES = ("common-core/src/main/resources/i18n/messages.properties", "common-core/src/main/resources/i18n/messages_zh_CN.properties")
I18N_UNIT = "i18n"
# 门禁自身
GATE_FILES = ("scripts/ci/", "scripts/diff-coverage.sh")

# ---- 「相关」模式（platform-spi #930）--------------------------------------------------------------------------------
# 全局影响路径：命中任一就不能按「相关」只跑部分测试（退回仅后端 / 全量，backend-verify 整套）。按 pom 依赖图与 app 测试的装配判断：
#   pom.xml（任何一个）            依赖与插件配置变更影响整个反应堆（含版本、测试依赖、surefire / jacoco 配置）
#   common-core/、common/          被 79 / 38 个模块依赖（金额、ID、i18n、Web 基础设施），所有上下文都装配
#   spi/（含 test-plugins）        shop-spi-base 被 71 个模块依赖；shop-spi-runtime 加载每个上下文的业务包
#   events/                        shop-events 被 34 个模块依赖，事件契约变更影响所有监听方
#   pricing-core/                  被 17 个模块依赖，下单、营销、结算、税的金额计算共用
#   modules/platform-config/       sys_config / feature_flag 每个模块都读；app 测试 55 个类直接引用 com.yuanyuan.config
#   channel/                       外部渠道适配（支付、物流、税、消息、客服）被 14–23 个模块依赖，且多以 HTTP 模拟服务间接走到
#   scenes/、默认加载的接入包       集成测试缺省包目录 target/payment-plugins（app/pom.xml unpack-payment-plugins）里的包每个 Spring 上下文
#                                  都会加载（关键包加载失败即启动失败），见 DEFAULT_LOADED_PLUGINS
#   plugins/shop-plugin-kit/       接入包公共库（#843），随包打进缺省加载的接入包的 lib/，见 PLUGIN_LIBRARIES
#   app/src/main/**、app/src/test/resources/**、app 测试里的非测试类（SharedMySql、*TestDoubles、*Support、*Stub、fixture/ 等共享夹具）
#   db/migration/**               迁移在每个集成测试上下文的新库上全部执行
#   scripts/ci/**、.github/**、admin-web menu.tsx 等既有“两端 / 门禁自身”规则（BOTH，直接全量；OpenAPI 快照见 RELATED_BOTH）
#   （common-core 的提示文案资源 I18N_FILES 例外：可相关单元 i18n，#931）
# 以上之外的后端路径（scripts/ops、deploy/、compose.yaml、infra/、third_party/、load/ 等）没有登记为可相关，同样退回仅后端。
GLOBAL_MODULES = ("modules/platform-config",)
# app/pom.xml unpack-payment-plugins 解压到 target/payment-plugins 的接入包（application-test.yml 缺省包目录）；
# test_change_scope.py 守护与 app/pom.xml 一致。plugins/ 下不在此列的（_template）可按「相关」处理。
DEFAULT_LOADED_PLUGINS = (
    "shop-plugin-payment-stripe", "shop-plugin-payment-paypal", "shop-plugin-payment-wechatpay", "shop-plugin-payment-alipay",
    "shop-plugin-tax-stripe", "shop-plugin-messaging-smtp",
    "shop-plugin-messaging-aliyun-sms", "shop-plugin-messaging-resend", "shop-plugin-messaging-ses", "shop-plugin-logistics-easypost", "shop-plugin-logistics-kdniao", "shop-plugin-logistics-sf", "shop-plugin-invoice-nuonuo", "shop-plugin-instant-kdniao", "shop-plugin-support-stub", "shop-plugin-ai-claude",
    "shop-plugin-analytics-posthog",
    "shop-plugin-supply-manual", "shop-plugin-trend-youtube", "shop-plugin-supply-cj", "shop-plugin-publish-ayrshare",
    "shop-plugin-publish-zernio",
)
# 接入包公共库（不是包，#843）：缺省加载的接入包依赖它，改了按全局处理；plugins/ 已在 IMAGE_PREFIXES 里，改了照样构建镜像
PLUGIN_LIBRARIES = ("shop-plugin-kit",)
# app 测试类的文件名（与 surefire 缺省 includes 一致）；不匹配的是共享夹具，改了按全局处理
APP_TEST_DIR = "app/src/test/java/"


def is_test_class_file(name: str) -> bool:
    if not name.endswith(".java") or "$" in name:
        return False
    stem = name[: -len(".java")]
    return stem.startswith("Test") or stem.endswith(("Test", "Tests", "TestCase"))


def related_unit(path: str) -> str | None:
    """可相关单元：模块目录（modules/<m>、web/<w>、plugins/<p>）或 `app-test:<路径>`；落不到可相关单元时返回 None。"""
    if path in I18N_FILES:
        return I18N_UNIT
    p = PurePosixPath(path)
    parts = p.parts
    if p.name == "pom.xml" or len(parts) < 3:
        return None
    top, name = parts[0], parts[1]
    if top == "app":
        if path.startswith(APP_TEST_DIR) and is_test_class_file(p.name) and "fixture" not in parts:
            return "app-test:" + path
        return None
    unit = f"{top}/{name}"
    if top == "modules" and unit not in GLOBAL_MODULES:
        return unit
    if top == "web":
        return unit
    if top == "plugins" and name not in DEFAULT_LOADED_PLUGINS and name not in PLUGIN_LIBRARIES:
        return unit
    return None


# ---- images 按需（platform-spi #930）：只有改了这些才构建镜像，否则记「跳过（未改镜像相关）」 -------------------------
# 前缀：接入包与场景包进 /app/plugins；deploy/（含 Pandora SAR 暂存目录）、第三方 Maven 仓库副本、app/docker、Maven Wrapper、门禁自身
IMAGE_PREFIXES = ("plugins/", "scenes/", "deploy/", "third_party/", "app/docker/", ".mvn/", "scripts/ci/")
IMAGE_FILES = ("mvnw", ".dockerignore", "scripts/collect-plugins.sh", "scripts/stage-pandora-sar.sh",
               "scripts/patch-pandora-sar.sh")
# 文件名：依赖清单、Dockerfile，前端镜像里复制的 nginx 配置与 Next 构建配置
IMAGE_NAMES = ("pom.xml", "package.json", "package-lock.json", "nginx.conf", "security-headers.conf.template")


def image_relevant(path: str) -> bool:
    name = PurePosixPath(path).name
    return (
        path in IMAGE_FILES
        or any(path.startswith(x) for x in IMAGE_PREFIXES)
        or name in IMAGE_NAMES
        or name.startswith("Dockerfile")
        or name.startswith("next.config.")
    )


def needs_images(entries: list[tuple[str, list[str]]]) -> tuple[bool, list[str]]:
    """返回 (是否要跑镜像构建, 理由)。空 diff、类型变更等无法判断的一律要跑。"""
    if not entries:
        return True, ["没有改动（空 diff 按要跑处理）"]
    hits: list[str] = []
    for status, paths in entries:
        if status[:1] not in ("A", "M", "D", "R", "C"):
            hits.append(f"{status}\t" + " -> ".join(paths))
            continue
        hits += [f"{status}\t{p}" for p in paths if image_relevant(p)]
    if hits:
        return True, ["以下改动影响镜像："] + hits[:20]
    return False, [f"{len(entries)} 项改动都不涉及镜像（Dockerfile、依赖清单、plugins/、scenes/、deploy/ 等）"]


def backend_read_by_frontend(path: str) -> bool:
    """前端测试读取的后端文件：buyer-web 政策页测试（policy-cms、policy-seed.generate）读 db/migration 下的政策页迁移。"""
    p = PurePosixPath(path)
    return p.parts[:2] == ("db", "migration") and "policy" in p.name


def classify_path(path: str) -> str:
    if docs_only.is_doc_path(path):
        return DOC
    if any(path == g or (g.endswith("/") and path.startswith(g)) for g in GATE_FILES):
        return BOTH
    if path.startswith("frontend/"):
        return BOTH if any(path.startswith(f) for f in FRONTEND_READ_BY_BACKEND) else FRONTEND
    return BOTH if backend_read_by_frontend(path) else BACKEND


def scope(entries: list[tuple[str, list[str]]]) -> tuple[str, list[str]]:
    """返回 (模式, 理由)。模式为 frontend / backend / related / related-frontend / full。"""
    if not entries:
        return "full", ["没有改动（空 diff 按全量）"]
    kinds: dict[str, list[str]] = {DOC: [], FRONTEND: [], BACKEND: [], BOTH: []}
    for status, paths in entries:
        kind = status[:1]
        if kind in ("A", "M", "D"):
            checked = [paths[0]]
        elif kind == "R":
            checked = paths
        elif kind == "C":
            checked = [paths[1]]
        else:  # T、U、X 等
            kinds[BOTH].append(f"{status}\t" + " -> ".join(paths))
            continue
        for p in checked:
            kinds[classify_path(p)].append(f"{status}\t{p}")
    loose_both = [e for e in kinds[BOTH] if any(e.split("\t", 1)[1].startswith(f) for f in RELATED_BOTH)]
    hard_both = [e for e in kinds[BOTH] if e not in loose_both]
    if hard_both:
        return "full", ["以下改动同时影响前后端或门禁自身："] + hard_both[:20]
    if kinds[FRONTEND] and not kinds[BACKEND] and not loose_both:
        return "frontend", [f"仅前端：{len(kinds[FRONTEND])} 个前端文件、{len(kinds[DOC])} 个文档"]
    units: set[str] = set()
    outside: list[str] = []
    for status, paths in entries:
        for p in paths:
            if classify_path(p) != BACKEND:
                continue
            u = related_unit(p)
            if u is None:
                outside.append(f"{status}\t{p}")
            else:
                units.add(u)
    unit_lines = ["  " + u for u in sorted(units)]
    if kinds[FRONTEND] or loose_both:
        front = f"前端 {len(kinds[FRONTEND])} 项、OpenAPI 快照 {len(loose_both)} 项"
        if outside:
            return "full", [f"{front}，后端 {len(kinds[BACKEND])} 项中以下有全局影响"] + outside[:10]
        if not units:
            return "full", [f"{front}，没有可相关的后端改动（只改快照按全量）"]
        return "related-frontend", [f"相关含前端：{front}；后端 {len(kinds[BACKEND])} 个文件都在可相关单元内、{len(kinds[DOC])} 个文档"] + unit_lines
    if kinds[BACKEND]:
        if not outside:
            return "related", [f"相关：{len(kinds[BACKEND])} 个后端文件都在可相关单元内、{len(kinds[DOC])} 个文档"] + unit_lines
        return "backend", [f"仅后端：{len(kinds[BACKEND])} 个后端文件、{len(kinds[DOC])} 个文档；以下改动有全局影响，backend-verify 整套"] + outside[:10]
    return "full", ["只有文档（应由 docs_only.py 判为纯文档），按全量"]


def diff_entries(base: str) -> list[tuple[str, list[str]]]:
    raw = subprocess.run(["git", "diff", "--name-status", "-z", "-M", f"{base}...HEAD"], check=True, capture_output=True).stdout
    return docs_only.parse_name_status(raw)


def main(argv: list[str]) -> int:
    images = len(argv) == 3 and argv[1] == "--images"
    if len(argv) != 2 and not images:
        print("用法：change_scope.py [--images] <基线分支>", file=sys.stderr)
        return 2
    try:
        entries = diff_entries(argv[-1])
    except (subprocess.CalledProcessError, ValueError) as e:
        print(f"无法判定，按全量门禁处理：{e}", file=sys.stderr)
        return 2
    if images:
        need, why = needs_images(entries)
        print("images" if need else "skip")
    else:
        mode, why = scope(entries)
        print(mode)
    for line in why:
        print("  " + line)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
