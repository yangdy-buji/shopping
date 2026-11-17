package com.yuanyuan.events.trade;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.List;

/**
 * 付款后改收货地址成功（父单维度）。不带地址明细：根约定事件不得含明文个人信息，只带州与邮编前 3 位（§5 二期映射口径，变更 #22）；发货单已由 updateReceiver 同步更新。
 * 订阅：notification（确认邮件，收件信息由通知按 userId 自取）、report（税务记录）。bizNo = parentOrderNo。
 *
 * @param operatorType BUYER / OPS
 * @param bizCode 受影响子单业务身份的最近公共祖先（同 OrderCreated，变更 platform-spi #11）
 */
public record OrderAddressChanged(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String changeNo,
        long userId,
        List<String> orderNos,
        int addressVersion,
        String newState,
        String newZip3,
        boolean crossState,
        List<OrderFeeDiffBrief> diffs,
        Money refundAmount,
        String operatorType,
        String bizCode)
        implements DomainEvent {

    /** 旧格式（A3 之前未带 bizCode）的事件反序列化时缺失的业务身份按空串处理，不抛异常（平台 SPI 计划“风险与应对”）。 */
    public OrderAddressChanged {
        bizCode = bizCode == null ? "" : bizCode;
    }

    /** A3 之前的签名（bizCode 为空串）：过渡用，只给其他模块的测试；交易模块发事件一律传真实业务身份。A7 删除。 */
    public OrderAddressChanged(
            String eventId,
            String bizNo,
            Instant occurredAt,
            String changeNo,
            long userId,
            List<String> orderNos,
            int addressVersion,
            String newState,
            String newZip3,
            boolean crossState,
            List<OrderFeeDiffBrief> diffs,
            Money refundAmount,
            String operatorType) {
        this(
                eventId,
                bizNo,
                occurredAt,
                changeNo,
                userId,
                orderNos,
                addressVersion,
                newState,
                newZip3,
                crossState,
                diffs,
                refundAmount,
                operatorType,
                "");
    }
}
