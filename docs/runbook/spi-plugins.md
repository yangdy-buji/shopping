# 业务包：构建、镜像、本机调试与凭证注入

> 平台 SPI 计划 R2（设计变更 `docs/design-changes/platform-spi.md` #213–#220）。规格见“商业能力 SPI 与业务身份规范”“业务包”“生命周期”；工程说明见 `plugins/CLAUDE.md`。

## 1. 构建

```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@25
./mvnw -B -pl plugins/_template -am verify      # 单个包
ls plugins/_template/target/plugin/              # template-<版本>/：plugin.jar、lib/、plugin.properties、plugin-manifest.json …
scripts/collect-plugins.sh target/plugins        # 收集 plugins/ 与 scenes/ 下所有包（每个模块须恰好一个产物目录）
```

## 2. 镜像

`app/Dockerfile` 的构建阶段在 `./mvnw package` 之后执行 `scripts/collect-plugins.sh /plugins`，运行阶段拷到 `/app/plugins`（`SHOP_PLUGINS_DIR` 缺省值）。`spi/test-plugins` 的测试包不进镜像。门禁 images 一道用 `scripts/ci/check-image-plugins.sh` 核对镜像里 plugins/ 与 scenes/（R4 场景包）下每个包都在、没有多余目录。

手工核对：

```bash
docker run --rm --entrypoint ls shop-app:<标签> /app/plugins
```

## 3. 运行时核对（dev / staging / prod）

包在 web 与 worker 启动时各加载一次（每个进程独立）：

```bash
docker logs shop-web-1    2>&1 | grep 'SPI package'   # 期望：SPI package template <版本> active, providers [TemplateProvider:template]
docker logs shop-worker-1 2>&1 | grep 'SPI package'
docker exec shop-web-1 curl -s localhost:8081/actuator/health/spiPlugins   # 只有状态（show-details: never）；关键包不是 ACTIVE 时 DOWN
```

加载失败的包打 WARN `SPI package <code> (<目录>) failed to load: <原因>`；标了 `plugin.critical=true` 的包失败时应用起不来（就绪检查不过、部署冒烟失败）。

## 4. 本机调试

- 本机 `java -jar app/target/shop-app.jar …`：`SHOP_PLUGINS_DIR=$PWD/target/plugins`（先 `scripts/collect-plugins.sh target/plugins`）。不设时缺省 `/app/plugins`，本机没有这个目录即“没有包”——R4 起 `application.yml` 在根身份启用了三个场景包（`shop.biz.identities."[2c]".scenes`），没有包时启动失败（`enables scenes without an active scene package`），本机运行必须先收集包。
- 本机 compose 用自己构建的包、不重建镜像：
  ```bash
  scripts/collect-plugins.sh target/plugins
  docker compose -f compose.yaml -f deploy/compose.plugins-local.yaml --profile app up -d web worker
  ```
  挂载覆盖镜像里的 `/app/plugins`（只读）。改包后重跑 collect 并 `docker restart` web、worker。dev / staging / prod 部署不叠加这个文件（dev 容器只经部署脚本起停）。

## 5. 凭证注入（`secret:<路径>`）

连接配置里的凭证引用 `secret:<路径>` 由运行时读环境变量 `SHOP_SECRET_<路径大写，非字母数字换成下划线>`（如 `secret:payment/stripe-api-key` → `SHOP_SECRET_PAYMENT_STRIPE_API_KEY`），每次取值都读，轮换后重启容器即可（compose 的 env_file 在容器创建时读）。

1. 在本环境的 secrets 文件（仓库外：dev / staging 为 `~/.config/yuanyuan/<环境>.secrets`，prod 见 `docs/runbook/prod-docker.md`）加一行 `SHOP_SECRET_…=<值>`。**不要写进仓库、env 文件或包里。**
2. 部署脚本（`deploy-dev-local.sh`、`deploy-prod.sh`）调用 `export_spi_secrets`：把 secrets 文件里 `SHOP_SECRET_` 开头的行过滤到 `<SECRETS_DIR>/<环境>.spi-secrets.env`（600，每次部署重写），并设 `SHOP_SPI_SECRETS_FILE`；`compose.yaml` 的后端（migrate、web、worker）以 `env_file`（`required: false`）注入。其余 secrets 仍按 compose `environment` 逐项传，不整份注入。
3. 重新部署（或在部署脚本外手动：`SHOP_SPI_SECRETS_FILE=<文件> docker compose … up -d web worker`）。**凡是重建 web / worker 的路径都要带上它**：`deploy-dev-local.sh`、`deploy-prod.sh`（含 `--rollback`）、`scripts/ops/rollback-drill.sh` 已处理；`docs/runbook/release.md` 的手动回滚步骤已写明；`docker restart` 保留原有环境变量，不受影响。`.github/workflows/deploy-dev-remote.yml`（远程 dev 主机，未启用）与其他 secrets 一样依赖主机环境，启用时须补。
4. 核对变量名到位（不打印值）：`docker exec shop-web-1 sh -c 'env | cut -d= -f1 | grep ^SHOP_SECRET_'`。

`env:<变量>`（含 `env:A|B` 回落）引用读的是普通环境变量：要么加进 `compose.yaml` 的 `environment`，要么同样以 `SHOP_SECRET_` 开头放 secrets 文件、写成 `secret:` 引用。一期还没有用凭证的包；M 泳道迁移渠道时按上面落实（上线前配置）。

## 场景包（平台 SPI 计划 R4）
- 位置与新建：`scenes/`（`scenes/CLAUDE.md`）。产物同接入包，随镜像进 `/app/plugins`：`scene-oversize-<版本>/`、`scene-gift-<版本>/`、`scene-lithium-<版本>/`。
- 启用：`shop.biz.identities."[<身份>]".scenes: [oversize, gift, lithium]`，沿身份树继承；子身份写 `-gift` 停用（对它及其子身份生效）。改配置需重新部署。
- 启动失败的两种场景配置错误：①配置启用了镜像里没有或加载失败的场景包（看启动日志与 `/actuator/health` 的 `spiPlugins` 里该包的 error）；②两个场景包在同一个「取第一个」扩展点（如 `SplitRule`）上都有实现、在同一身份上同时启用而没有声明先后——按报错在 `shop.spi.scene-order.<扩展点简名>: [先, 后]` 里写上。
- 停用某个场景包（R6 的启停入口 / `SpiPackages.disable`）后立即不再选中，平台默认实现照常执行。
