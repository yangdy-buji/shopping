package com.yuanyuan.notification.application;

import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.channel.messaging.api.SendReceipt;

/**
 * 通知模块内部的渠道投递器（变更 iteration-4 #222）：{@link NotificationSendService} 按发送日志的渠道选一个投递器，
 * 在数据库事务外调用。
 * <ul>
 *   <li>EMAIL / SMS：{@link ExternalChannelDeliverer} 委托 channel-messaging 的 MessageDispatcher（按配置路由到供应商）；</li>
 *   <li>INBOX（站内信）：自建、{@link InboxDeliverer} 写本模块的 inbox_message 表，不经渠道模块（变更 iteration-4 #311）。</li>
 * </ul>
 * 约定同 ChannelProvider：明确拒绝抛 BizException（发送日志 FAILED 终态），临时故障抛其他运行时异常（占位保持 PENDING、重投重试）。
 */
interface ChannelDeliverer {

    /** 负责的渠道；不同投递器的渠道不能重叠。 */
    java.util.Set<MessageChannel> channels();

    SendReceipt deliver(Delivery delivery);

    /**
     * @param messageNo 发送日志消息号（站内信可用作消息 id）
     * @param address 收件地址明文（只用于本次投递）；站内信不使用
     * @param category 模板类别（TRANSACTIONAL / MARKETING / OPS），站内信落库
     * @param link 站内跳转路径（模板变量 link），站内信落库
     * @param headers 附加邮件头（List-Unsubscribe、Reply-To 等），外部渠道使用
     * @param bizIdentity 业务身份（决定发信连接），为空用站点身份；站内信不使用
     * @param templateCode 模板编码（模板短信供应商按它选模板，cn-#27）
     * @param variables 模板变量（含验证码等个人信息，只用于本次投递）
     */
    record Delivery(
            MessageChannel channel,
            String messageNo,
            String recipientType,
            long recipientId,
            String address,
            String subject,
            String body,
            String category,
            String link,
            java.util.Map<String, String> headers,
            String bizIdentity,
            String templateCode,
            java.util.Map<String, String> variables) {

        public Delivery {
            variables = variables == null
                    ? java.util.Map.of()
                    : java.util.Collections.unmodifiableMap(variables.entrySet().stream()
                            .filter(e -> e.getKey() != null && e.getValue() != null)
                            .collect(java.util.stream.Collectors.toMap(
                                    java.util.Map.Entry::getKey,
                                    java.util.Map.Entry::getValue,
                                    (a, b) -> b,
                                    java.util.LinkedHashMap::new)));
        }

        /** 没有模板信息（中国站之前的形状）。 */
        public Delivery(
                MessageChannel channel,
                String messageNo,
                String recipientType,
                long recipientId,
                String address,
                String subject,
                String body,
                String category,
                String link,
                java.util.Map<String, String> headers,
                String bizIdentity) {
            this(
                    channel,
                    messageNo,
                    recipientType,
                    recipientId,
                    address,
                    subject,
                    body,
                    category,
                    link,
                    headers,
                    bizIdentity,
                    null,
                    java.util.Map.of());
        }

        public Delivery(
                MessageChannel channel,
                String messageNo,
                String recipientType,
                long recipientId,
                String address,
                String subject,
                String body,
                String category,
                String link) {
            this(
                    channel,
                    messageNo,
                    recipientType,
                    recipientId,
                    address,
                    subject,
                    body,
                    category,
                    link,
                    java.util.Map.of(),
                    null);
        }

        public Delivery(
                MessageChannel channel,
                String messageNo,
                String recipientType,
                long recipientId,
                String address,
                String subject,
                String body) {
            this(
                    channel,
                    messageNo,
                    recipientType,
                    recipientId,
                    address,
                    subject,
                    body,
                    null,
                    null,
                    java.util.Map.of(),
                    null);
        }

        @Override
        public String toString() {
            return "Delivery[channel=" + channel + ", messageNo=" + messageNo + "]";
        }
    }
}
