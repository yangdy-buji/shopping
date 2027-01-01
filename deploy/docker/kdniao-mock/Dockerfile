# 快递鸟本地模拟服务（无第三方依赖，Node 标准库；中国站 C5-1b）。用法与接口清单见 README.md。
FROM node:22.23.4-alpine
WORKDIR /app
COPY server.mjs instant.mjs ./
ENV PORT=12122 NODE_ENV=production
EXPOSE 12122
USER node
HEALTHCHECK --interval=10s --timeout=3s --retries=3 CMD wget -q -O /dev/null http://127.0.0.1:12122/_mock/health || exit 1
CMD ["node", "server.mjs"]
