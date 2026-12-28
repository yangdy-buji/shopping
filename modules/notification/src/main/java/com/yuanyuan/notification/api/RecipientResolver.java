package com.yuanyuan.notification.api;

import java.util.Optional;

/**
 * 收件人解析（设计变更 C1，依赖倒置）：通知模块需要收件地址时只调用本接口，由用户模块实现。
 * 这样模块依赖只有 user → notification 一个方向（用户模块同步调用 sendNow 并实现本接口），
 * 个人信息只保存在用户模块。
 */
public interface RecipientResolver {

    /** 按买家或员工 id 解析收件信息；账号不存在、已注销或已删除时返回空。 */
    Optional<Recipient> resolve(long userId);

    /**
     * 买家账号绑定的手机号（E.164）；没有绑定、账号不存在或已注销时返回空。只用手机号注册的买家没有邮箱，{@link #resolve} 查不到，
     * 发短信用本方法。明文个人信息，只能用于发送。
     */
    default Optional<String> buyerPhone(long userId) {
        return Optional.empty();
    }

    /**
     * 收件信息。email、phone 为明文个人信息，只能用于发送，禁止写入日志、事件与链路（toString 已掩码）。
     *
     * @param locale 如 en-US
     */
    record Recipient(long userId, String email, String phone, String locale) {
        @Override
        public String toString() {
            return "Recipient[userId=" + userId + ", email=***, phone=***, locale=" + locale + "]";
        }
    }
}
