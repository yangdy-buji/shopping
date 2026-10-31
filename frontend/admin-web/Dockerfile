# admin-web：编译为静态资源。AWS 阶段放 S3 + CloudFront；Docker 部署阶段用 nginx 承载。
# 构建上下文为 frontend/：docker build -f admin-web/Dockerfile frontend
FROM node:24-alpine AS build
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
COPY admin-web/nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /src/admin-web/dist /usr/share/nginx/html
