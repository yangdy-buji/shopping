# infra（Terraform）

一期 AWS 账号就绪前先用 Docker 部署（见根目录 README“Docker 部署”），Terraform 暂不落地，避免写出无法 plan / apply 验证的代码。

AWS 就绪后按工程与交付规范 §9、非功能与安全基线 §2 补齐：

- 状态：S3 + DynamoDB 锁；按环境分目录 `envs/dev`、`envs/staging`、`envs/prod`
- 模块：network（VPC、2 AZ、1 NAT、VPC 端点）、rds-mysql、redis、opensearch、s3-cloudfront、ses、alb-waf、ecs（集群、web / worker / buyer-web 服务、migrate 一次性任务）、ecr、secrets / parameter store、cloudwatch 告警
- 区域：us-east-1（建议）
