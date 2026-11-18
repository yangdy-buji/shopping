package com.yuanyuan.spi.ext;

/**
 * 扩展点标记接口（专题“模型扩展与打标”§9.2；SPI 规范页「业务扩展点的统一外形」）：每个扩展点一个子接口，放在所属模块内部，并用
 * {@link ExtensionPointSpec} 声明执行策略、失败策略、超时与是否允许在事务内调用。实现类用 {@link Extension} 声明匹配条件，经运行时
 * （shop-spi-runtime 的 {@code ExtensionExecutor} / {@code SpiInvoker#ext}）按业务身份与匹配条件选中执行。
 */
public interface ExtensionPoint {}
