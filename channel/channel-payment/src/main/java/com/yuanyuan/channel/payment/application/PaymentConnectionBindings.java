package com.yuanyuan.channel.payment.application;

import com.yuanyuan.channel.payment.infrastructure.PaymentConnectionBindingMapper;
import com.yuanyuan.common.id.IdGenerator;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 渠道对象 → 连接的读写（平台 SPI 计划 M5 步骤 5，M5-1 方案 B）。写在渠道调用之后、不在事务里（外部调用不在事务内）；写失败只记日志
 * ——找不到绑定时按默认连接处理，一期每个提供方只有一个连接，结果相同。
 */
final class PaymentConnectionBindings {

    enum Type {
        PAYMENT,
        CHARGE,
        REFUND,
        DISPUTE,
        CUSTOMER,
        WALLET_ORDER,
        /** 商家收款账户与转账（iteration-5 #1068）。 */
        SELLER_ACCOUNT,
        SELLER_TRANSFER,
        /** 商家进件申请号（#1072）。 */
        SELLER_APPLYMENT
    }

    private static final Logger log = LoggerFactory.getLogger(PaymentConnectionBindings.class);

    private final PaymentConnectionBindingMapper mapper;
    private final IdGenerator ids;
    private final Clock clock;

    PaymentConnectionBindings(PaymentConnectionBindingMapper mapper, IdGenerator ids, Clock clock) {
        this.mapper = mapper;
        this.ids = ids;
        this.clock = clock;
    }

    void bind(String provider, Type type, String objectId, String connectionId, String bizCode) {
        if (objectId == null || objectId.isBlank() || connectionId == null || connectionId.isBlank()) {
            return;
        }
        try {
            mapper.insertIgnore(
                    ids.nextId(),
                    provider,
                    type.name(),
                    objectId,
                    connectionId,
                    bizCode == null ? "" : bizCode,
                    LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
        } catch (RuntimeException e) {
            log.error("payment connection binding not written: provider={} type={} ({})", provider, type, e.toString());
        }
    }

    /** 绑定的连接；没有为 {@code null}。 */
    String find(String provider, Type type, String objectId) {
        if (objectId == null || objectId.isBlank()) {
            return null;
        }
        return mapper.find(provider, type.name(), objectId);
    }
}
