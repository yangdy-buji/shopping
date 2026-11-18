package com.yuanyuan.spi.support;

/**
 * 验签后的侧栏请求。
 *
 * @param ticketId 侧栏所在会话
 * @param customerEmail 明文邮箱（只用于按邮箱识别买家，不落日志；toString 掩码）
 */
public record SidebarRequest(String ticketId, String customerEmail, String buyerToken, String orderNo) {

    @Override
    public String toString() {
        return "SidebarRequest[ticketId=" + ticketId + ", customerEmail=***, orderNo=" + orderNo + "]";
    }
}
