#!/usr/bin/env bash
# 线上配置备份：主机上 Git 管不到的配置（{env}.secrets、{env}.releases、{env}.local.env、网关证书）做本机版本快照，
# 再用 age 公钥加密后上传到开了版本控制与防删（S3 Object Lock / OSS 合规保留）的对象存储。docs/runbook/config-backup.md
#
#   scripts/ops/config-backup.sh push     --env prod     # 有变化就拍快照；加密并上传所有未上传的快照（无变化时不做事）
#   scripts/ops/config-backup.sh snapshot --env prod     # 只拍本机快照（有变化时），不上传
#   scripts/ops/config-backup.sh status   --env prod     # 当前文件是否已有快照、最新快照是否已上传；不一致退出 1（给监控用）
#   scripts/ops/config-backup.sh list     --env prod     # 列出本机快照
#   scripts/ops/config-backup.sh guard    --env prod KEY…  # 最新快照里有、当前 secrets 里没有的 KEY → 退出 3（部署脚本用，防止重新生成）
#   scripts/ops/config-backup.sh drill    --env prod --from <快照.tar | 备份.tar.age> [--identity <age 私钥文件>]
#                                          # 恢复演练：解密、校验、与当前文件逐个比对（只输出路径与 KEY 名），不写任何文件
#   scripts/ops/config-backup.sh restore  --env prod --from <…> [--identity <…>] [--yes]
#                                          # 恢复：不带 --yes 只列出将改动的文件与 KEY 名；带 --yes 先给当前文件拍快照，再写回原路径
#
# 选项：
#   --env NAME         读 deploy/env/NAME.env；--env-file FILE 直接指定环境文件（部署脚本用）。secrets 文件名取环境文件的 SHOP_ENV
#   SHOP_SECRETS_DIR   密钥目录（缺省 ~/.config/yuanyuan）
# 设置（环境文件或 secrets 文件）：
#   CONFIG_BACKUP_UPLOAD_CMD  上传钩子，{} 替换为加密文件路径（不含 {} 时追加在末尾），{name} 替换为文件名。例如
#                             'aws s3 cp --only-show-errors {} s3://<桶>/shop-prod/{name}'、'ossutil cp {} oss://<桶>/cn-prod/{name}'
#   CONFIG_BACKUP_RECIPIENTS  age 公钥文件（缺省仓库 deploy/backup/config-recipients.txt）
#   CONFIG_SNAPSHOT_DIR       本机快照目录（缺省 ~/.local/state/yuanyuan/config-snapshots/<SHOP_ENV>；与 secrets 目录、数据库备份目录分开）
#   CONFIG_SNAPSHOT_KEEP      本机保留的快照个数（缺省 60；未上传的快照不删）
#   CONFIG_BACKUP_EXTRA_PATHS 额外要备份的文件（空格分隔，支持 ~）
# 输出只含路径、KEY 名与哈希，不含配置值。退出码：0 成功；1 失败或不一致；2 参数错误；3 guard 拒绝。
set -euo pipefail

cd "$(git rev-parse --show-toplevel)"
REPO=$PWD

CMD=${1:-}
[ $# -gt 0 ] && shift
ENV_NAME="" ENV_FILE="" FROM="" IDENTITY="" YES=0 KEYS=()
usage() { sed -n '2,30p' "$0"; exit 2; }
while [ $# -gt 0 ]; do
  case "$1" in
    --env) ENV_NAME=${2:-}; shift 2 ;;
    --env-file) ENV_FILE=${2:-}; shift 2 ;;
    --from) FROM=${2:-}; shift 2 ;;
    --identity) IDENTITY=${2:-}; shift 2 ;;
    --yes) YES=1; shift ;;
    -h|--help) usage ;;
    -*) echo "未知参数：$1" >&2; usage ;;
    *) KEYS+=("$1"); shift ;;
  esac
done
case "$CMD" in push|snapshot|status|list|guard|drill|restore) ;; *) usage ;; esac
[ -n "$ENV_FILE" ] || { [ -n "$ENV_NAME" ] || usage; ENV_FILE=deploy/env/${ENV_NAME}.env; }
[ -f "$ENV_FILE" ] || { echo "缺少环境文件 ${ENV_FILE}" >&2; exit 2; }

set -a
# shellcheck source=/dev/null
. "$ENV_FILE"
set +a
SHOP_ENV=${SHOP_ENV:-$ENV_NAME}
[ -n "$SHOP_ENV" ] || { echo "环境文件缺少 SHOP_ENV" >&2; exit 2; }
SECRETS_DIR=${SHOP_SECRETS_DIR:-$HOME/.config/yuanyuan}
SECRETS_FILE=$SECRETS_DIR/${SHOP_ENV}.secrets
# 设置可以写在 secrets 文件里：只读 CONFIG_* 与 GATEWAY_TLS_DIR 这几行，不把其他密钥读进本进程
if [ -f "$SECRETS_FILE" ]; then
  while IFS= read -r line; do
    k=${line%%=*}; v=${line#*=}
    v=${v#\'}; v=${v%\'}; v=${v#\"}; v=${v%\"}
    printf -v "$k" '%s' "$v"
  done < <(grep -E '^(CONFIG_BACKUP_UPLOAD_CMD|CONFIG_BACKUP_RECIPIENTS|CONFIG_SNAPSHOT_DIR|CONFIG_SNAPSHOT_KEEP|CONFIG_BACKUP_EXTRA_PATHS|GATEWAY_TLS_DIR)=' "$SECRETS_FILE" || true)
fi
RECIPIENTS=${CONFIG_BACKUP_RECIPIENTS:-$REPO/deploy/backup/config-recipients.txt}
SNAP_DIR=${CONFIG_SNAPSHOT_DIR:-$HOME/.local/state/yuanyuan/config-snapshots/$SHOP_ENV}
SNAP_DIR=${SNAP_DIR/#\~/$HOME}
KEEP=${CONFIG_SNAPSHOT_KEEP:-60}
[[ $KEEP =~ ^[0-9]+$ ]] && [ "$KEEP" -ge 1 ] || { echo "CONFIG_SNAPSHOT_KEEP 须为正整数" >&2; exit 2; }

umask 077
sha256() { if command -v sha256sum >/dev/null; then sha256sum "$@"; else shasum -a 256 "$@"; fi | awk '{print $1}'; }
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT

# 要备份的文件：路径在 HOME 下时记为 ~/…，换主机（用户名不同）也能恢复
tracked_files() {
  local f
  for f in "$SECRETS_FILE" "$SECRETS_DIR/${SHOP_ENV}.releases" "$SECRETS_DIR/${SHOP_ENV}.rollbacks" "$SECRETS_DIR/${SHOP_ENV}.local.env"; do
    [ -f "$f" ] && echo "$f"
  done
  if [ -n "${GATEWAY_TLS_DIR:-}" ]; then
    for f in "${GATEWAY_TLS_DIR/#\~/$HOME}/fullchain.pem" "${GATEWAY_TLS_DIR/#\~/$HOME}/privkey.pem"; do
      [ -r "$f" ] && echo "$f"
    done
  fi
  for f in ${CONFIG_BACKUP_EXTRA_PATHS:-}; do
    f=${f/#\~/$HOME}
    if [ -f "$f" ]; then echo "$f"; else echo "警告：CONFIG_BACKUP_EXTRA_PATHS 中的 ${f} 不存在，跳过" >&2; fi
  done
}
display_path() { case "$1" in "$HOME"/*) echo "~/${1#"$HOME"/}" ;; *) echo "$1" ;; esac; }
real_path() { case "$1" in "~/"*) echo "$HOME/${1#\~/}" ;; *) echo "$1" ;; esac; }
file_mode() { stat -c '%a' "$1" 2>/dev/null || stat -f '%Lp' "$1"; }

# 组装当前文件到目录 $1：files/<序号>、manifest.tsv（序号 \t 原路径 \t 权限 \t sha256），打印内容哈希
stage_current() {
  local out=$1 i=0 f
  mkdir -p "$out/files"
  : > "$out/manifest.tsv"
  while IFS= read -r f; do
    i=$((i + 1))
    cp "$f" "$out/files/$i"
    printf '%s\t%s\t%s\t%s\n' "$i" "$(display_path "$f")" "$(file_mode "$f")" "$(sha256 "$f")" >> "$out/manifest.tsv"
  done < <(tracked_files)
  [ "$i" -gt 0 ] || { echo "没有可备份的文件（${SECRETS_FILE} 不存在）" >&2; return 1; }
  cut -f2- "$out/manifest.tsv" | sha256
}

snapshots() { { ls -1 "$SNAP_DIR"/"${SHOP_ENV}"-*.tar 2>/dev/null || true; } | sort; }
latest_snapshot() { snapshots | tail -n 1; }
snap_hash() { local b; b=$(basename "$1" .tar); echo "${b##*-}"; }

take_snapshot() {
  mkdir -p "$SNAP_DIR"; chmod 700 "$SNAP_DIR"
  local hash latest name
  hash=$(stage_current "$TMP/cur") || return 1
  latest=$(latest_snapshot)
  if [ -n "$latest" ] && [ "$(snap_hash "$latest")" = "${hash:0:16}" ]; then
    echo "无变化：当前配置与最新快照 $(basename "$latest") 一致"
    return 0
  fi
  name=${SHOP_ENV}-$(date -u +%Y%m%dT%H%M%SZ)-${hash:0:16}.tar
  tar -C "$TMP/cur" -cf "$SNAP_DIR/$name.tmp" manifest.tsv files
  mv "$SNAP_DIR/$name.tmp" "$SNAP_DIR/$name"
  echo "新快照：$SNAP_DIR/$name（$(wc -l < "$TMP/cur/manifest.tsv" | tr -d ' ') 个文件）"
  prune
}

prune() {
  local all n f
  all=$(snapshots)
  n=$(printf '%s\n' "$all" | grep -c . || true)
  [ "$n" -gt "$KEEP" ] || return 0
  printf '%s\n' "$all" | head -n $((n - KEEP)) | while IFS= read -r f; do
    # 没上传成功的快照不删（异地还没有这一版）
    if [ -f "$f.uploaded" ] || [ -z "${CONFIG_BACKUP_UPLOAD_CMD:-}" ]; then rm -f "$f" "$f.age" "$f.uploaded"; fi
  done
}

check_recipients() {
  [ -f "$RECIPIENTS" ] && grep -Eq '^age1[0-9a-z]+' "$RECIPIENTS" \
    || { echo "${RECIPIENTS} 里没有 age 公钥（age1…）：见 docs/runbook/config-backup.md 第 2 节" >&2; return 1; }
  command -v age >/dev/null || { echo "缺少 age（Ubuntu：sudo apt-get install -y age）" >&2; return 1; }
}

upload_pending() {
  [ -n "${CONFIG_BACKUP_UPLOAD_CMD:-}" ] || { echo "CONFIG_BACKUP_UPLOAD_CMD 未配置：只有本机快照，没有异地备份" >&2; return 1; }
  check_recipients || return 1
  local f enc cmd failed=0
  for f in $(snapshots); do
    [ -f "$f.uploaded" ] && continue
    enc=$f.age
    age -R <(grep -E '^age1' "$RECIPIENTS") -o "$enc.tmp" "$f" && mv "$enc.tmp" "$enc"
    cmd=$CONFIG_BACKUP_UPLOAD_CMD
    cmd=${cmd//\{name\}/$(printf '%q' "$(basename "$enc")")}
    if [[ $cmd == *"{}"* ]]; then cmd=${cmd//\{\}/$(printf '%q' "$enc")}; else cmd="$cmd $(printf '%q' "$enc")"; fi
    if bash -c "$cmd"; then
      date -u +%Y-%m-%dT%H:%M:%SZ > "$f.uploaded"
      echo "已上传：$(basename "$enc")"
    else
      echo "上传失败：$(basename "$enc")（本机快照保留，下次 push 重试）" >&2
      failed=1
    fi
  done
  return $failed
}

# 把 --from 解开到 $1（.age 先解密），校验 manifest 里的 sha256
open_backup() {
  local out=$1 src=$FROM
  [ -n "$src" ] && [ -f "$src" ] || { echo "须用 --from 指定快照（.tar）或备份（.tar.age）" >&2; exit 2; }
  mkdir -p "$out"
  if [[ $src == *.age ]]; then
    [ -n "$IDENTITY" ] && [ -f "$IDENTITY" ] || { echo "解密 .age 须用 --identity 指定 age 私钥文件" >&2; exit 2; }
    age -d -i "$IDENTITY" -o "$TMP/backup.tar" "$src" || { echo "解密失败：私钥不对或文件损坏" >&2; exit 1; }
    src=$TMP/backup.tar
  fi
  tar -C "$out" -xf "$src" manifest.tsv files || { echo "解包失败" >&2; exit 1; }
  local i p m s bad=0
  while IFS=$'\t' read -r i p m s; do
    [[ $i =~ ^[0-9]+$ ]] || { echo "manifest 格式不对" >&2; exit 1; }
    [ "$(sha256 "$out/files/$i")" = "$s" ] || { echo "校验失败：${p}" >&2; bad=1; }
  done < "$out/manifest.tsv"
  [ "$bad" = 0 ] || exit 1
}

# KEY 级比对（只输出 KEY 名）：备份 $1 与当前 $2
key_diff() {
  local a=$1 b=$2
  keys() { grep -E '^[A-Za-z_][A-Za-z0-9_]*=' "$1" 2>/dev/null | cut -d= -f1 | sort -u; }
  local only_backup only_current changed k
  only_backup=$(comm -23 <(keys "$a") <(keys "$b") | tr '\n' ' ')
  only_current=$(comm -13 <(keys "$a") <(keys "$b") | tr '\n' ' ')
  changed=""
  for k in $(comm -12 <(keys "$a") <(keys "$b")); do
    [ "$(grep -E "^${k}=" "$a" | tail -n 1)" = "$(grep -E "^${k}=" "$b" | tail -n 1)" ] || changed+="$k "
  done
  [ -z "$only_backup" ] || echo "      只在备份里：${only_backup}"
  [ -z "$only_current" ] || echo "      只在当前文件里：${only_current}"
  [ -z "$changed" ] || echo "      值不同：${changed}"
}

compare_backup() { # 打印每个文件的状态；返回不同的文件数
  local dir=$1 i p m s cur diffs=0
  while IFS=$'\t' read -r i p m s; do
    cur=$(real_path "$p")
    if [ ! -f "$cur" ]; then
      echo "  [缺失] ${p}（当前不存在，恢复时写回）"; diffs=$((diffs + 1))
    elif [ "$(sha256 "$cur")" = "$s" ]; then
      echo "  [一致] ${p}"
    else
      echo "  [不同] ${p}"; diffs=$((diffs + 1))
      case "$p" in *.secrets|*.env) key_diff "$dir/files/$i" "$cur" ;; esac
    fi
  done < "$dir/manifest.tsv"
  return $diffs
}

case "$CMD" in
  snapshot) take_snapshot ;;
  push)
    take_snapshot
    upload_pending ;;
  list)
    for f in $(snapshots); do
      if [ -f "$f.uploaded" ]; then echo "$(basename "$f")  已上传 $(cat "$f.uploaded")"; else echo "$(basename "$f")  未上传"; fi
    done ;;
  status)
    hash=$(stage_current "$TMP/cur") || exit 1
    latest=$(latest_snapshot)
    rc=0
    if [ -z "$latest" ]; then echo "没有快照：先运行 push"; rc=1
    elif [ "$(snap_hash "$latest")" != "${hash:0:16}" ]; then echo "当前配置与最新快照 $(basename "$latest") 不一致：有改动尚未备份，运行 push"; rc=1
    else echo "当前配置已有快照：$(basename "$latest")"; fi
    if [ -n "$latest" ]; then
      if [ -f "$latest.uploaded" ]; then echo "最新快照已上传：$(cat "$latest.uploaded")"; else echo "最新快照未上传到异地"; rc=1; fi
    fi
    exit $rc ;;
  guard)
    # 查本机全部快照（不只最新一份）：误删后若定时 push 已把残缺的文件拍成新快照，旧快照仍能发现缺项
    lost=() from=""
    for k in "${KEYS[@]+"${KEYS[@]}"}"; do
      { [ -f "$SECRETS_FILE" ] && grep -q "^${k}=" "$SECRETS_FILE"; } && continue
      for f in $(snapshots | sort -r); do
        rm -rf "$TMP/g"; mkdir -p "$TMP/g"
        tar -C "$TMP/g" -xf "$f" manifest.tsv files
        idx=$(awk -F'\t' -v p="$(display_path "$SECRETS_FILE")" '$2 == p {print $1}' "$TMP/g/manifest.tsv")
        if [ -n "$idx" ] && grep -q "^${k}=" "$TMP/g/files/$idx"; then lost+=("$k"); from=${from:-$f}; break; fi
      done
    done
    if [ ${#lost[@]} -gt 0 ]; then
      echo "拒绝：${SECRETS_FILE} 缺少 ${lost[*]}，但本机快照里有。不能重新生成（SHOP_DATA_KEY 换了已加密数据就解不开）。" >&2
      echo "      先恢复（预览后加 --yes）：scripts/ops/config-backup.sh restore --env-file ${ENV_FILE} --from ${from}（docs/runbook/config-backup.md）" >&2
      exit 3
    fi ;;
  drill)
    open_backup "$TMP/b"
    echo "备份可解密、校验通过，内含 $(wc -l < "$TMP/b/manifest.tsv" | tr -d ' ') 个文件；与当前文件比对："
    if compare_backup "$TMP/b"; then echo "全部一致"; else echo "（有差异：演练只比对，不写文件）"; fi ;;
  restore)
    open_backup "$TMP/b"
    echo "将恢复的文件："
    compare_backup "$TMP/b" && { echo "当前文件与备份完全一致，无需恢复"; exit 0; }
    if [ "$YES" != 1 ]; then echo "以上为预览；确认后加 --yes 执行（会先给当前文件拍快照）"; exit 0; fi
    [ -f "$SECRETS_FILE" ] && { take_snapshot || true; }
    while IFS=$'\t' read -r i p m s; do
      dst=$(real_path "$p")
      mkdir -p "$(dirname "$dst")"
      cp "$TMP/b/files/$i" "$dst.restore.$$"
      chmod "$m" "$dst.restore.$$"
      mv "$dst.restore.$$" "$dst"
      echo "  已写回 ${p}"
    done < "$TMP/b/manifest.tsv"
    echo "恢复完成。重新部署后生效（改过 secrets 的要重跑部署脚本，见 runbook）" ;;
esac
