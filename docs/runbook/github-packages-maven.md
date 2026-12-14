# 内部 Maven 构件在 GitHub Packages 的副本

## 为什么

内部构件（bmf、Pandora Starter 及其父 POM）发布在 `repo.yangdy.com`（pom.xml 里的 `yangdy-releases` / `yangdy-snapshots`）。这个域名在公网解析不到，GitHub 托管 runner 上的 `backend`、`image-scan`（shop-app）、`e2e-nightly`、`deploy-dev-remote` 因此下载失败。做法：把这些构件发布一份到本仓库的 GitHub Packages（`https://maven.pkg.github.com/yangdy-buji/shopping`），坐标不变；CI 用镜像把 `yangdy-releases` / `yangdy-snapshots` 指过去。

- 本机开发、local-ci、自托管 runner（deploy-dev、deploy-staging、staging-synthetic）、m6 都能直连 `repo.yangdy.com`，**行为不变**。
- xs-api、octopus-api 仍用仓库内 vendor 副本 `third_party/maven-repo`，不在此列。

## 清单

`scripts/ci/internal-maven-artifacts.txt`（15 个：jdk21-parent、bmf-parent、bmf、bmf-plugin-manager、bmf-repackage-maven-plugin、atlas-sdk、atlas-mw、mw-light-rpc、mw-light-rpc-sdk、mw-logging、mw-pandora-sdk、mw-pandora-boot、mw-pandora-springboot-starter、mw-sdk-loader、mw-sdk-configservice）。2026-12-12 核对：在只含这 15 个构件的模拟仓库上 `./mvnw package` 全量构建通过，没有访问 repo.yangdy.com。

## 发布（一次性，以及内部包每次发新版后）

1. 准备令牌：GitHub → Settings → Developer settings → Personal access tokens (classic)，勾选 `write:packages`（会连带 `read:packages`），有效期按需。GitHub Packages 的 Maven 发布只认经典令牌。
2. 在发布用的机器上把令牌放进 `~/.m2/settings.xml`（文件权限 600，不进仓库）：
   ```xml
   <server>
     <id>ghpkg-internal</id>
     <username>yangdy-buji</username>
     <password>令牌</password>
   </server>
   ```
3. 先演练再发布：
   ```bash
   scripts/ci/publish-internal-maven.sh --dry-run
   scripts/ci/publish-internal-maven.sh
   ```
   从 `repo.yangdy.com` 取 pom / jar，用 `maven-deploy-plugin:deploy-file` 原样发布。已发布的版本 GitHub 不允许覆盖（409），脚本跳过。
4. 发布后包在仓库页 Packages 下可见，与仓库关联，CI 的 `GITHUB_TOKEN`（`permissions: packages: read`）即可读取。

**内部包发新版（如 bmf 升版本、Pandora Starter 升级）时**：pom.xml 改版本的同一个 PR 里更新 `internal-maven-artifacts.txt`，并在合并前按上面第 3 步发布到 GitHub Packages，否则 GitHub 托管 runner 的构建会失败。

## CI 怎么用

- 复合动作 `.github/actions/maven-internal-mirror`（调 `scripts/ci/maven-internal-settings.sh`）在 setup-java 之后写 `~/.m2/settings.xml`：server `ghpkg-internal` 用 `GITHUB_TOKEN`，mirror 把 `yangdy-releases,yangdy-snapshots` 指向 GitHub Packages。
- 镜像构建：CI 在 `docker build` 前把 `~/.m2/settings.xml` 复制成构建上下文根目录的 `.ci-maven-settings.xml`（已 gitignore），`app/Dockerfile` 的 Maven 步骤有这个文件时带 `-s` 使用。文件只在构建阶段、不进最终镜像；没有它时与之前相同。不用 BuildKit secret（`RUN --mount`）：开发机 nym6 的 Docker 没有 buildx，旧构建器不认这个写法，dev 部署会失败（2026-12-14 发现）。
- 用到的 workflow：ci.yml（backend、image-scan 的 shop-app）、e2e-nightly.yml（后端镜像改为单独 `docker build`）、deploy-dev-remote.yml。
