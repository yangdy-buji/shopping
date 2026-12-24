# shellcheck shell=bash
# 从摩天轮（MTL）配置中心下发本环境 secrets 文件（试点：staging，docs/runbook/mtl-config.md）。
# 由 scripts/deploy-dev-local.sh 在读取 env 文件与 load_local_overrides 之后、生成或读取 secrets 文件之前调用。
#
# env 文件（或 <SECRETS_DIR>/<环境>.local.env）中的设置：
#   MTL_CONFIG_MODE              off（缺省，不访问 MTL）| shadow | enforce
#   MTL_CONFIG_URL               MTL 地址，如 https://mtl.yangdy.com（只接受 https；127.0.0.1 / localhost 的 http 仅供测试）
#   MTL_CONFIG_CREDENTIAL_FILE   交付凭证文件（mtl_dlv_…，只读第一行），缺省 <SECRETS_DIR>/mtl-<环境>.credential，须 600
#   MTL_CONFIG_SHADOW_FILE       shadow 模式下 MTL 写出的文件，相对 SECRETS_DIR（须与 MTL 文件条目的目标路径一致）
#   MTL_FETCH_TIMEOUT            mtl-fetch 的时间上限（秒，缺省 120）；超时连同它起的子进程一起结束，按失败处理
#   MTL_FETCH_BIN                可选：指定 mtl-fetch 客户端（测试用）；缺省从 MTL 下载并按其 sha256 校验
#
# shadow：MTL 把文件写到影子路径，再与现有 SECRETS_FILE 按 KEY 比对，只报告 KEY 名；任何失败只警告，不影响部署。
# enforce：MTL 文件条目的目标路径就是 SECRETS_FILE；任何失败即中止部署（不会带着旧文件继续）；并导出
#          MTL_CONFIG_REQUIRED=1，ensure_secret 不再往 secrets 文件追加，缺项直接报错（须先在 MTL 录入后重新部署）。
#
# 安全：凭证与交付令牌只经 0600 的临时文件与环境变量传递，不出现在命令行参数和输出里；比对结果不含值。

mtl_config_warn() { echo "警告：MTL 配置中心：$*" >&2; }

# shadow 模式只警告、继续部署；enforce 模式报错、返回非零
mtl_config_fail() {
  if [ "${MTL_CONFIG_MODE:-off}" = enforce ]; then
    echo "错误：MTL 配置中心（enforce）：$*；已中止部署，secrets 文件未改动" >&2
    return 1
  fi
  mtl_config_warn "$*；shadow 模式继续部署"
  return 0
}

# 准备 mtl-fetch 客户端：从 MTL 下载并与服务端发布的 sha256 比对，结果打印路径
mtl_config_client() {
  local work=$1 sum got
  if [ -n "${MTL_FETCH_BIN:-}" ]; then
    printf '%s' "$MTL_FETCH_BIN"
    return 0
  fi
  curl -fsS --proto "$MTL_CONFIG_PROTO" --connect-timeout 10 --max-time 60 \
    -o "$work/mtl-fetch.sh" "$MTL_CONFIG_URL/api/v1/delivery/client/mtl-fetch.sh" || return 1
  sum=$(curl -fsS --proto "$MTL_CONFIG_PROTO" --connect-timeout 10 --max-time 30 \
    "$MTL_CONFIG_URL/api/v1/delivery/client/mtl-fetch.sh.sha256" | awk '{print $1}') || return 1
  got=$( (sha256sum "$work/mtl-fetch.sh" 2>/dev/null || shasum -a 256 "$work/mtl-fetch.sh") | awk '{print $1}')
  [ -n "$sum" ] && [ "$sum" = "$got" ] || { echo "mtl-fetch 校验和不一致" >&2; return 1; }
  printf '%s' "$work/mtl-fetch.sh"
}

# 两个 KEY=VALUE 文件按 KEY 比对（忽略空行、注释与顺序），只输出 KEY 名
mtl_config_compare() {
  python3 -I - "$1" "$2" <<'PY'
import sys
def load(path):
    out = {}
    for line in open(path, encoding="utf-8").read().splitlines():
        t = line.strip()
        if not t or t.startswith("#") or "=" not in t:
            continue
        k, v = t.split("=", 1)
        out[k.strip()] = v
    return out
mtl, local = load(sys.argv[1]), load(sys.argv[2])
only_mtl = sorted(set(mtl) - set(local))
only_local = sorted(set(local) - set(mtl))
diff = sorted(k for k in set(mtl) & set(local) if mtl[k] != local[k])
if not (only_mtl or only_local or diff):
    print(f"MTL 下发的文件与现有 secrets 一致（{len(mtl)} 项）")
    sys.exit(0)
print("MTL 下发的文件与现有 secrets 不一致（只列 KEY）：")
for title, keys in (("仅 MTL 有", only_mtl), ("仅本机有", only_local), ("值不同", diff)):
    if keys:
        print(f"  {title}：{', '.join(keys)}")
sys.exit(3)
PY
}

# 主机与 MTL 不一致的提醒（用户 2026-12-24 决定：主机为准，MTL 作备份，发现差异就提醒）。只含 KEY 名：
#   - 标记文件 $SECRETS_DIR/mtl-<环境>.drift（600，一致后自动删除），本机随时可查；
#   - 标准输出一行 GitHub Actions 警告（经 deploy-remote 的 ssh 原样回到 runner，显示在工作流摘要）；
#   - 一行固定前缀 MTL_CONFIG_DRIFT，deploy-staging 工作流据此开或更新 issue（标签 mtl-config-drift）。
mtl_config_drift_file() { printf '%s' "$SECRETS_DIR/mtl-$1.drift"; }

mtl_config_report_drift() {
  local env=$1 report=$2 file keys
  file=$(mtl_config_drift_file "$env")
  ( umask 077; { date -u '+%Y-%m-%dT%H:%M:%SZ'; printf '%s\n' "$report"; } > "$file" ) \
    || mtl_config_warn "无法写入 ${file}"
  keys=$(printf '%s\n' "$report" | sed -n 's/^  //p' | paste -sd ';' - | sed 's/;/；/g')
  echo "::warning title=MTL 配置与主机不一致（${env}）::${keys}。以主机为准时在 MTL 更新对应条目并发布，详见 docs/runbook/mtl-config.md"
  echo "MTL_CONFIG_DRIFT env=${env} ${keys}"
}

# 限时执行：mtl_config_run_limited <秒> <命令…>。到时结束整个进程组并返回 124（macOS 没有 timeout 命令，用 python3）
mtl_config_run_limited() {
  python3 -I -c '
import os, signal, subprocess, sys
p = subprocess.Popen(sys.argv[2:], start_new_session=True)
def stop(sig):
    try: os.killpg(p.pid, sig)
    except (ProcessLookupError, PermissionError): pass
def on_signal(num, frame):
    stop(signal.SIGKILL)
    sys.exit(128 + num)
signal.signal(signal.SIGINT, on_signal)
signal.signal(signal.SIGTERM, on_signal)
try:
    rc = p.wait(timeout=int(sys.argv[1]))
    sys.exit(rc if rc >= 0 else 128 - rc)
except subprocess.TimeoutExpired:
    stop(signal.SIGTERM)
    try: p.wait(timeout=3)
    except subprocess.TimeoutExpired: pass
    stop(signal.SIGKILL)
    sys.exit(124)
' "$@"
}

# 用法：mtl_sync_config <环境名>
mtl_sync_config() {
  local env=${1:?usage: mtl_sync_config <env>} mode=${MTL_CONFIG_MODE:-off}
  case "$mode" in
    off) return 0 ;;
    shadow | enforce) ;;
    *) echo "错误：MTL_CONFIG_MODE 只能是 off、shadow、enforce（当前 ${mode}）" >&2; return 1 ;;
  esac
  local url=${MTL_CONFIG_URL:-}
  url=${url%/}
  case "$url" in
    https://*) MTL_CONFIG_PROTO='=https' ;;
    http://127.0.0.1:* | http://localhost:*) MTL_CONFIG_PROTO='=http' ;;
    *) mtl_config_fail "MTL_CONFIG_URL 须是 https 地址（当前：${url:-未设置}）"; return ;;
  esac
  MTL_CONFIG_URL=$url
  local cred_file=${MTL_CONFIG_CREDENTIAL_FILE:-$SECRETS_DIR/mtl-${env}.credential}
  local target
  if [ "$mode" = shadow ]; then
    [ -n "${MTL_CONFIG_SHADOW_FILE:-}" ] || { mtl_config_fail "shadow 模式须设置 MTL_CONFIG_SHADOW_FILE"; return; }
    target=$SECRETS_DIR/$MTL_CONFIG_SHADOW_FILE
  else
    target=$SECRETS_FILE
  fi
  [ -f "$cred_file" ] || { mtl_config_fail "缺少交付凭证文件 ${cred_file}"; return; }
  # 同组或其他用户有任何一种权限都拒绝（-perm -NNN 是“这些位全有”，所以逐位列出；BSD 与 GNU find 通用）
  if [ -n "$(find -L "$cred_file" \( -perm -040 -o -perm -020 -o -perm -010 -o -perm -004 -o -perm -002 -o -perm -001 \) 2>/dev/null)" ]; then
    mtl_config_fail "交付凭证文件 ${cred_file} 对其他用户开放了权限，请 chmod 600"; return
  fi
  [[ ${MTL_FETCH_TIMEOUT:-120} =~ ^[1-9][0-9]{0,4}$ ]] || { mtl_config_fail "MTL_FETCH_TIMEOUT 须是正整数秒（当前：${MTL_FETCH_TIMEOUT}）"; return; }

  local work rc=0
  work=$(umask 077; mktemp -d "${TMPDIR:-/tmp}/mtl-config.XXXXXX") || { mtl_config_fail "无法创建临时目录"; return; }
  _mtl_sync_config_in "$env" "$work" "$cred_file" "$target" "$mode" || rc=$?
  rm -rf "$work"
  return "$rc"
}

_mtl_sync_config_in() {
  local env=$1 work=$2 cred_file=$3 target=$4 mode=$5 client cred code commit host
  (
    umask 077
    cred=$(head -n 1 "$cred_file" | tr -d '[:space:]')
    printf 'header = "Authorization: Bearer %s"\n' "$cred" > "$work/auth.cfg"
  ) || { mtl_config_fail "无法读取交付凭证"; return; }
  commit=$(git rev-parse HEAD 2>/dev/null || echo unknown)
  host=$(hostname -s 2>/dev/null || hostname)
  printf '{"commitId":"%s","artifactVersion":"shopping-%s","hosts":["%s"]}' "$commit" "$env" "$host" > "$work/body.json"

  echo "==> MTL 配置中心（${mode}）：创建 Release 并下发 ${target}"
  code=$(curl -sS --proto "$MTL_CONFIG_PROTO" --connect-timeout 10 --max-time 60 -o "$work/resp.json" -w '%{http_code}' \
    -K "$work/auth.cfg" -H 'Content-Type: application/json' --data-binary @"$work/body.json" \
    "$MTL_CONFIG_URL/api/v1/delivery/releases" 2>"$work/curl.err") || code=000
  if [ "$code" != 200 ]; then
    # 错误响应不含令牌；只取 message，避免把整段响应打进日志
    local msg
    msg=$(python3 -I -c 'import json,sys
try: print(json.load(open(sys.argv[1])).get("message") or "")
except Exception: print("")' "$work/resp.json" 2>/dev/null)
    mtl_config_fail "创建 Release 失败（HTTP ${code}${msg:+：$msg}）"; return
  fi
  python3 -I - "$work/resp.json" "$work" <<'PY' || { mtl_config_fail "MTL 响应无法解析或没有可下发的文件"; return; }
import json, os, sys
d = (json.load(open(sys.argv[1])) or {}).get("data") or {}
units = d.get("units") or []
token = d.get("token") or ""
if not units or not token:
    sys.exit(1)
w = sys.argv[2]
for name, value in (("token", token), ("units", ",".join(f'{u["releaseId"]}@{u["unitPath"]}' for u in units)),
                    ("url", d.get("deliveryUrl") or "")):
    fd = os.open(os.path.join(w, name), os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w") as f:
        f.write(value)
print("    Release " + ", ".join(f'#{u["releaseId"]} ({u["unitPath"]})' for u in units))
PY
  [ -s "$work/url" ] || printf '%s' "$MTL_CONFIG_URL/api/v1/delivery" > "$work/url"

  client=$(mtl_config_client "$work") || { mtl_config_fail "无法获取 mtl-fetch 客户端"; return; }
  local limit=${MTL_FETCH_TIMEOUT:-120} frc=0
  MTL_DELIVERY_TOKEN=$(cat "$work/token") MTL_RELEASE_UNITS=$(cat "$work/units") MTL_DELIVERY_URL=$(cat "$work/url") \
    mtl_config_run_limited "$limit" bash "$client" --host "$host" || frc=$?
  if [ "$frc" = 124 ]; then
    mtl_config_fail "mtl-fetch 超时（${limit} 秒）"; return
  elif [ "$frc" != 0 ]; then
    mtl_config_fail "mtl-fetch 下发失败"; return
  fi
  [ -s "$target" ] || { mtl_config_fail "下发后 ${target} 不存在或为空"; return; }

  if [ "$mode" = shadow ]; then
    if [ -f "$SECRETS_FILE" ]; then
      local report crc=0
      report=$(mtl_config_compare "$target" "$SECRETS_FILE") || crc=$?
      printf '%s\n' "$report"
      if [ "$crc" = 0 ]; then
        rm -f "$(mtl_config_drift_file "$env")"
      else
        mtl_config_report_drift "$env" "$report"
        mtl_config_warn "影子文件与现有 secrets 不一致，切换到 enforce 前须先在 MTL 修正"
      fi
    else
      mtl_config_warn "本机还没有 ${SECRETS_FILE}，无法比对"
    fi
  else
    export MTL_CONFIG_REQUIRED=1
  fi
  return 0
}
