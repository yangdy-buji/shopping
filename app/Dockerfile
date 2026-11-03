# 后端镜像：同一镜像按 SPRING_PROFILES_ACTIVE 以 web / worker / migrate 角色运行（工程与交付规范 §10）。
# 构建上下文为仓库根目录：docker build -f app/Dockerfile .

FROM eclipse-temurin:26.0.2.1_1-jdk-noble AS build
WORKDIR /src
COPY . .
RUN ./mvnw -B -q -DskipTests package \
 && java -Djarmode=tools -jar app/target/shop-app.jar extract --layers --launcher --destination /extracted

FROM eclipse-temurin:26.0.2.1_1-jre-noble
ARG OTEL_AGENT_VERSION=2.33.1
WORKDIR /app
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/* \
 && groupadd --system app && useradd --system --gid app --home /app app \
 && mkdir -p /opt/otel \
 && curl -fsSL -o /opt/otel/opentelemetry-javaagent.jar \
    https://repo1.maven.org/maven2/io/opentelemetry/javaagent/opentelemetry-javaagent/${OTEL_AGENT_VERSION}/opentelemetry-javaagent-${OTEL_AGENT_VERSION}.jar
COPY --from=build /extracted/dependencies/ ./
COPY --from=build /extracted/spring-boot-loader/ ./
COPY --from=build /extracted/snapshot-dependencies/ ./
COPY --from=build /extracted/application/ ./
USER app
EXPOSE 8080 8081
ENV SPRING_PROFILES_ACTIVE=web \
    TZ=UTC \
    JAVA_OPTS="-XX:MaxRAMPercentage=75 -Duser.timezone=UTC -Dfile.encoding=UTF-8" \
    # 链路：OpenTelemetry Java Agent（非功能与安全基线 §5）。未配置 collector 时设 OTEL_SDK_DISABLED=true
    OTEL_SERVICE_NAME=shop \
    OTEL_LOGS_EXPORTER=none \
    OTEL_INSTRUMENTATION_LOGBACK_APPENDER_ENABLED=false
# 日志不经 OTel 导出：OTel 的日志采集绕过 logback 编码器的 PII 掩码；日志只写 stdout，由运行环境收集
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -javaagent:/opt/otel/opentelemetry-javaagent.jar org.springframework.boot.loader.launch.JarLauncher"]
