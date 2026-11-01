/**
 * 领域事件契约库（设计变更 A）。
 *
 * <p>事件按发布模块分包：{@code com.yuanyuan.events.{发布模块}}，与事件目录（系统交互专题 §5）的归属一一对应，
 * 如 trade-events → {@code events.trade}，渠道支付事件 → {@code events.channel.payment}。
 * 本包不属于任何 Modulith 模块；只有对应的发布模块能构造事件（ArchUnit 守护），其他模块只能监听。
 */
package com.yuanyuan.events;
