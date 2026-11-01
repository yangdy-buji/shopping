# buyer-web 镜像（Next.js standalone）。构建上下文为 frontend/：docker build -f buyer-web/Dockerfile frontend
FROM node:24-alpine AS build
WORKDIR /src
COPY package.json package-lock.json ./
COPY api-client/package.json api-client/
COPY buyer-web/package.json buyer-web/
COPY admin-web/package.json admin-web/
RUN npm ci --workspace buyer-web --include-workspace-root
COPY api-client/ api-client/
COPY buyer-web/ buyer-web/
ENV NEXT_TELEMETRY_DISABLED=1
RUN npm run build -w buyer-web

FROM node:24-alpine
WORKDIR /app
ENV NODE_ENV=production NEXT_TELEMETRY_DISABLED=1 PORT=3000 HOSTNAME=0.0.0.0
RUN addgroup -S app && adduser -S app -G app
COPY --from=build --chown=app:app /src/buyer-web/.next/standalone ./
COPY --from=build --chown=app:app /src/buyer-web/.next/static ./buyer-web/.next/static
COPY --from=build --chown=app:app /src/buyer-web/public ./buyer-web/public
USER app
EXPOSE 3000
CMD ["node", "buyer-web/server.js"]
