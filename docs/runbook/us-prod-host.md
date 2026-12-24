# 美国站正式机：建机与初始化（2026-12-17）

用户 2026-12-17 决定：正式机由 jack 本人登录 AWS 控制台，用仓库里的 CloudFormation 模板建，不另开正式机程序账号。规格按 2026-12-17 验证机实测定为 t4g.xlarge（16 GB，`docs/launch/us-prod-resources.md` U1）；To C 域名 vsgoods.com。

模板：`deploy/aws/us-prod-host.json`（副本在项目文件 `aws/us-prod-host.json`）。

| 资源 | 说明 |
| --- | --- |
| EC2 | 按需 t4g.xlarge、Ubuntu 24.04 arm64、IMDSv2、开终止保护，关机行为是“停止” |
| 根卷 | gp3 100 GB 加密，**删栈不删卷**（DeleteOnTermination=false），数据卷要手动删 |
| 弹性 IP | DNS 指向它 |
| 安全组 | 只放 Cloudflare 网段 80/443 与 Tailscale UDP 41641，不开 22 |
| IAM 角色 | `shop-prod-ec2`：SSM（Session Manager）+ 只读拉这 5 个 ECR 仓库 + 只能往配置备份桶 `shop-config-backup-<账号 ID>` 的 `prod/*` 写（不能读、删、列；桶已单独建好，不在本模板里，`docs/runbook/config-backup.md` §2.2） |
| ECR | 5 个镜像仓库（`shop-app` 等，标签不可变、留最近 15 个，删栈时保留），见 `docs/runbook/prod-images.md` §7 |
| IAM 用户 | `shop-ecr-push`：只能对这 5 个仓库推、拉，给 vs 推镜像用，模板不生成访问密钥 |

月费约 98（主机）+ 8（盘）+ 3.6（IP）+ ECR 不到 1 ≈ 111 美元，先由 AWS Activate credits 抵扣。

## 1. jack：建栈（约 10 分钟）

1. 用 root 登录 AWS 控制台，区域选 **us-east-1（N. Virginia）**。
2. CloudFormation → 创建堆栈 → “使用新资源（标准）” → 上传模板文件，选 `us-prod-host.json`。
3. 堆栈名填 **`shop-prod-us`**。参数全部保持默认（InstanceType t4g.xlarge、VolumeSize 100、SshPublicKey 是 vs 的公钥）。
4. 下一步到最后，勾选“我确认 AWS CloudFormation 可能创建 IAM 资源（具有自定义名称）”，提交。
5. 等状态变为 `CREATE_COMPLETE`（约 3–5 分钟），在“输出”页记下 `InstanceId`、`ElasticIp` 和 `Registry`，发给 Claude（都不是机密）。
6. IAM → 用户 → `shop-ecr-push` → 安全凭证 → 创建访问密钥（用途选“命令行界面”）。把 Access key ID 和 Secret 存进 Roo 出海空间凭证库，标题“AWS shop-ecr-push AccessKey”（用户名 = Key ID，密码 = Secret），不发聊天。
7. 回复 Claude 是否同意：在 vs 上 `brew install awscli`，并把这把密钥写进 vs 的 `~/.aws/credentials`（profile `shop-ecr-push`）。也可以自己在 vs 上执行 `brew install awscli && aws configure --profile shop-ecr-push`（区域 us-east-1）。

## 2. jack：接入 Tailscale（约 3 分钟）

1. 建栈后等约 5 分钟（userdata 装 Docker、Tailscale）。
2. Tailscale 后台 → Settings → Keys → Generate auth key：**不勾 Reusable、不勾 Ephemeral**（正式机要常驻），Tags 选 `tag:aws`（没有就不选）。
3. EC2 → 实例 → 选 `shop-prod` → 连接 → Session Manager → 连接，在网页终端里执行（key 只在这里粘贴，不经他人、不写进文件或聊天）：
   ```
   sudo tailscale up --auth-key=<刚生成的 key> --hostname=shop-prod
   ```
   网页终端粘贴后要单独按一次回车。看到没有报错即可，回复 Claude“已接入”。
4. 可选：Tailscale 后台给 shop-prod 关掉 Key expiry，免得 180 天后掉线。

## 3. Claude：主机初始化与彩排（jack 接入后）

- 经 tailnet 从 vs 连 `shop@shop-prod`，核对 `/var/log/shop-userdata.log` 末行 `HOSTPREP-OK`。
- 按 `docs/runbook/prod-docker.md` 克隆仓库、备份 cron；按 `docs/runbook/prod-images.md` §7 从 vs 推 ECR、主机拉取（Tailscale 直连断开时 SSH 直传只有 200–300 KB/s）；按 `docs/runbook/prod-rehearsal.md` 用测试密钥彩排部署。

## 4. jack：彩排前还要的（handoff 第 14、19 条）

- Cloudflare：vsgoods.com 的 DNS 记录（`@`、`www`、`admin`、`hooks` 等）指向 `ElasticIp`，橙云；生成 Origin CA 证书（`vsgoods.com` 与 `*.vsgoods.com`）；用 Access 挡住公网，只放你和测试人员（`hooks` 子域要绕开 Access，否则回调进不来）。清单由 Claude 列，你确认后改。
- Stripe / EasyPost 测试模式 webhook 指向 `https://hooks.vsgoods.com/...`，密钥写进主机 `prod.secrets`。

## 5. 停用与删除

- 暂时不用：EC2 → 停止实例（只收盘和 IP 的钱，约 12 美元/月）。
- 彻底删除：先在实例上关掉终止保护，再删栈 `shop-prod-us`，最后到 EC2 → 卷 手动删除留下的根卷（**数据随之消失，先确认已备份**）。ECR 仓库删栈时保留，不要了再到 ECR 控制台手动删除（删仓库会删掉里面的镜像）。删栈前先删 `shop-ecr-push` 的访问密钥，否则删 IAM 用户会失败。
