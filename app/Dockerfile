# 后端镜像：同一镜像按 SPRING_PROFILES_ACTIVE 以 web / worker / migrate 角色运行（工程与交付规范 §10）。
# 构建上下文为仓库根目录：docker build -f app/Dockerfile .

FROM eclipse-temurin:25.0.5.1_2-jdk-noble AS build
WORKDIR /src
# 可选的 Maven 中央仓库镜像（构建参数 MAVEN_MIRROR_URL，缺省不设、直连中央仓库）：外网慢的构建机（中国站 staging 所在的 m6、
# 将来的阿里云构建）设为境内镜像源，如 https://maven.aliyun.com/repository/public（变更 cn-#50，设计 23 §5.12 第 2 条）。
# 只替换 central（及 Maven Wrapper 的发行包下载），内部仓库 repo.yangdy.com 照旧直连
ARG MAVEN_MIRROR_URL=
RUN if [ -n "$MAVEN_MIRROR_URL" ]; then mkdir -p /root/.m2 \
 && printf '<settings><mirrors><mirror><id>build-mirror</id><mirrorOf>central</mirrorOf><url>%s</url></mirror></mirrors></settings>\n' "$MAVEN_MIRROR_URL" > /root/.m2/settings.xml; fi
COPY . .
# 内部 Maven 仓库 repo.yangdy.com 在 GitHub 托管 runner 上解析不到：CI 构建前把 settings.xml 复制成构建上下文里的
# .ci-maven-settings.xml（已 gitignore），把 yangdy-releases 镜像到本仓库的 GitHub Packages（docs/runbook/github-packages-maven.md）。
# 不用 BuildKit secret：本机 nym6 的 Docker 没有 buildx，旧构建器不认 RUN --mount。文件只在构建阶段（本阶段不进最终镜像），
# 令牌是 CI 作业结束即失效的 GITHUB_TOKEN；没有这个文件时（本机、m6、deploy-dev-local）行为与之前相同
# 增量传输（docs/runbook/prod-images.md §5）：构建产物的修改时间统一成固定值，内容没变的文件进镜像后层哈希就不变，
# 主机已有的层不用重传（jar 本身由根 pom 的 project.build.outputTimestamp 保证字节相同）
ARG LAYER_MTIME_EPOCH=1767225600
# Maven 发行包（Wrapper 下载）先单独取、失败隔 15、30……秒重试：Wrapper 自己不重试，一次网络抖动就会让整个构建失败（platform-spi #942）
RUN S=; if [ -s .ci-maven-settings.xml ]; then S="-s .ci-maven-settings.xml"; fi \
 && for i in 1 2 3 4 5 6; do MVNW_REPOURL=${MAVEN_MIRROR_URL:-} ./mvnw -v > /dev/null && break; \
      [ "$i" = 6 ] && exit 1; echo "Maven 下载失败（第 $i 次），$((i * 15)) 秒后重试"; sleep $((i * 15)); done \
 && MVNW_REPOURL=${MAVEN_MIRROR_URL:-} ./mvnw -B -q $S -DskipTests package \
 && java -Djarmode=tools -jar app/target/shop-app.jar extract --layers --launcher --destination /extracted \
 && bash scripts/collect-plugins.sh /plugins \
 && mkdir -p /pandora/mw.sar \
 && if [ -d deploy/pandora/mw.sar/lib ]; then cp -R deploy/pandora/mw.sar/. /pandora/mw.sar/; fi \
 && bash scripts/patch-pandora-sar.sh /pandora/mw.sar /extracted/dependencies/BOOT-INF/lib \
 && find /extracted /plugins /pandora -exec touch -h -d @${LAYER_MTIME_EPOCH} {} +

FROM eclipse-temurin:25.0.5.1_2-jre-noble
ARG OTEL_AGENT_VERSION=2.33.1
# 与构建阶段同一个可选镜像源（每个阶段要各自声明）：OTel agent 也从它下载，留空直连中央仓库（iteration-5 #1042）；
# 中央仓库限流（429）时重试，仍不行改从 Google 的中央仓库镜像取（与 scripts/ci/fetch-maven.sh 同一个）
ARG MAVEN_MIRROR_URL=
# 可选的 Ubuntu 软件源镜像（只写协议与主机，如 http://mirrors.aliyun.com；路径 /ubuntu、/ubuntu-ports 不变）：
# 中国站构建机连不上 ports.ubuntu.com / archive.ubuntu.com 时用，留空用官方源（iteration-5 #1046）
ARG UBUNTU_MIRROR=
WORKDIR /app
# 基础镜像发布后 Ubuntu 又出的安全更新（如 glibc CVE）在构建时补上，image-scan 才不会被已有修复版的 HIGH 漏洞拦下。
# 后面 COPY 的目标目录在这里先建好、修改时间设成固定值：COPY 不用再新建目录，上级目录的修改时间不变，那几层两次构建哈希相同
RUN if [ -n "$UBUNTU_MIRROR" ]; then sed -i -E "s#https?://(ports|archive|security)\.ubuntu\.com#${UBUNTU_MIRROR}#g" /etc/apt/sources.list.d/ubuntu.sources; fi \
 && apt-get update && apt-get upgrade -y --no-install-recommends && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/* /var/log/apt /var/log/dpkg.log /var/cache/ldconfig/aux-cache \
 && groupadd --system app && useradd --system --gid app --home /app app \
 && mkdir -p /app/nacos /app/logs && chown app:app /app/nacos /app/logs \
 && mkdir -p /app/plugins /app/config /opt/pandora \
 && mkdir -p /opt/otel \
 && for r in "${MAVEN_MIRROR_URL:-https://repo1.maven.org/maven2}" https://maven-central.storage-download.googleapis.com/maven2; do \
      curl -fsSL --retry 3 --retry-delay 5 -o /opt/otel/opentelemetry-javaagent.jar \
        "$r/io/opentelemetry/javaagent/opentelemetry-javaagent/${OTEL_AGENT_VERSION}/opentelemetry-javaagent-${OTEL_AGENT_VERSION}.jar" && break; done \
 && test -s /opt/otel/opentelemetry-javaagent.jar \
 && touch -d @1767225600 /app /app/plugins /app/config /opt /opt/pandora
COPY --from=build /extracted/dependencies/ ./
COPY --from=build /extracted/spring-boot-loader/ ./
# 业务包（平台 SPI 计划 R2）：plugins/ 下每个包的 <code>-<版本>/ 目录；运行时从 SHOP_PLUGINS_DIR 加载（复制到临时工作目录后加载，
# 所以这里只读即可）。spi/test-plugins 的测试包不进镜像。collect-plugins.sh 总会建出 /plugins（没有包时为空目录）
COPY --from=build /plugins/ ./plugins/
# Pandora SAR（变更 b2b-#40）：B2B 发信经 xs 的邮件 RPC 用，解压目录（lib/、shared/、plugins/plugin-light-rpc/），由 scripts/stage-pandora-sar.sh
# 暂存进构建上下文 deploy/pandora/mw.sar（没暂存时为空目录，应用照常启动）。只在 PANDORA_ENABLED=true 时加载；Nacos 凭证 .credentials 不进镜像，
# 部署时挂到工作目录 /app/.credentials。Nacos 客户端与 SAR 的日志写 ${user.home}/nacos、${user.home}/logs（上面建好、属 app 用户）
COPY --from=build /pandora/ /opt/pandora/
# SAR 自带 logback 的配置（评审 H1）：web / worker 的 JAVA_OPTS 带 -Dlogback.configurationFile=/app/config/pandora-logback.xml（compose.yaml）
COPY app/docker/pandora-logback.xml /app/config/pandora-logback.xml
# 每次发版都会变的两层放最后（我们自己的模块 jar 与应用类）：它们一变，排在后面的层也要重建，
# 所以插件、Pandora SAR、配置这些不常变的层放在它们前面，日常发版只传这两层
COPY --from=build /extracted/snapshot-dependencies/ ./
COPY --from=build /extracted/application/ ./
USER app
EXPOSE 8080 8081
ENV SPRING_PROFILES_ACTIVE=web \
    SHOP_PLUGINS_DIR=/app/plugins \
    TZ=UTC \
    JAVA_OPTS="-XX:MaxRAMPercentage=75 -Duser.timezone=UTC -Dfile.encoding=UTF-8" \
    # 链路：OpenTelemetry Java Agent（非功能与安全基线 §5）。未配置 collector 时设 OTEL_SDK_DISABLED=true
    OTEL_SERVICE_NAME=shop \
    OTEL_LOGS_EXPORTER=none \
    OTEL_INSTRUMENTATION_LOGBACK_APPENDER_ENABLED=false
# 日志不经 OTel 导出：OTel 的日志采集绕过 logback 编码器的 PII 掩码；日志只写 stdout，由运行环境收集
# 启动前清掉上次进程留下的临时目录：插件工作目录 shop-plugins-*、Pandora 的 pandora-shared-*、Tomcat 的 tomcat.* / tomcat-docbase.*
# 只在正常退出时删除，被强杀或超时（docker stop 超过宽限期、OOM）后会留在容器 /tmp；容器重启不清 /tmp，dev 门禁反复停启时一个容器积到约 4GB。
# 容器里只有这一个 JVM，启动前没有其他进程在用这些目录
ENTRYPOINT ["sh", "-c", "rm -rf /tmp/shop-plugins-* /tmp/pandora-shared-* /tmp/tomcat.* /tmp/tomcat-docbase.* 2>/dev/null; exec java $JAVA_OPTS -javaagent:/opt/otel/opentelemetry-javaagent.jar org.springframework.boot.loader.launch.JarLauncher"]
