# aliyun-sms-mock — 阿里云短信本地模拟服务

中国站 C5-1a（变更 cn-#50）。阿里云短信签名与模板审核下来之前，中国站 staging 的短信接入包 `messaging-aliyun-sms`（`plugins/shop-plugin-messaging-aliyun-sms`，连接 `aliyun-sms-main`）对接它，买家手机号验证码登录才走得通。Node 22 标准库，无依赖，状态在内存。

## 接口
| 接口 | 说明 |
| --- | --- |
| `POST /` | Dysmsapi 2017-05-25 `SendSms`（RPC 风格表单，SignatureVersion 1.0，HMAC-SHA1）。成功 `{"Code":"OK","Message":"OK","BizId","RequestId"}`；缺参数 400 `MissingParameter`、签名不对 400 `SignatureDoesNotMatch`、AccessKeyId 不存在 404 `InvalidAccessKeyId.NotFound`、重复 nonce 400 `SignatureNonceUsed`、号码不合法 200 `isv.MOBILE_NUMBER_ILLEGAL` |
| `GET /_mock/health` | 健康检查 |
| `GET /_mock/messages?phone=` | 收到的短信，最新在前（号码、签名、模板号、模板参数、时间）；`phone` 可带 `+86`。演示与 E2E 脚本从这里读验证码 |
| `POST /_mock/fault` | 故障注入：`{"code": "isv.BUSINESS_LIMIT_CONTROL", "count": 1}` 之后 1 次返回该码（HTTP 200）；`{"code": "Throttling.User", "status": 400}` 一直返回；`{"code": ""}` 清除 |
| `POST /_mock/reset` | 清空短信、故障与 nonce 记录 |

验签：设了 `ALIYUN_SMS_MOCK_ACCESS_KEY_ID` 与 `ALIYUN_SMS_MOCK_ACCESS_KEY_SECRET` 时按官方算法核对（与接入包 `AliyunRpcSigner` 同一组文档示例向量），没设时不核对。日志只打印方法、路径、状态码与号码后四位，不打印验证码与密钥。

## 运行与测试
- compose 服务 `aliyun-sms-mock`（profile `cn-mocks`，只在中国站部署启动；容器内 `http://aliyun-sms-mock:12121`，中国站 staging 主机端口 22121）。后端经 `deploy/env/cn-staging.site.env` 的 `ALIYUN_SMS_ENDPOINT` 指向它；AccessKey 由部署脚本首次部署时随机生成（secrets 文件 `SHOP_SECRET_STAGING_ALIYUN_SMS_ACCESS_KEY_ID` / `_SECRET`），同时传给模拟服务与后端。
- `node --test deploy/docker/aliyun-sms-mock/test.mjs`（门禁 mocks 一道）。
- 切到真实阿里云短信：`ALIYUN_SMS_ENDPOINT` 留空、填审核通过的签名与模板号，secrets 文件换成 RAM 子账号的 AccessKey（`docs/runbook/cn-aliyun-sms.md`）。
