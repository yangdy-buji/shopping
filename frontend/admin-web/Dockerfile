# admin-web：编译为静态资源。AWS 阶段放 S3 + CloudFront；Docker 部署阶段用 nginx 承载。
# 构建上下文为 frontend/：docker build -f admin-web/Dockerfile frontend
# 可选的基础镜像仓库前缀（构建参数 BASE_IMAGE_PREFIX，缺省为空 = Docker Hub 官方镜像）：境内构建机拉不到 Docker Hub 时设为
# 阿里云 ACR 里同名镜像的前缀，如 registry.cn-hangzhou.aliyuncs.com/voyageseek/（末尾带 /；docs/runbook/cn-image-registry.md）
ARG BASE_IMAGE_PREFIX=
FROM ${BASE_IMAGE_PREFIX}node:24-alpine AS build
WORKDIR /src
COPY package.json package-lock.json ./
COPY api-client/package.json api-client/
COPY buyer-web/package.json buyer-web/
COPY admin-web/package.json admin-web/
# 可选的 npm 源（构建参数 NPM_REGISTRY，缺省为空 = registry.npmjs.org）：境内构建机设为如 https://registry.npmmirror.com
#（npm 缺省 replace-registry-host=npmjs，会把 package-lock 里的 registry.npmjs.org 换成这里的地址；完整性校验值不变。
# Next.js 的 SWC、sharp 等平台二进制也是 npm 包，一并走这个源）
ARG NPM_REGISTRY=
RUN if [ -n "$NPM_REGISTRY" ]; then npm config set registry "$NPM_REGISTRY"; fi \
 && npm ci --workspace admin-web --include-workspace-root
# 生产彩排（PROD_REHEARSAL=1）：构建期写入，后台顶部显示“非正式环境”横幅；正式镜像为 0
ARG SHOP_REHEARSAL=0
ENV VITE_SHOP_REHEARSAL=$SHOP_REHEARSAL
COPY api-client/ api-client/
COPY admin-web/ admin-web/
RUN npm run build -w admin-web

FROM ${BASE_IMAGE_PREFIX}nginx:1.31.7-alpine
# 可选 Alpine 软件源（cn-#50：m6 访问 cdn.alpinelinux.org 不稳定，中国站 staging 设 ALPINE_MIRROR=https://mirrors.ustc.edu.cn/alpine）；不设时用镜像自带的源
ARG ALPINE_MIRROR=
RUN if [ -n "$ALPINE_MIRROR" ]; then sed -i -E "s#^https?://[^ ]+/(v[0-9]+\.[0-9]+|edge)/#${ALPINE_MIRROR}/\1/#" /etc/apk/repositories; fi
# 以非 root 运行（trivy AVD-DS-0002，迭代 4 安全自查）：监听 8080，pid 与临时目录改到 nginx 用户可写的位置；升级系统包（基础镜像的 brotli、curl 有已修复的高危漏洞）
RUN apk upgrade --no-cache \
    && sed -i -e '/^user /d' -e 's,^pid .*;,pid /tmp/nginx.pid;,' /etc/nginx/nginx.conf \
    && mkdir -p /etc/nginx/snippets \
    && chown -R nginx:nginx /var/cache/nginx /usr/share/nginx/html /etc/nginx/snippets
COPY admin-web/nginx.conf /etc/nginx/conf.d/default.conf
# 安全响应头是模板：启动时 envsubst 生成 /etc/nginx/snippets/security-headers.conf（CSP 放行的图片 / 直传源按环境变量，
# 域名配置化 docs/runbook/domains.md）；输出目录归 nginx 用户，变量缺省为空 = 只允许同源
COPY admin-web/security-headers.conf.template /etc/nginx/templates/security-headers.conf.template
ENV NGINX_ENVSUBST_OUTPUT_DIR=/etc/nginx/snippets \
    NGINX_ENVSUBST_FILTER=^CSP_ \
    CSP_IMG_SRC="" \
    CSP_CONNECT_SRC=""
COPY --from=build --chown=nginx:nginx /src/admin-web/dist /usr/share/nginx/html
USER nginx
EXPOSE 8080
