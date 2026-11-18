package com.yuanyuan.spi.support;

/** 客服工具能力（名称写进 {@code ProviderDescriptor.capabilities}；与端口的对应由 TCK 的 {@code SupportToolProviderTck} 校验）。 */
public enum SupportCapability {
    /** 取会话快照（工单端口）。 */
    TICKET_READ,
    /** 回写自定义字段（工单端口）。 */
    TICKET_WRITE,
    /** 隐私删除会话（工单端口）。 */
    CONVERSATION_DELETE,
    /** 入站 webhook 验签与标准化（webhook 端口）。 */
    WEBHOOK,
    /** 侧栏请求验签（webhook 端口）。 */
    SIDEBAR,
    /** 工单端口真的访问外部系统（不对应端口；桩不声明，平台调用记录记 STUBBED）。 */
    EXTERNAL_CALLS
}
