# dev 演示数据

`scripts/dev-reset.sh` 在迁移完成后按文件名顺序导入本目录的 `*.sql`（只用于本机 dev，不进 staging / 生产）。

- 命名：`{两位序号}_{归属模块}_{内容}.sql`，例如 `10_product_demo_catalog.sql`；只写本模块的表（表归属见 `db/table-owners.yml`）。
- 主键用 9 开头的固定区间（如 900000000001 起），避免与雪花 id 冲突；邮箱用 `@example.test`，电话用 555-01xx。
- 随领域功能一起提交：迭代 1 起补商品、库存、用户的演示数据。
