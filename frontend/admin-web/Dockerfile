# admin-web：编译为静态资源。AWS 阶段放 S3 + CloudFront；Docker 部署阶段用 nginx 承载。
# 构建上下文为 frontend/：docker build -f admin-web/Dockerfile frontend
FROM node:25-alpine AS build
WORKDIR /src
COPY package.json package-lock.json ./
COPY api-client/package.json api-client/
COPY buyer-web/package.json buyer-web/
COPY admin-web/package.json admin-web/
RUN npm ci --workspace admin-web --include-workspace-root
COPY api-client/ api-client/
COPY admin-web/ admin-web/
RUN npm run build -w admin-web

FROM nginx:1.30.6-alpine
# 以非 root 运行（trivy AVD-DS-0002，迭代 4 安全自查）：监听 8080，pid 与临时目录改到 nginx 用户可写的位置；升级系统包（基础镜像的 brotli、curl 有已修复的高危漏洞）
RUN apk upgrade --no-cache \
    && sed -i -e '/^user /d' -e 's,^pid .*;,pid /tmp/nginx.pid;,' /etc/nginx/nginx.conf \
    && chown -R nginx:nginx /var/cache/nginx /usr/share/nginx/html
COPY admin-web/nginx.conf /etc/nginx/conf.d/default.conf
COPY admin-web/security-headers.conf /etc/nginx/snippets/security-headers.conf
COPY --from=build --chown=nginx:nginx /src/admin-web/dist /usr/share/nginx/html
USER nginx
EXPOSE 8080
