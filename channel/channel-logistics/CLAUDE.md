# channel-logistics — 物流渠道（EasyPost）

> 迭代 0 骨架，随功能开发补全。规格以设计文档为准：`docs/design/01-总纲/`。

## 职责
物流渠道（EasyPost）。详见设计分页：11-履约与物流；专题 01-系统交互。

## 包结构
- `com.yuanyuan.channel.logistics.api`：对外接口（interface）、DTO（record，命令以 Command 结尾，查询结果以 View 结尾）——其他模块唯一可依赖的包（`@NamedInterface("api")`）
- 领域事件：不放在本模块，放在事件契约库 shop-events 的 `com.yuanyuan.events.channel.logistics` 包（实现 `DomainEvent` 的 record；只有本模块能构造，设计变更 A）
- `com.yuanyuan.channel.logistics.domain` / `application` / `infrastructure`：模块内部，其他模块不可访问

## 对外 api
- `AddressVerifier`：地址校验。`shop.channel.logistics.address-verifier=stub`（默认，EasyPost 测试 key 到位前）或 `easypost`（`EASYPOST_API_KEY`）；超时 3 秒、不重试，失败抛 `CHANNEL_ADDRESS_VERIFY_UNAVAILABLE`
- 只被 fulfillment、user（地址校验，设计变更 iteration-1 #4）与 web-hook 调用（ArchUnit）

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 归属的表
登记在 `db/table-owners.yml`（module: channel-logistics）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不写业务表、不含业务规则；密钥只在本模块读取
