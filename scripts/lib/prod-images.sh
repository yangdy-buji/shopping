#!/usr/bin/env bash
# 生产镜像名（build-prod-images.sh、ship-images.sh、deploy-prod.sh 共用，三处必须一致）：
#   后端 shop-app:<标签>；买家站 shop-buyer-web-prod[-<语言>]（彩排 shop-buyer-web-rehearsal[-<语言>]）；
#   管理后台 shop-admin-web（彩排 shop-admin-web-rehearsal）。
# 买家站的站点语言在构建时固定（cn-#26）：SHOP_SITE_LOCALE 不是 en-US 时镜像名带小写语言后缀（中国站 -zh-cn），
# 同一台构建机上两站的买家站镜像不会互相顶替。管理后台不分站点。
# 用法：prod_image_names <标签> <彩排 0|1> [仓库前缀，如 "<registry>/"]，设置并导出 SHOP_IMAGE、BUYER_WEB_IMAGE、ADMIN_WEB_IMAGE。
prod_image_names() {
  local tag=$1 reh=$2 p=${3:-} loc
  loc=$(printf '%s' "${SHOP_SITE_LOCALE:-}" | tr '[:upper:]' '[:lower:]')
  case "$loc" in ""|en-us) loc="" ;; *) loc="-$loc" ;; esac
  SHOP_IMAGE=${p}shop-app:$tag
  if [ "$reh" = "1" ]; then
    BUYER_WEB_IMAGE=${p}shop-buyer-web-rehearsal$loc:$tag ADMIN_WEB_IMAGE=${p}shop-admin-web-rehearsal:$tag
  else
    BUYER_WEB_IMAGE=${p}shop-buyer-web-prod$loc:$tag ADMIN_WEB_IMAGE=${p}shop-admin-web:$tag
  fi
  export SHOP_IMAGE BUYER_WEB_IMAGE ADMIN_WEB_IMAGE
}
