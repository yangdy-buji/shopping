# channel-logistics — 物流渠道（EasyPost）

> 迭代 0 骨架，随功能开发补全。规格以设计文档为准：`docs/design/01-总纲/`。

## 职责
物流渠道（EasyPost）。详见设计分页：11-履约与物流；专题 01-系统交互。

## 包结构
- `com.yuanyuan.channel.logistics.api`：对外接口（interface）、DTO（record，命令以 Command 结尾，查询结果以 View 结尾）——其他模块唯一可依赖的包（`@NamedInterface("api")`）
- `com.yuanyuan.channel.logistics.api.event`：本模块发布的领域事件（实现 `DomainEvent` 的 record，`@NamedInterface("event")`）
- `com.yuanyuan.channel.logistics.domain` / `application` / `infrastructure`：模块内部，其他模块不可访问

## 对外 api
（暂无）

## 依赖的模块
平台配置（只读）。只被对应领域模块调用（ArchUnit 守护）。

## 归属的表
登记在 `db/table-owners.yml`（module: channel-logistics）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不写业务表、不含业务规则；密钥只在本模块读取
