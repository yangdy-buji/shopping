# 运行手册：用受限程序账号建删云验证机（AWS + 阿里云 + Cloudflare）

> 给 Agent 看。读完应能：①理解这套环境怎么搭起来的、为什么这样设计；②在不需要用户登录控制台的前提下，自己建验证机、远程执行命令、销毁；③在新账号/新项目里照样搭一套。
> 2026-12-17 首次搭建并完整演练通过（AWS、阿里云各建删一轮，无残留）。

## 1. 设计原则

- **最小权限程序账号 + 官方 API/CLI**，不用 root/主账号，不自建 MCP。程序账号只能碰“验证机”这一类资源，碰不了生产、IAM/RAM、其他区域。
- **人只做三件事**：登录控制台并过 MFA/短信（建账号那一次）、自己生成 AccessKey 并存进凭证库、付钱（充值/批准收费）。Agent 不代填密码、不看 AccessKey 生成页面。
- **密钥不落地**：AccessKey 只存在 Roo 凭证库；Agent 每次用时取出，只放在当前命令的环境变量里，不写文件、不进回复/提交/日志。
- **机器不闲置**：验证机都带 `purpose=verification-temporary` 标签和自动到期（AWS 机内 `shutdown -h +N`，阿里云 `AutoReleaseTime`）；遇阻塞先删机器再排查（用户长期要求）。
- **预算兜底**：两边都有月度预算告警；阿里云策略无法禁止包年包月下单，靠预算告警发现。

## 2. 现有资源一览

| | AWS（VOYAGESEEK LLC，057193911092，us-east-1） | 阿里云（主账号 gongfantech，cn-hangzhou） |
|---|---|---|
| 程序账号 | IAM 用户 `shop-verify-bot`（无控制台登录） | RAM 用户 `shop-verify-bot`（无控制台登录） |
| 权限 | 托管策略 `shop-verify-bot` | 自定义策略 `shop-verify-bot-ecs-hangzhou`（当前 v2） |
| 创建方式 | root 建的 CloudFormation 栈 `shop-iam-bootstrap` | 主账号 Cloud Shell + `aliyun ram ...` |
| 机器角色 | 固定实例配置文件 `shop-verify-ec2`（SSM + 读 `/shop/verify/*`） | 无（用云助手，不需要角色） |
| 预算 | `shop-monthly` 100 USD/月，50%/100% 实际、100% 预测 → aws@vsmall.cc | `shop-monthly` ¥500/月，80% 实际、100% 预测 → 联系人邮件+短信 |
| AccessKey | Roo 出海（voyageseek）空间：`AWS shop-verify-bot AccessKey`（vk_97b48a13-…） | 同空间：`阿里云 shop-verify-bot AccessKey`（vk_f09f1b24-…） |
| 远程执行 | SSM `AWS-RunShellScript`（不开 22 端口） | 云助手 `RunCommand` |

文件（项目共享文件夹 `/mnt/project-files/`）：

- `aws/shop-iam-bootstrap.pretty.json`：IAM 角色、用户、策略、预算的模板（root 建，bot 改不了）。
- `aws/shop-verify-bot-policy.json`：AWS 程序账号策略原文。
- `aws/us-verify-spot.json`（`.pretty.json` 可读版）：验证机模板（Spot、SG 只放 Cloudflare 80/443、SSM、到时自毁、userdata 装 Docker/Tailscale）。
- `aliyun/shop-verify-bot-policy.json`：阿里云策略原文（v2）。
- `aliyun/ali.py`：阿里云 RPC 签名小脚本（AK/SK 走环境变量，无第三方依赖）。

## 3. 权限边界（改之前先读）

**AWS `shop-verify-bot` 能做**：us-east-1 只读（EC2/CFN/SSM）；建/改/删名字是 `shop-verify-*` 的栈；`RunInstances` 必须带标签 `purpose=verification-temporary` 且机型是 `t4g.*`、`m7g.large~2xlarge`、`c7g.xlarge~2xlarge`；只停/删/重启/SSM 带该标签的实例；读 `/shop/verify/*` 参数；只能 PassRole `shop-verify-ec2`。
**不能做**：IAM 任何写操作、其他区域、其他栈（含 `shop-iam-bootstrap`）、无标签或大机型开机；任何 `env=prod` 标签的资源一律显式拒绝。

**阿里云 `shop-verify-bot` 能做**：杭州 ECS 建/释放/启停/查询、安全组增删改、密钥对、打标签、云助手（RunCommand/InvokeCommand）；杭州 VPC/交换机只读。
**不能做**：其他区域、建 VPC、做镜像、RAM、费用中心。

## 4. 从零搭建（新账号/新项目照做）

### 4.1 AWS
1. 用户在 Claude 桌面应用内置浏览器登录 root/管理员并过 MFA。
2. CloudShell 若报 AccountNotVerified（新账号常见），改用 CloudFormation：控制台“创建栈 → 上传模板文件”。Agent 可在页面里用 JS 给 `input[type=file]` 塞 `DataTransfer` 文件来上传模板，不必让用户选文件。
3. 用 `shop-iam-bootstrap` 模板建栈（参数：告警邮箱、预算金额；勾选 IAM 命名资源确认）。
4. **用户本人**在 IAM → 用户 → `shop-verify-bot` → Security credentials → Create access key（用途 CLI），把 Key ID / Secret 存进 Roo 凭证库（用户名=Key ID，密码=Secret）。Agent 在这一步不截图、不读页面。
5. Agent 取 Key 做验证（见 §6 自检）。

### 4.2 阿里云
1. 用户登录主账号。RAM 网页的“脚本编辑”是 Monaco 编辑器，自动化键入/粘贴 JSON 会乱，**改用 Cloud Shell**（shell.aliyun.com，首次要用户收短信验证码）。
2. 在 Cloud Shell 里：
   ```bash
   echo '<策略JSON单行>' > p.json && python3 -m json.tool p.json >/dev/null
   aliyun ram CreatePolicy --PolicyName shop-verify-bot-ecs-hangzhou --PolicyDocument "$(cat p.json)"
   aliyun ram CreateUser --UserName shop-verify-bot --DisplayName shop-verify-bot
   aliyun ram AttachPolicyToUser --PolicyType Custom --PolicyName shop-verify-bot-ecs-hangzhou --UserName shop-verify-bot
   # 改策略：
   aliyun ram CreatePolicyVersion --PolicyName shop-verify-bot-ecs-hangzhou --SetAsDefault true --PolicyDocument "$(cat p2.json)"
   ```
   终端里 `type` 输入后要单独按 Return。
3. 预算：费用与成本 → 预算管理 → 免费开通 → 创建预算。第一次加告警会弹“授权读取联系人”，这是授权操作，让用户自己点。注意向导“下一步”点两次会跳过预警设置那一步，要回去补。
4. **用户本人**在 RAM 用户 → 凭证管理 → 创建 AccessKey，存进 Roo 凭证库。
5. 按量付费要求账户余额 ≥ ¥100，不够时开机会报 `InvalidAccountStatus.NotEnoughBalance`，请用户充值。

### 4.3 云端容器网络
Claude 云端容器默认白名单不含阿里云 API。已在 Default 环境加了 `ecs.cn-hangzhou.aliyuncs.com`、`vpc.cn-hangzhou.aliyuncs.com`（用 `update_environment`，用户点审批卡）。AWS 的 `*.amazonaws.com` 默认已放行。2026-12-19 另加了 `api.cloudflare.com`（Cloudflare API，见第 9 节）。用户设备的 VM 同样不通阿里云。

## 5. 日常使用

### 5.1 取凭证（每次会话）
```text
roo_unlock(mode=approve)               # 用户开了自动审批时直接返回 session_token
vault_get(workspace=voyageseek, id=<见上表>, mode=REVEAL)
... 用完 ...
roo_lock(session_token)                # 把它返回的提醒原样转告用户
```
Key 只放进当前命令的 `export`，不要写 `~/.aws/credentials` 或任何文件。

### 5.2 AWS：建 → 远程执行 → 删
```bash
export AWS_ACCESS_KEY_ID=… AWS_SECRET_ACCESS_KEY=… AWS_DEFAULT_REGION=us-east-1
aws cloudformation create-stack --stack-name shop-verify-<用途> \
  --template-body file:///mnt/project-files/aws/us-verify-spot.json \
  --parameters ParameterKey=InstanceType,ParameterValue=t4g.xlarge \
               ParameterKey=MaxLifetimeMinutes,ParameterValue=180 \
               'ParameterKey=SshPublicKey,ParameterValue=<公钥>' \
  --tags Key=purpose,Value=verification-temporary
aws cloudformation wait stack-create-complete --stack-name shop-verify-<用途>
IID=$(aws cloudformation describe-stacks --stack-name shop-verify-<用途> \
  --query "Stacks[0].Outputs[?OutputKey=='InstanceId'].OutputValue" --output text)
# 等 SSM 在线（约 1 分钟）
aws ssm describe-instance-information --filters Key=InstanceIds,Values=$IID --query 'InstanceInformationList[0].PingStatus'
CID=$(aws ssm send-command --instance-ids $IID --document-name AWS-RunShellScript \
  --parameters 'commands=["uname -a","docker ps"]' --query Command.CommandId --output text)
aws ssm get-command-invocation --command-id $CID --instance-id $IID --query '[Status,StandardOutputContent]'
# 销毁（实例、SG、启动模板一起删）
aws cloudformation delete-stack --stack-name shop-verify-<用途>
aws cloudformation wait stack-delete-complete --stack-name shop-verify-<用途>
```
- 栈名**必须**以 `shop-verify-` 开头，否则 AccessDenied。
- 模板 userdata 会从 `TailscaleKeyParam`（默认 `/shop/verify/tailscale-authkey`）取 Tailscale 一次性 key。只是演练/不需要进 tailnet 时，把该参数指向一个不存在的路径，避免把真 key 用掉。
- 交互终端需本机装 session-manager-plugin 才能 `aws ssm start-session`；批量命令用 `send-command` 即可。

### 5.3 阿里云：建 → 远程执行 → 释放
```bash
export AK=… SK=…
A="python3 -I /mnt/project-files/aliyun/ali.py"      # 用法：$A <ecs|vpc> <Action> Key=Value ...
$A vpc DescribeVSwitches                               # 现有：vsw-bp1x3sh17jldg1uvavwoa（cn-hangzhou-k），vpc-bp1pffpbmj2fx9d9v4mx0
$A ecs DescribeImages ImageOwnerAlias=system ImageName='ubuntu_22_04_x64*' PageSize=5
SG=$($A ecs CreateSecurityGroup VpcId=vpc-bp1pffpbmj2fx9d9v4mx0 SecurityGroupName=shop-verify-<用途> \
      Tag.1.Key=purpose Tag.1.Value=verification-temporary | python3 -c "import sys,json;print(json.load(sys.stdin)['SecurityGroupId'])")
$A ecs RunInstances ImageId=ubuntu_22_04_x64_20G_alibase_20261123.vhd InstanceType=ecs.e-c1m1.large \
   SecurityGroupId=$SG VSwitchId=vsw-bp1x3sh17jldg1uvavwoa InstanceChargeType=PostPaid \
   SpotStrategy=SpotAsPriceGo InternetMaxBandwidthOut=0 SystemDisk.Category=cloud_essd_entry SystemDisk.Size=20 \
   InstanceName=shop-verify-<用途> Tag.1.Key=purpose Tag.1.Value=verification-temporary \
   AutoReleaseTime=$(date -u -d '+3 hour' +%Y-%m-%dT%H:%M:00Z)
$A ecs DescribeCloudAssistantStatus InstanceId.1=<i-…>          # 等 CloudAssistantStatus=true（约 30 秒）
$A ecs RunCommand Type=RunShellScript CommandContent='uname -a; docker ps' InstanceId.1=<i-…> Timeout=60
$A ecs DescribeInvocationResults InvokeId=<t-…>                 # Output 是 base64
$A ecs DeleteInstance InstanceId=<i-…> Force=true               # 开机后约 1 分钟内会报 Initializing，重试
$A ecs DeleteSecurityGroup SecurityGroupId=$SG                  # 实例释放完再删
```
- 真要跑中国站整套时，机型按需求选（cn-trial 用的是 4C16G），公网带宽、磁盘大小相应调整；包年包月机器（如 ICP 备案用）不走这个账号，由用户在控制台下单。
- 云助手也能直接操作现有机器（例如 cn-trial `i-bp17p4zl1hpftnbs2lmw`），不必再走用户 Mac 的 Remote Control。动在用的机器前先问清楚有没有别的线程在用。
- 官方 `aliyun` CLI 从 GitHub 下载在云端容器里失败、Python 官方 SDK 不走代理，所以用 `ali.py`（标准库 urllib，自动走 HTTPS_PROXY）。

## 6. 自检清单（新 Key 或改权限后）

AWS（应成功）：`sts get-caller-identity`、`cloudformation validate-template`、`ec2 run-instances --dry-run` 带标签的 t4g.large Spot。
AWS（应被拒）：不带标签 / m7g.8xlarge 的 dry-run、`iam list-users`、`--region us-west-2`、删 `shop-iam-bootstrap`。
阿里云（应成功）：杭州 `DescribeInstances`、`DescribeSecurityGroups`、`vpc DescribeVpcs`。
阿里云（应被拒）：`RegionId=cn-shanghai` 查询、`CreateImage`、`vpc CreateVpc`。

## 7. 踩过的坑

| 现象 | 原因 / 处理 |
|---|---|
| AWS CloudShell：AccountNotVerified | 新账号验证未完成；改用 CloudFormation 控制台 |
| 阿里云 `CreateSecurityGroup` 返回 Forbidden.RAM | ECS 写操作同时要对 `acs:vpc:cn-hangzhou:*:*` 授权；策略 v2 已加，另加了 `acs:ecs:*:*:image/*` |
| 阿里云 RAM 网页策略编辑器粘贴失败 | Monaco 编辑器，用 Cloud Shell + `aliyun ram` |
| 阿里云开机 `NotEnoughBalance` | 按量付费需余额 ≥ ¥100，请用户充值 |
| 阿里云刚开机就释放报 `IncorrectInstanceStatus.Initializing` | 等 10–30 秒重试 |
| 阿里云 API 连接被拒（403 from proxy） | 云端环境白名单缺对应域名，`update_environment` 加具体主机名 |
| 预算向导跳过了预警设置 | “下一步”点了两次，回上一步补 |
| Cloudflare 后台页里 `fetch('/api/v4/…')` 写操作（DELETE/POST）返回 403 “Sorry, you have been blocked” | 后台会话只能读，写会被 Cloudflare 自己的防护拦下；改用第 9 节的 API Token 从云端容器直连 `api.cloudflare.com` |

## 8. 需要人参与的事

- 生成/轮换 AccessKey（建议每年一次；疑似泄露时在 IAM/RAM 控制台停用并删除旧 Key，再生成新的存回 Roo）。
- 扩权限：改 `shop-iam-bootstrap` 栈（root）或 RAM 策略新版本（主账号）。Agent 不能自己扩权。
- 付费：阿里云充值、包年包月下单、改预算金额。
- 开会计费的机器前先告诉用户一声；验证结束立刻销毁。

## 9. Cloudflare（vsgoods.com 的临时 DNS、隧道、Access）

验证站经 cloudflared 隧道接到 vsgoods.com，测完要删 CNAME、隧道、Access 应用等。2026-12-19 起这些都用 API Token 操作，不再请用户登录后台。

- 凭证：Roo 出海（voyageseek）空间，站点 `api.cloudflare.com`，标题“Cloudflare shop-verify API Token”（vk_ca644c11-…）。Token 在 jack 的用户下创建，无到期日，不限 IP。
- 权限（只有这些）：
  - 区域 vsgoods.com：DNS Edit、Zone Read。
  - 账户 VoyageSeek LLC：Cloudflare Tunnel Edit、Access: Apps and Policies Edit、Access: Organizations, Identity Providers, and Groups Edit。
  - 不能动其他区域的 DNS、WAF、Workers、账单、成员。要别的权限请用户在 My Profile → API tokens 编辑这个 Token。
- 常量：账户 ID `54d37c7306cbc337dbac6722b9445165`，vsgoods.com 区域 ID `ef819cdb994cc31b35437cb32f010c5f`。
- 用法（Token 只放在当前命令的环境变量里）：

```bash
B=https://api.cloudflare.com/client/v4; A=54d37c7306cbc337dbac6722b9445165; Z=ef819cdb994cc31b35437cb32f010c5f
H=(-H "Authorization: Bearer $CF_API_TOKEN")
curl -s "${H[@]}" $B/user/tokens/verify                                   # 自检：status=active
curl -s "${H[@]}" "$B/zones/$Z/dns_records?per_page=200"                 # 列 DNS（临时记录 comment 带“shop-verify 临时”）
curl -s -X POST "${H[@]}" -H 'content-type: application/json' $B/zones/$Z/dns_records \
  -d '{"type":"CNAME","name":"www","content":"<隧道ID>.cfargotunnel.com","proxied":true,"comment":"shop-verify 临时，测完删除"}'
curl -s -X DELETE "${H[@]}" $B/zones/$Z/dns_records/<记录ID>
curl -s "${H[@]}" "$B/accounts/$A/cfd_tunnel?is_deleted=false"           # 列隧道
curl -s -X DELETE "${H[@]}" $B/accounts/$A/cfd_tunnel/<隧道ID>/connections # 先断连接
curl -s -X DELETE "${H[@]}" $B/accounts/$A/cfd_tunnel/<隧道ID>
curl -s "${H[@]}" $B/accounts/$A/access/apps                              # Access 应用
curl -s -X DELETE "${H[@]}" $B/accounts/$A/access/apps/<应用ID>
curl -s "${H[@]}" $B/accounts/$A/access/identity_providers               # 登录方式（One-time PIN 等）
```

- 规矩：只删 comment 带“shop-verify 临时”的 DNS 记录和名字以 `shop-verify-` 开头的隧道、Access 应用；`fs`、`ntfy`、`passport`、`roo`、`shop-dev-hooks`、`shop-staging-b2b`、`spider` 等隧道和邮件相关 DNS（MX、SPF、DKIM、DMARC、send/rsend）是在用的，不要碰。
- 2026-12-19 首次使用：删掉了 shop-verify 的 9 条 CNAME、隧道 shop-verify-vsgoods、Access 应用 shop-verify-vsgoods 和 One-time PIN 登录方式，全部成功。
- 轮换或作废：用户在 Cloudflare 后台 My Profile → API tokens 里 Roll 或 Delete，新值存回 Roo 同一条凭证。
