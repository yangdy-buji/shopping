# buyer-web 镜像（Next.js standalone）。构建上下文为 frontend/：docker build -f buyer-web/Dockerfile frontend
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
 && npm ci --workspace buyer-web --include-workspace-root
COPY api-client/ api-client/
COPY buyer-web/ buyer-web/
ENV NEXT_TELEMETRY_DISABLED=1
# Stripe 可发布密钥（pk_test_… / pk_live_…，不是秘密）在构建期写入前端包；为空时结算页显示“支付未配置”（docs/runbook/stripe-test-mode.md）
ARG NEXT_PUBLIC_STRIPE_PUBLISHABLE_KEY=
ENV NEXT_PUBLIC_STRIPE_PUBLISHABLE_KEY=$NEXT_PUBLIC_STRIPE_PUBLISHABLE_KEY
# 站点语言在构建时固定（中国站 cn-#26）：中国站镜像 --build-arg SHOP_SITE_LOCALE=zh-CN
ARG SHOP_SITE_LOCALE=en-US
ENV SHOP_SITE_LOCALE=$SHOP_SITE_LOCALE
# 生产彩排（PROD_REHEARSAL=1）：构建期写入，全站顶部显示“非正式环境”横幅；正式镜像为 0
ARG SHOP_REHEARSAL=0
ENV NEXT_PUBLIC_SHOP_REHEARSAL=$SHOP_REHEARSAL
RUN npm run build -w buyer-web
# public 可能为空（git 不跟踪空目录，robots 等改由路由提供）；运行阶段 COPY 依赖该目录存在
RUN mkdir -p buyer-web/public

FROM ${BASE_IMAGE_PREFIX}node:24-alpine
WORKDIR /app
ENV NODE_ENV=production NEXT_TELEMETRY_DISABLED=1 PORT=3000 HOSTNAME=0.0.0.0
# 可选 Alpine 软件源（cn-#50：m6 访问 cdn.alpinelinux.org 不稳定，中国站 staging 设 ALPINE_MIRROR=https://mirrors.ustc.edu.cn/alpine）；不设时用镜像自带的源
ARG ALPINE_MIRROR=
RUN if [ -n "$ALPINE_MIRROR" ]; then sed -i -E "s#^https?://[^ ]+/(v[0-9]+\.[0-9]+|edge)/#${ALPINE_MIRROR}/\1/#" /etc/apk/repositories; fi
# 运行期只需要 node：去掉镜像自带的 npm / corepack（其内置依赖 undici、brace-expansion 有 HIGH 漏洞，trivy 镜像扫描，迭代 4 安全自查），并升级系统包
RUN apk upgrade --no-cache \
 && rm -rf /usr/local/lib/node_modules/npm /usr/local/lib/node_modules/corepack /usr/local/bin/npm /usr/local/bin/npx /usr/local/bin/corepack \
 && addgroup -S app && adduser -S app -G app
COPY --from=build --chown=app:app /src/buyer-web/.next/standalone ./
COPY --from=build --chown=app:app /src/buyer-web/.next/static ./buyer-web/.next/static
COPY --from=build --chown=app:app /src/buyer-web/public ./buyer-web/public
USER app
EXPOSE 3000
CMD ["node", "buyer-web/server.js"]
