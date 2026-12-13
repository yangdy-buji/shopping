# 支付宝开放平台本地模拟服务（无第三方依赖，Node 标准库；中国站 C5-1c2）。用法与接口清单见 README.md。
# 可选的基础镜像仓库前缀（缺省为空 = Docker Hub；境内构建机用阿里云 ACR，docs/runbook/cn-image-registry.md）
ARG BASE_IMAGE_PREFIX=
FROM ${BASE_IMAGE_PREFIX}node:22.23.4-alpine
WORKDIR /app
COPY server.mjs ./
ENV PORT=12123 NODE_ENV=production
EXPOSE 12123
USER node
HEALTHCHECK --interval=10s --timeout=3s --retries=3 CMD wget -q -O /dev/null http://127.0.0.1:12123/_mock/health || exit 1
CMD ["node", "server.mjs"]
