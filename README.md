# shopping

面向美国市场的电商平台（一期自营，二期多商家）。

- 设计文档：`docs/design/`（从 Claude Docs 导出的快照，主文档持续更新：https://claude.ai/artifact/ToTtiryhhzxCwbFeEVBfW4）
- 开发交接说明：`docs/开发交接说明.md`
- Claude Code 工作约定：`CLAUDE.md`

## 计划中的目录结构
```
shopping/
├── backend/            # Maven 多模块（com.yuanyuan），一个 Spring Boot 应用
├── frontend/
│   ├── buyer-web/      # Next.js 买家端
│   └── admin-web/      # 管理后台
├── infra/              # Terraform（AWS ECS Fargate、RDS、Redis、OpenSearch 等）
└── docs/
    ├── design/         # 设计文档
    └── 开发交接说明.md
```
