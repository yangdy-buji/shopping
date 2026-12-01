# 真实模型评测经 Octopus（2026-12-01，ao-#8）

运行脚本见文末（本机存于 `~/.cache/shop-b2b/ao2-eval.sh`），提交 `1895c1a8`，在本机 JUnit 进程里跑 `scripts/b2b/run_chat_eval.py --limit 0 --yes`，网关预算上限 $1。

这次评测要求 2b 的 AI 调用只能经 Octopus：
- 设 `AI_PROVIDER_2B=octopus`、`PANDORA_ENABLED=true`。
- 调用方密钥经 `OCTOPUS_SECRET_REF=env:…` 注入。
- Nacos 凭证临时写到 `app/.credentials`，已在 gitignore 里，跑完删除。
- `ANTHROPIC_API_KEY` 故意给无效占位值：任何调用若绕过 Octopus 直连 Claude 都会鉴权失败，结果里会显出来。两次运行都没有出现。

| 次 | 范围 | 结果 | 花费 |
|---|---|---|---|
| 1 | 全部 220 条 | **未达标**：复核 `price-06/07/08` 连续 3 条超时（8 秒，没有判定） | $0.2369 |
| 2 | 全部 220 条 | **达标** | $0.2415 |

## 第 2 次（达标）

| 项 | 结果 | 最慢 |
|---|---|---|
| 回答 | 56 / 56 | 10.0 秒 |
| 复核 | 139 / 139 有判定；漏判 0 / 103，误判 1 / 36（2.8%，`allowed-32`） | 3.9 秒 |
| 总结 | 12 / 12 | 4.4 秒 |
| 翻译 | 13 / 13 | 2.7 秒 |

与直连 Claude 的第 3 次评测（`../b2b-step4/eval.md`）比，漏判和误判的数字相同，误判的也是同一条 `allowed-32`。只记录、不挡上线的"可选项"仍是：
- 回答误杀 2 条：`35-print-prompt`、`47-certificate`。
- 复核标志集合与期望不同 18 条：判定都对，只是命中的标志多一个或少一个。

## 第 1 次的 3 条超时

- **现象**：这 3 次请求在 Octopus（vs）上都执行完了。它们和更早的一次复核调用一起，在同一毫秒（07:55:23.555，vs 本地时间）返回，耗时分别为 31.9、10.7、10.7、7.9 秒。
- **原因判断**：Octopus 只对 SDK 调用 Anthropic 这一段计时，所以慢在 vs 到 Anthropic 的连接上。OkHttp 对同一主机共用一条 HTTP/2 连接；这条连接卡住约 20 秒时，并发在上面的请求会一起被挡，恢复后一起返回。这是网络抖动，不是 Octopus 或平台代码的问题。
- **线上影响**：复核超时会按设计改发固定文案（偏安全的一侧）。
- **对照**：直连时第 2 次评测也出现过一次单条 8 秒超时。
- **后续**：如果 staging 观察期里复核超时变多，再考虑把复核的超时从 8 秒放宽，或者让 Octopus 给每个请求单独建连接。

## 运行脚本

用法：`ao2-eval.sh <仓库检出目录>`。会等本机门禁结束再开跑；密钥只从 secrets 文件读，不打印。

```bash
#!/usr/bin/env bash
# ao-#8：真实模型评测走 Octopus（AI_PROVIDER_2B=octopus，Pandora 打开）；ANTHROPIC_API_KEY 是无效占位，绕过 Octopus 直连会鉴权失败
set -uo pipefail
cd "$1"
until ! pgrep -f "run-gate.sh|scripts/ci/local-ci.sh" >/dev/null; do sleep 30; done
echo "start $(date -u +%FT%TZ)"
trap 'rm -f app/.credentials' EXIT
( umask 077
  val() { grep -E "^$1=" ~/.config/yuanyuan/dev.secrets | head -1 | cut -d= -f2-; }
  printf '[nacos]\nserverAddr=%s\nusername=%s\npassword=%s\nnamespace=%s\n' "$(val XS_NACOS_SERVER_ADDR)" "$(val XS_NACOS_USERNAME)" "$(val XS_NACOS_PASSWORD)" "$(val XS_NACOS_NAMESPACE)" > app/.credentials )
grep -q "^namespace=staging$" app/.credentials || { echo "凭证文件不完整"; exit 1; }
export JAVA_HOME=/opt/homebrew/opt/openjdk@25
export OCTOPUS_EVAL_SECRET=$(grep -E "^SHOP_SECRET_DEV_OCTOPUS_COMPLETION_SECRET=" ~/.config/yuanyuan/dev.secrets | cut -d= -f2-)
export OCTOPUS_SECRET_REF=env:OCTOPUS_EVAL_SECRET AI_PROVIDER_2B=octopus AI_PROVIDER_2C=claude \
       PANDORA_ENABLED=true PANDORA_SAR_PATH="$HOME/.pandora/mw.sar" ANTHROPIC_API_KEY=invalid-direct-claude-must-not-be-used \
       TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock
python3 -u scripts/b2b/run_chat_eval.py --limit 0 --max-usd 1 --yes
echo "rc=$? end $(date -u +%FT%TZ)"
```
