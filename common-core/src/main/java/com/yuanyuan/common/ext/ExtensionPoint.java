package com.yuanyuan.common.ext;

/**
 * 扩展点标记接口（专题“模型扩展与打标”§9.2）：每个扩展点一个子接口，放在所属模块内部，并用 {@link ExtensionPointSpec} 声明执行策略与失败降级。
 * 只允许平台代码实现（§9.5），实现类用 {@link Extension} 声明匹配条件。
 */
public interface ExtensionPoint {}
