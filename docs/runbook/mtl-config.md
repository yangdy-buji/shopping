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
| `shadow`（当前） | 创建 Release，由 `mtl-fetch` 写到影子路径 `MTL_CONFIG_SHADOW_FILE`（相对 `~/.config/yuanyuan`），再与现有 secrets 按 KEY 比对，只输出 KEY 名 | 只警告，部署照常 |
| `enforce` | MTL 直接写 `staging.secrets`；`ensure_secret` 不再往文件里追加，缺项直接报错 | 中止部署，secrets 文件不改动 |

其他设置：`MTL_CONFIG_URL`（只接受 https）、`MTL_CONFIG_CREDENTIAL_FILE`（缺省 `~/.config/yuanyuan/mtl-<环境>.credential`，须 600：同组或其他用户有任何权限都拒绝）、`MTL_FETCH_TIMEOUT`（`mtl-fetch` 的时间上限，缺省 120 秒，超时按失败处理，不会卡住部署）。凭证和交付令牌只经 600 临时文件与环境变量传递，不会出现在命令行参数和部署日志里。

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
