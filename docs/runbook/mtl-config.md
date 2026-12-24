# MTL 配置中心下发 secrets（staging 试点）

staging 的 `~/.config/yuanyuan/staging.secrets` 改由摩天轮（MTL）配置中心统一保管和下发：文件被误删或改坏时，重跑一次部署就能从 MTL 恢复，不再依赖本机这一份文件。实现见 `scripts/lib/mtl-config.sh`，部署时由 `scripts/deploy-dev-local.sh` 调用。

## 现状（2026-12-09）

- MTL 预发 `https://mtl.yangdy.com`，应用 shopping → 环境 `staging`（PRE）→ 配置中心 ENV 作用域。
- 已导入现有 staging.secrets 的 55 项，全部为 SECRET，标签都是 `staging-secrets`。
- 文件条目：ENV_FILE，选择器 `labels:staging-secrets`，格式 RAW，权限 0600，目标路径 `~/.config/yuanyuan/mtl-pilot/staging.secrets`（影子路径）。
- 交付单元：共享单元（ENV_SHARED），允许路径前缀 `~/.config/yuanyuan/mtl-pilot/`。
- 交付凭证 `shopping-staging-pilot`：保存在 vs 的 `~/.config/yuanyuan/mtl-staging.credential`（600，只读第一行），不进仓库。
- 试点结果：下发文件与现有 staging.secrets 的 55 项 KEY 和值完全一致，只少了注释和空行、按 KEY 排序；误删后重新下发约 3 秒即可恢复。

## 模式（deploy/env/staging.env 的 `MTL_CONFIG_MODE`）

| 模式 | 行为 | 失败时 |
|---|---|---|
| `off`（缺省） | 不访问 MTL | — |
| `shadow`（当前） | 创建 Release，由 `mtl-fetch` 写到影子路径 `MTL_CONFIG_SHADOW_FILE`（相对 `~/.config/yuanyuan`），再与现有 secrets 按 KEY 比对，只输出 KEY 名；不一致时提醒（见下节） | 只警告，部署照常 |
| `enforce` | MTL 直接写 `staging.secrets`；`ensure_secret` 不再往文件里追加，缺项直接报错 | 中止部署，secrets 文件不改动 |

其他设置：`MTL_CONFIG_URL`（只接受 https）、`MTL_CONFIG_CREDENTIAL_FILE`（缺省 `~/.config/yuanyuan/mtl-<环境>.credential`，须 600：同组或其他用户有任何权限都拒绝）、`MTL_FETCH_TIMEOUT`（`mtl-fetch` 的时间上限，缺省 120 秒，超时按失败处理，不会卡住部署）。凭证和交付令牌只经 600 临时文件与环境变量传递，不会出现在命令行参数和部署日志里。

## 主机与 MTL 不一致时的提醒（2026-12-24 用户决定：主机为准，MTL 作备份）

shadow 比对发现不一致时（只含 KEY 名，不含值）：

- 本机写标记文件 `~/.config/yuanyuan/mtl-<环境>.drift`（600，内容是时间与差异 KEY），下次比对一致后自动删除；
- 部署日志里一行 GitHub Actions 警告（工作流摘要可见）和一行 `MTL_CONFIG_DRIFT env=<环境> …`；
- deploy-staging 工作流据此开 issue「摩天轮配置与主机不一致：staging」（标签 `mtl-config-drift`），已有未关闭的就追加评论（`scripts/ci/mtl-drift-issue.sh`）。cn-staging（m6，2026-12-24 起 shadow）没有部署工作流，只有标记文件与日志。

处理：主机是对的，就在 MTL 更新这些条目并发布，然后关 issue；主机被误改，就从 MTL 的历史版本取回旧值恢复主机文件。改了主机密钥的 Agent 应同步更新 MTL（受限命令行令牌就绪前须用户登录控制台）。

## 从 shadow 切到 enforce

1. 连续几次部署的日志都出现“MTL 下发的文件与现有 secrets 一致（N 项）”。
2. 在 MTL 上修改：
   - 文件条目的目标路径改为 `~/.config/yuanyuan/staging.secrets`；
   - 共享单元的允许路径前缀改为 `~/.config/yuanyuan/`；
   - 修改后发布。
3. 把 `deploy/env/staging.env` 的 `MTL_CONFIG_MODE` 改为 `enforce` 并合并，下一次部署起生效。切换前先备份：`cp ~/.config/yuanyuan/staging.secrets ~/.config/yuanyuan/staging.secrets.pre-mtl`。

切换前还须决定（platform-spi #938）：每次部署都从 MTL 下载 `mtl-fetch` 并执行，校验和也来自同一台服务器，只能防传输损坏，防不住 MTL 被入侵。可选做法是把校过的客户端或其 sha256 固定在仓库里。

## enforce 之后的日常操作

- **改密钥或新增密钥**：在 MTL 配置中心编辑草稿并发布，然后重跑 deploy-staging。直接改 vs 上的文件，下次部署会被覆盖。
- **新增 `ensure_secret` 生成的内部密钥**：部署会报“缺少 KEY：请先在 MTL 的 staging 环境录入”。先在 MTL 录入该项（类型 SECRET，标签 `staging-secrets`），再重新部署。
- **文件被误删或改坏**：重跑 deploy-staging 即可，每次部署都会创建新 Release 并重新下发。注意 `mtl-fetch --local-rollback <n>` 的作用是撤销第 n 次安装，不能用来找回被删的文件。
- **MTL 不可用时紧急部署**：临时在 `~/.config/yuanyuan/staging.local.env` 写 `MTL_CONFIG_MODE=off`，部署后删掉这一行。这期间沿用 vs 上现有的文件。

## 回退

把 `MTL_CONFIG_MODE` 改回 `off`（或写进 `staging.local.env`）。vs 上的 `staging.secrets` 仍是最后一次下发的完整文件，部署照常。

## 生产迁移计划（2026-12-17 用户决定：上线后分步迁）

上线前（代码冻结 2026-12-18、美国站上线 2027-01-04）生产**不接**摩天轮：`deploy-prod.sh` 不调用 `mtl-config.sh`，密钥照旧在主机 `~/.config/yuanyuan/prod.secrets`（美国站 live 密钥按计划放 AWS SSM Parameter Store）。原因：

1. 摩天轮目前跑在家里的 Mac（pre），2026-12-09 部署时停服约 2.5 小时；生产已定不依赖家里的机器（`docs/launch/us-prod-resources.md` U4）。运行中的服务不依赖摩天轮，但它不可用时，enforce 模式下生产无法部署或改配置。
2. 生产主机（AWS us-east-1、阿里云杭州）要能经 HTTPS 访问 `mtl.yangdy.com`，可达方式尚未确认；如果只在 Tailscale 内，杭州跨境走 Tailscale 不稳。
3. live 支付私钥会集中到摩天轮；`mtl-fetch` 及其 sha256 都由摩天轮自己下发（platform-spi #938），摩天轮被入侵就等于能在生产主机上执行代码。

步骤：

| 阶段 | 时间 | 内容 |
|---|---|---|
| 0 | 随时 | 在摩天轮登记生产环境与主机，只当台账，不建交付凭证 |
| 1 | 冻结后 | staging 切 `enforce`，跑稳几周 |
| 2 | 上线后 | 摩天轮迁到云主机（数据库与 `MTL_ENCRYPTION_KEY` 有离线备份和恢复演练），确定生产主机的访问方式；把校验过的 `mtl-fetch` sha256 固定在仓库里（解决 #938） |
| 3 | 阶段 2 后 | `deploy-prod.sh` 接 `mtl-config.sh`，生产先 `shadow` 比对，再由用户确认切 `enforce`；`ensure_secret` 生成过的值原样导入，不重新生成 |

