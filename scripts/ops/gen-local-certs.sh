#!/usr/bin/env bash
# 本机自签证书（域名方式本机验证；docs/runbook/domains.md）。生成一个本地 CA 与一张叶证书：
#   SAN = {base}、*.{base}、*.staging.{base}、*.dev.{base}（通配符不覆盖裸域，裸域 https 跳转需要单独列出；staging.{base}、dev.{base}
#   是环境裸域，同样单列）。叶证书 EKU serverAuth、有效期 825 天（macOS 对受信任的 TLS 证书的上限）。
# 输出到仓库外（缺省 ~/.config/yuanyuan/certs/{base}/）：ca.pem / ca.key（CA，只在本机）、fullchain.pem / privkey.pem（网关用，
# 把 GATEWAY_TLS_DIR 指向该目录）。已有 CA 时复用（浏览器只需信任一次），叶证书每次重签。
# 最后打印 SwitchHosts 需要的 hosts 行与信任 CA 的命令（本脚本不改 /etc/hosts、不改钥匙串）。
#
#   scripts/ops/gen-local-certs.sh                         # 基础域名 vsmall.cc
#   scripts/ops/gen-local-certs.sh --base example.test --out /path/to/dir
# 依赖：openssl（LibreSSL 3.x / OpenSSL 1.1.1+）。退出码：0 成功；2 参数错误。
set -euo pipefail

BASE=${SHOP_BASE_DOMAIN:-vsmall.cc}
OUT=""
DAYS=825
usage() { sed -n '2,12p' "$0"; exit 2; }
while [ $# -gt 0 ]; do
  case "$1" in
    --base) BASE=${2:-}; shift 2 ;;
    --out) OUT=${2:-}; shift 2 ;;
    --days) DAYS=${2:-}; shift 2 ;;
    -h|--help) usage ;;
    *) echo "未知参数：$1" >&2; usage ;;
  esac
done
[[ $BASE =~ ^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$ ]] || { echo "--base 不是合法的小写域名：$BASE" >&2; exit 2; }
[[ $DAYS =~ ^[0-9]+$ ]] && [ "$DAYS" -ge 1 ] && [ "$DAYS" -le 825 ] || { echo "--days 须为 1–825" >&2; exit 2; }
OUT=${OUT:-$HOME/.config/yuanyuan/certs/$BASE}
mkdir -p "$OUT"
OUT=$(cd "$OUT" && pwd -P)
# 私钥不得进仓库：输出目录在任何 git 工作区内都拒绝
if git -C "$OUT" rev-parse --show-toplevel >/dev/null 2>&1; then
  echo "拒绝：输出目录在 git 工作区内（私钥不得进仓库）：$OUT" >&2
  exit 2
fi
chmod 700 "$OUT"
cd "$OUT"

if [ ! -s ca.pem ] || [ ! -s ca.key ]; then
  (umask 077; openssl genrsa -out ca.key 3072 2>/dev/null)
  openssl req -x509 -new -key ca.key -sha256 -days 3650 -out ca.pem \
    -subj "/O=Yuanyuan local dev/CN=Yuanyuan local CA ($BASE)" \
    -addext "basicConstraints=critical,CA:TRUE,pathlen:0" \
    -addext "keyUsage=critical,keyCertSign,cRLSign" 2>/dev/null
  echo "已生成本地 CA：$OUT/ca.pem（需要信任一次，见下）"
else
  echo "复用已有本地 CA：$OUT/ca.pem"
fi

cat > leaf.ext <<EOF
basicConstraints=critical,CA:FALSE
keyUsage=critical,digitalSignature,keyEncipherment
extendedKeyUsage=serverAuth
subjectAltName=DNS:$BASE,DNS:*.$BASE,DNS:staging.$BASE,DNS:*.staging.$BASE,DNS:dev.$BASE,DNS:*.dev.$BASE
EOF
(umask 077; openssl genrsa -out privkey.pem 2048 2>/dev/null)
openssl req -new -key privkey.pem -subj "/CN=*.$BASE" -out leaf.csr 2>/dev/null
openssl x509 -req -in leaf.csr -CA ca.pem -CAkey ca.key -CAcreateserial -days "$DAYS" -sha256 \
  -extfile leaf.ext -out leaf.pem 2>/dev/null
cat leaf.pem ca.pem > fullchain.pem
chmod 644 fullchain.pem ca.pem leaf.pem
chmod 600 privkey.pem ca.key
rm -f leaf.csr leaf.ext
openssl verify -CAfile ca.pem leaf.pem >/dev/null
echo "已签发叶证书：$OUT/fullchain.pem、$OUT/privkey.pem（$(openssl x509 -in leaf.pem -noout -enddate | cut -d= -f2) 到期）"

hosts_for() { # hosts_for 后缀
  local s=$1
  echo "127.0.0.1 $s www.$s admin.$s open.$s hooks.$s static.$s media.$s ops.$s go.$s b2b-api.$s"
}
cat <<EOF

== 网关证书目录（写在本环境 secrets 文件，如 ~/.config/yuanyuan/staging.secrets）==
GATEWAY_TLS_DIR=$OUT

== SwitchHosts：新建本地方案，粘贴后启用（正式 DNS 上线后停用，否则本机会一直解析到 127.0.0.1）==
# yuanyuan local ($BASE)
$(hosts_for "$BASE")
$(hosts_for "staging.$BASE")
$(hosts_for "dev.$BASE")

== 信任本地 CA（只需一次；浏览器重启后生效）==
macOS:   sudo security add-trusted-cert -d -r trustRoot -k /Library/Keychains/System.keychain "$OUT/ca.pem"
         （撤销：sudo security delete-certificate -c "Yuanyuan local CA ($BASE)" /Library/Keychains/System.keychain）
Firefox: 设置 → 隐私与安全 → 证书 → 查看证书 → 证书颁发机构 → 导入 ca.pem（或 about:config 开启 security.enterprise_roots.enabled）
curl:    curl --cacert "$OUT/ca.pem" https://www.$BASE/healthz
EOF
