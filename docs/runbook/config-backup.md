# 线上配置备份与恢复（`scripts/ops/config-backup.sh`）

用户 2026-12-17 要求：线上配置做好备份，误删后不能花很长时间才恢复。非敏感配置（`deploy/env/*.env`、compose、nginx 模板）在 Git 里，本身有版本，不在本页范围。本页管 **Git 管不到、只在主机上的那几个文件**：

| 文件 | 丢了的后果 |
|---|---|
| `~/.config/yuanyuan/<env>.secrets` | 最严重。其中 `SHOP_DATA_KEY` 等由部署脚本在首次部署时生成，**丢了已加密数据（收货地址等）就解不开，数据库备份也没用**；live 支付密钥要到各平台重新生成、重配 webhook |
| `<env>.releases` | 部署历史与回滚标签 |
| `<env>.local.env` | 主机本地覆盖（有才备份） |
| 网关证书 `GATEWAY_TLS_DIR/{fullchain,privkey}.pem` | 要去 Cloudflare 重新签发 |
| `CONFIG_BACKUP_EXTRA_PATHS` 列出的文件 | 自行指定 |

美国站（零售与 B2B 部署档都是 `SHOP_ENV=prod`）和中国站生产用同一个脚本，按 `--env` / `--env-file` 区分。

## 1. 三层保护

1. **本机版本快照**（秒级恢复，不需要私钥）：每次部署和每小时的定时任务都会检查这些文件，有变化就打包一份快照，放到 `~/.local/state/yuanyuan/config-snapshots/<env>/`（0700，和 secrets 目录、数据库备份目录分开放，删掉其中一个目录不会连带删掉快照）。默认保留 60 份，还没上传到异地的快照不会删除。
2. **加密异地备份**（主机整台丢失也能恢复）：快照用 age **公钥**加密后上传到对象存储。美国站用 S3，中国站用 OSS。桶开启版本控制和防删（S3 Object Lock / OSS 合规保留策略），主机凭证只有“写入”权限，删不掉也覆盖不了已有版本。主机上没有私钥，所以主机被攻破也解不开备份。
3. **私钥不放在主机上**：两把私钥存在 Roo 出海空间凭证库（见 2.1），建议再抄一份纸质的。任意一把都能解密。

另外有两道防线：

- **防止误生成**：部署脚本生成内部密钥之前会运行 `config-backup.sh guard`。如果某个密钥在任一本机快照里出现过，现在却不见了（误删），部署会被拒绝，并打印恢复命令。这样不会悄悄生成一把新的 `SHOP_DATA_KEY`，把旧数据变成解不开的乱码。
- **正式部署必须先有异地副本**：`deploy-prod.sh` 预检时，如果没有配置上传命令或 age 公钥，正式部署会被拒绝（彩排和回滚只告警）。部署过程中，快照上传失败也会拒绝部署。首次部署刚生成的 `SHOP_DATA_KEY` 因此一定会先有异地副本。

## 2. 一次性设置

### 2.1 age 密钥（2026-12-17 已生成）

用户 2026-12-17 决定由 Claude 生成两把密钥，私钥存到 Roo 出海（voyageseek）空间的凭证库：`vk_7b30b1f3…`（account `shop-config-backup-1`，日常恢复用）和 `vk_0ace4290…`（`shop-config-backup-2`，应急用）。公钥写在 `deploy/backup/config-recipients.txt` 里。生成用的临时文件已经删除，两把私钥都用加解密验证过。

- 代价：能解锁 Roo 的 Agent 也能取出私钥，所以备份不再只有用户本人能解开。取用私钥会记入 Roo 的敏感访问日志。
- 建议用户从 Roo 抄一份纸质备份，放保险柜，防止 Roo 本身不可用。
- 换钥匙（比如怀疑私钥泄露）：用 `age-keygen` 生成新钥匙，替换 recipients 文件里的公钥，再执行一次 `push`。旧备份仍然只能用旧私钥解开，所以旧私钥要保留到旧备份过期（90 天保留期 + 180 天版本过期）。

### 2.2 美国站：S3 桶（已存在：2026-12-24 匿名 HEAD 返回 403、不是 404；正式机模板的实例角色已带 `prod/*` 写权限）

- 桶 `shop-config-backup-<账号 ID>`，区域 us-east-1。创建时开启 **Object Lock**（会同时开启版本控制），默认保留 **GOVERNANCE 90 天**；生命周期规则：非当前版本 180 天后过期。默认加密 SSE-S3，阻止公有访问。
- 生产主机的 EC2 角色只给 `s3:PutObject`，范围是 `arn:aws:s3:::<桶>/prod/*`（B2B 部署档与零售共用 `SHOP_ENV=prod`，同一前缀）。没有读、删、列权限。恢复时由你本人在控制台下载，或者用你的账号执行 `aws s3 cp`。
- 主机：正式机模板的 userdata 已装 age 与 aws-cli（snap），不用另装。在 `prod.secrets` 里加一行：
  `CONFIG_BACKUP_UPLOAD_CMD='aws s3 cp --only-show-errors {} s3://<桶>/prod/{name}'`
- 费用：每份备份只有几 KB，每月远低于 1 美元。

### 2.3 中国站：OSS 桶（阿里云就绪后，我来建，先请你确认）

- 杭州地域建 OSS 桶，开启**版本控制**，再设**合规保留策略**（WORM）90 天并锁定；生命周期规则：历史版本 180 天后删除。默认服务端加密，私有读写。
- 给 ECS 的 RAM 角色只授 `oss:PutObject`，范围是 `acs:oss:*:*:<桶>/cn-prod/*`。
- 主机安装 age（Alibaba Cloud Linux 没有软件包时，用 GitHub release 里的静态二进制）和 ossutil，然后在 secrets 里加：
  `CONFIG_BACKUP_UPLOAD_CMD='ossutil cp {} oss://<桶>/cn-prod/{name}'`

### 2.4 定时任务（生产主机 crontab）

```cron
17 * * * *  cd ~/shopping && scripts/ops/config-backup.sh push   --env prod >> /var/backups/shop-prod/backup.log 2>&1
47 11 * * * cd ~/shopping && scripts/ops/config-backup.sh status --env prod >> /var/backups/shop-prod/backup.log 2>&1
```

`push` 在文件没有变化时什么都不做；上传失败时退出码为 1，下次运行会补传。`status` 在“有改动还没备份”或“最新快照没上传”时退出 1，可以接告警。

## 3. 恢复

所有命令都只输出路径和 KEY 名，不输出配置值。`restore` 不带 `--yes` 时只预览，带 `--yes` 才写入。写入前会先给当前文件拍一份快照，所以恢复本身也能撤销。

### 3.1 主机还在，文件被误删或改坏（最常见，约 1 分钟）

```bash
scripts/ops/config-backup.sh list --env prod                       # 找事故前的快照
scripts/ops/config-backup.sh restore --env prod --from ~/.local/state/yuanyuan/config-snapshots/prod/<快照>.tar
scripts/ops/config-backup.sh restore --env prod --from …/<快照>.tar --yes
scripts/deploy-prod.sh --sha "$(git rev-parse HEAD)"                # 让容器用上恢复后的配置
```

部署脚本拒绝时会打印 `guard` 找到的快照路径，直接照着恢复即可。

### 3.2 主机丢了，或者快照目录也没了（约 10–15 分钟，需要从 Roo 取私钥）

1. 从桶里取最新的（或者事故前的）备份：在 S3 控制台按对象名下载 `prod-<时间>-<哈希>.tar.age`，或者用你的账号执行 `aws s3 cp s3://<桶>/prod/<名> .`。要找更早的版本，在控制台打开“显示版本”。
2. 两种做法任选一种：
   - **私钥不上服务器（推荐）**：在自己的电脑上，从 Roo 取出私钥存成临时文件（0600），执行 `age -d -i <私钥文件> -o restore.tar <名>.tar.age`，然后用 `scp` 把 `restore.tar` 传到新主机，执行 `config-backup.sh restore --env prod --from restore.tar --yes`，最后删除 `restore.tar` 和私钥临时文件；
   - 临时把私钥放到新主机：`restore --from <名>.tar.age --identity <私钥文件> --yes`，恢复完立刻删除私钥文件。
3. 先恢复配置，再恢复数据库（`docs/runbook/prod-docker.md` 第 6 节）。顺序不能反：数据库恢复出来以后，需要原来的 `SHOP_DATA_KEY` 才能读出加密字段。

## 4. 恢复演练

上线前做一次，之后每个季度随数据库恢复演练一起做（`prod-docker.md` 第 6 节）。演练不写任何文件：

```bash
# 在你的 Mac 上，或者临时放私钥的机器上
scripts/ops/config-backup.sh drill --env prod --from <从桶里下载的 .tar.age> --identity <私钥文件>
```

期望输出“备份可解密、校验通过”。在生产主机上执行时，还会逐个文件和当前配置比对，应显示“全部一致”。另外要演练一次 3.1（在测试项目上删除 `SHOP_DATA_KEY` 后部署，确认部署被拒绝，然后按提示恢复）。

| 日期 | 环境 | 做法 | 结果 |
|---|---|---|---|
| 2026-12-17 | 本地测试（`scripts/test_config_backup.py`） | 拍快照、加密、上传到本地目录、解密演练、误删后 guard 拒绝、预览恢复与写回 | 13 项通过 |
