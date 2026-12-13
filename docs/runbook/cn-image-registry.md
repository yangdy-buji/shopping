# 中国站镜像：境内源构建、推阿里云 ACR、部署机只拉不构建

用户 2026-12-13 决定：中国站正式部署走“境外 / 内网构建、推阿里云 ACR，境内服务器只拉镜像运行”，所有构建时下载依赖的地方都走境内源（“能加速的都加速”）。
这套做法在阿里云验证机 cn-trial（杭州，4 核 15G）上验证过：部署机不构建，一次部署 5 分 39 秒，整链演示 payment-chain 40 / 40。正式服务器定了以后，照这里新建境内环境文件。

## 1. 为什么不在境内服务器上构建

在 cn-trial 上实测（2026-12-12）：

| 源 | 直连官方 | 境内镜像源 |
|---|---|---|
| Docker Hub | 拉不到（阿里云镜像加速器也返回 not found） | ACR（本页） |
| Maven 中央仓库 | 0.3 MB/s | maven.aliyun.com 11 MB/s |
| npm | registry.npmjs.org 2.2 MB/s | registry.npmmirror.com 18 MB/s |
| Ubuntu apt | archive.ubuntu.com 80 KB/s | mirrors.aliyun.com 正常 |
| Alpine apk | dl-cdn 16 KB/s | mirrors.aliyun.com 5 MB/s |
| 内部制品仓库 repo.yangdy.com | 不可达（只在 tailnet / 局域网） | — |

后端构建要用内部制品仓库，境内服务器连不上，所以构建放在能访问它的机器上。构建本身也吃内存，放在部署机上会挤占运行内存（4 核 8G 的机器不够同时构建与运行）。

## 2. 镜像仓库

- 地址：`registry.cn-hangzhou.aliyuncs.com`，命名空间 `voyageseek`（ACR 个人版，用户 2026-12-13 创建）。同地域的阿里云 ECS 可以改用专有网络地址 `registry-vpc.cn-hangzhou.aliyuncs.com`（不走公网流量）。
- 凭证：Roo 出海空间（voyageseek）的凭证 `vk_b9ae9ccc…`（ACR 固定密码，不是阿里云账号密码）。登录一律从标准输入读密码，不要把密码写进命令行：
  ```bash
  curl -fsS -X POST <Roo 一次性取回链接> | docker login --username=<凭证里的账号> --password-stdin registry.cn-hangzhou.aliyuncs.com
  ```
  构建机推完就 `docker logout`；部署机保持登录（每次部署要拉）。
- 命名规则：
  - 基础镜像：`<仓库>/<上游名去掉组织前缀>:<上游标签>`，如 `voyageseek/opensearch:2.19.7`（上游 `opensearchproject/opensearch:2.19.7`）、`voyageseek/eclipse-temurin:25.0.5.1_2-jre-noble`。运行期的 mysql、redis、opensearch、mailpit、minio、nginx 与构建期的 eclipse-temurin、node、nginx 都在里面。
  - 本仓库构建的镜像：`<仓库>/<镜像名>:<12 位短 sha>`，如 `voyageseek/shop-app:01fca6c6e8f5`、`voyageseek/shop-buyer-web-zh-cn:…`、`voyageseek/shop-wechatpay-mock:…`。固定 12 位：git 缺省的短 sha 长度随仓库对象数变化，构建机与部署机会算出不同长度（cn-trial 上踩过）。
  - 升级基础镜像版本时，`compose.yaml`、各 Dockerfile、`deploy/compose.prebuilt.yaml` 与 `scripts/cn/push-images-acr.sh` 的 `BASE_IMAGES` 一起改，再 `--base` 推一次（`scripts/test_deploy_prebuilt.py` 会核对它们一致）。

## 3. 境内源构建参数

都是可选的构建参数，**不设时与原来完全一样**（美国站、dev、staging 不受影响）。境内环境文件里这样设：

| 参数 | 作用 | 境内取值 |
|---|---|---|
| `MAVEN_MIRROR_URL` | 后端构建的 Maven 中央仓库与 Maven Wrapper 发行包；运行镜像里的 OpenTelemetry Java agent 也从这里下载 | `https://maven.aliyun.com/repository/public` |
| `APT_MIRROR` | 后端运行镜像装 curl 用的 Ubuntu 源 | `http://mirrors.aliyun.com/ubuntu` |
| `NPM_REGISTRY` | buyer-web、admin-web 的 `npm ci`（Next.js 的 SWC、sharp 等平台二进制也是 npm 包，一并走它；npm 会把 package-lock 里的 registry.npmjs.org 换成这里的地址，完整性校验值不变） | `https://registry.npmmirror.com` |
| `ALPINE_MIRROR` | buyer-web、admin-web 运行镜像的 apk 源 | `https://mirrors.aliyun.com/alpine` |
| `BASE_IMAGE_PREFIX` | 所有 Dockerfile 的 `FROM` 基础镜像前缀（后端、两个前端、各模拟服务）。末尾带 `/` | `registry.cn-hangzhou.aliyuncs.com/voyageseek/` |

内部制品仓库 `repo.yangdy.com` 照旧直连（只在构建机上需要）。不在加速范围内的：buyer-web 构建时取 Google 字体（`next/font/google`，阿里云上可直连，0.15 秒）；`deploy/docker/mysql-tools`（只在恢复演练时手动构建）。

## 4. 构建机与推送

构建机须是 x86_64（部署机是阿里云 x86_64），能访问 `repo.yangdy.com`，有 ACR 登录。现在用 **walle**（局域网在国内，到杭州 6 ms，12 线程；`ssh walle`）。walle 的网络连不上 Docker Hub 与 archive.ubuntu.com，所以上面几个参数在 walle 上也要设。

```bash
# 1) 基础镜像（版本变了才需要；本机须已有这些上游镜像，比如在能访问 Docker Hub 的机器上，或从已有的机器 docker save | docker load）
scripts/cn/push-images-acr.sh <env> --base
# 2) 应用与中国站模拟服务镜像：按 deploy/env/<env>.env 的构建参数构建，标签 = 当前提交 12 位短 sha
scripts/cn/push-images-acr.sh <env>
```

工作区要干净（镜像按提交打标签）。构建日志在 `target/push-images/<服务>.log`。

## 5. 部署机只拉不构建

境内环境文件（`deploy/env/<env>.env`）加：

```bash
COMPOSE_FILE=compose.yaml:deploy/compose.prebuilt.yaml
SHOP_IMAGE_REGISTRY=registry.cn-hangzhou.aliyuncs.com/voyageseek
# 构建参数（给构建机的 push-images-acr.sh 用；部署机不构建，不读它们）
MAVEN_MIRROR_URL=https://maven.aliyun.com/repository/public
APT_MIRROR=http://mirrors.aliyun.com/ubuntu
NPM_REGISTRY=https://registry.npmmirror.com
ALPINE_MIRROR=https://mirrors.aliyun.com/alpine
BASE_IMAGE_PREFIX=registry.cn-hangzhou.aliyuncs.com/voyageseek/
```

然后照常 `DEPLOY_ENV=<env> scripts/deploy-dev-local.sh`（env 文件设了 `DEPLOY_SSH_HOST` 就经 `deploy-remote.sh` 在那台机器上跑）。设了 `SHOP_IMAGE_REGISTRY` 时，`scripts/lib/deploy-common.sh` 的 `derive_prebuilt_images` 把应用镜像指向仓库里同一提交的标签，部署脚本用 `docker compose pull` 代替 `build`；`deploy/compose.prebuilt.yaml` 把基础镜像与中国站模拟服务指向仓库。其余步骤（迁移、site-init、启动、冒烟、版本记录）不变。

要部署的提交必须先在构建机上推过镜像，否则拉取报 `not found`。

## 6. cn-trial 实测（2026-12-13）

- 基础镜像 11 个从 cn-trial 推 ACR 共 2 分 49 秒（最大的 opensearch 2.54G 98 秒、mysql 1.09G 22 秒）。
- walle 构建并推送应用与模拟服务镜像：首次 8 分钟（后端 163 秒、buyer-web 148 秒、admin-web 86 秒，推 shop-app 50 秒）。
- cn-trial 清空本地镜像与构建缓存后只从 ACR 拉取：基础镜像约 3.5 分钟，一次部署（拉应用镜像、迁移、site-init、启动、冒烟）5 分 39 秒；磁盘占用从 16G 降到约 7G。
- 境内源加速前后（walle，同一提交，两轮都清空构建缓存、`--no-cache`）：buyer-web 272 → 58 秒（`npm ci` 4 分钟 → 23 秒）、admin-web 156 → 21 秒；后端 193 → 190 秒（Maven 早已走阿里云，加速后还包含从 ACR 拉 JDK / JRE 基础镜像）。walle 有代理能连 npm 官方源，在阿里云服务器上差距更大（npm 官方约 2.2 MB/s、npmmirror 约 18 MB/s）。
