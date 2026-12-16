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

## 部署主机（公网构建机，如 AWS 生产主机）

`repo.yangdy.com` 只在内网解析得到；在公网主机上执行 `scripts/deploy-prod.sh` / `scripts/deploy-dev-local.sh` 构建后端镜像时，内部构件同样改从 GitHub Packages 取（2026-12-16 AWS 验证机试跑发现构建解析不到 bmf 1.2.0）：

- 在该主机的 secrets 文件（生产 `~/.config/yuanyuan/prod.secrets`）加 `GHPKG_TOKEN=<经典 PAT>`。PAT 由仓库所有者 yangdy-buji 创建，**只勾 `read:packages`**（GitHub Packages 的 Maven 仓库即使仓库公开也要认证，且不支持细粒度令牌）；用户名缺省 `yangdy-buji`，可用 `GHPKG_USER` 覆盖。
- 脚本构建前用 `scripts/ci/maven-internal-settings.sh` 在构建上下文根目录生成 `.ci-maven-settings.xml`（权限 600，已 gitignore），构建结束（成功、失败或中断）即删除；`app/Dockerfile` 见到它就带 `-s`，与 CI 同一机制。
- `deploy-prod.sh --check` 在本机解析不到 `repo.yangdy.com`、又没有 `GHPKG_TOKEN`（且不是 `NO_BUILD=1` / `REGISTRY` 不构建）时把 `GHPKG_TOKEN` 列为缺项；`deploy-dev-local.sh` 同样情况直接退出（退出码 3）。能解析 `repo.yangdy.com` 的主机（nym6、m6、vs）不配也照旧。
- 注意：旧构建器会把构建阶段的层留在本机构建缓存里，其中含这个设置文件（最终镜像不含）。部署主机只有运维能登录，可接受；PAT 只有读包权限，泄露时在 GitHub 吊销重建即可。
- 出站：主机须能访问 `maven.pkg.github.com` 与 `repo.maven.apache.org`（Maven 中央仓库）。

