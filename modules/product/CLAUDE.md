# product — 商品（含评价、发品协议）

> 迭代 0 骨架，随功能开发补全。规格以设计文档为准：`docs/design/01-总纲/`。

## 职责
商品（含评价、发品协议）。详见设计分页：03-商品（产品库与商家商品）/*；14-评价。

## 包结构
- `com.yuanyuan.product.api`：对外接口（interface）、DTO（record，命令以 Command 结尾，查询结果以 View 结尾）——其他模块唯一可依赖的包（`@NamedInterface("api")`）
- `com.yuanyuan.product.api.event`：本模块发布的领域事件（实现 `DomainEvent` 的 record，`@NamedInterface("event")`）
- `com.yuanyuan.product.domain` / `application` / `infrastructure`：模块内部，其他模块不可访问

## 对外 api
（暂无）

## 依赖的模块
按总纲 §3“模块间 api 调用矩阵”，只能同步调用矩阵中列出的模块的 api 包。

## 归属的表
登记在 `db/table-owners.yml`（module: product）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不得直接访问外部系统，外部调用一律经 channel 模块；不得调用接口模块（web-*）
