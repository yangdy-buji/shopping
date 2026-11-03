package com.yuanyuan.channel.messaging.api;

/**
 * 消息渠道 SPI（通知与统计 §3“渠道用 SPI（ChannelProvider）接入”）：每个供应商一个实现，实现类只放在 channel-messaging 内部
 * （如 infrastructure 下的 SMTP），注册为 Spring Bean 即被 {@link MessageDispatcher} 收集，按配置
 * {@code shop.messaging.routes.<渠道>=<供应商标识>} 选用。更换供应商只改配置，不改业务代码。
 *
 * <p>放在 api 包是为了与 DTO 同处、让集成测试能注册替身供应商；业务模块（notification）只调用 {@link MessageDispatcher}，
 * 不直接调用本接口。
 *
 * <p>实现约定：
 * <ul>
 *   <li>不记录收件地址与正文（日志、异常信息、指标标签都不行）；</li>
 *   <li>供应商明确拒绝（地址无效、未配置等，重试无意义）抛 {@link com.yuanyuan.common.BizException}，调用方记 FAILED 终态；</li>
 *   <li>临时故障（超时、连接失败）抛其他运行时异常，调用方保留重试；</li>
 *   <li>单次调用超时不超过 5 秒（非功能与安全基线 §4）。</li>
 * </ul>
 */
public interface ChannelProvider {

    /** 服务的渠道（一个实现只服务一个渠道；同一供应商覆盖多个渠道时注册多个实现）。 */
    MessageChannel channel();

    /** 供应商标识，同一渠道内唯一，小写（如 smtp、ses、twilio）；路由配置与发送日志 provider 字段用。 */
    String code();

    Capabilities capabilities();

    SendReceipt send(OutboundMessage message);

    /**
     * 能力声明（调用方可据此决定是否渲染主题 / HTML；供应商对不支持的部分忽略而不报错）。
     *
     * @param subject 是否发送主题
     * @param html 是否发送 HTML 正文
     */
    record Capabilities(boolean subject, boolean html) {}
}
