package com.yuanyuan.notification.application;

import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.channel.messaging.api.SendReceipt;

/**
 * 通知模块内部的渠道投递器（变更 iteration-4 #222）：{@link NotificationSendService} 按发送日志的渠道选一个投递器，
 * 在数据库事务外调用。
 * <ul>
 *   <li>EMAIL / SMS：{@link ExternalChannelDeliverer} 委托 channel-messaging 的 MessageDispatcher（按配置路由到供应商）；</li>
 *   <li>INBOX（站内信）：自建、写本模块的 inbox_message 表，不经渠道模块。表与写入尚未实现（偏好与站内信随后续迭代），
 *       实现时新增一个 {@code channels() = {INBOX}} 的投递器即可；在此之前 INBOX 发送记 FAILED（NOTIFY_CHANNEL_NOT_SUPPORTED）。</li>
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
     */
    record Delivery(
            MessageChannel channel,
            String messageNo,
            String recipientType,
            long recipientId,
            String address,
            String subject,
            String body) {

        @Override
        public String toString() {
            return "Delivery[channel=" + channel + ", messageNo=" + messageNo + "]";
        }
    }
}
