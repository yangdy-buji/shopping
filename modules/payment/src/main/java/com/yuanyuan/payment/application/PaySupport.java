package com.yuanyuan.payment.application;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.events.payment.PayFlowRecorded;
import com.yuanyuan.payment.domain.PaymentMappings;
import com.yuanyuan.payment.infrastructure.ChannelEventMapper;
import com.yuanyuan.payment.infrastructure.RefundRows.PayFlowRow;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 支付模块内部的公共工具：发号、时钟、资金流水 + PayFlowRecorded、事务提交后执行。 */
@Component
class PaySupport {

    private static final Logger log = LoggerFactory.getLogger(PaySupport.class);

    final IdGenerator ids;
    final Clock clock;
    final ApplicationEventPublisher publisher;
    private final ChannelEventMapper flows;
    private final TransactionTemplate txNew;

    PaySupport(
            IdGenerator ids,
            Clock clock,
            ApplicationEventPublisher publisher,
            ChannelEventMapper flows,
            PlatformTransactionManager tm) {
        this.ids = ids;
        this.clock = clock;
        this.publisher = publisher;
        this.flows = flows;
        this.txNew = new TransactionTemplate(tm);
        this.txNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * 独立的新事务：支付的状态迁移各自提交，既可在监听器事务内调用，也可在事务提交回调（afterCommit）里调用
     * （回调阶段只能用 REQUIRES_NEW 开启新事务）。
     */
    <T> T tx(TransactionCallback<T> action) {
        return txNew.execute(action);
    }

    String no(String prefix) {
        return prefix + ids.nextId();
    }

    Instant now() {
        return clock.instant();
    }

    LocalDateTime nowUtc() {
        return PaymentMappings.utc(clock.instant());
    }

    /**
     * 写资金流水（(provider, channel_ref, type) 唯一，重复写入影响 0 行）并在同一事务内发 PayFlowRecorded（账本现金侧唯一来源）。
     *
     * @param bizCode 所属支付单的业务身份（平台 SPI A4）；提现等与订单无关的流水传空串
     *
     * @return 是否新写入
     */
    boolean recordFlow(
            String type,
            int direction,
            Money amount,
            String provider,
            String channelRef,
            String balanceTxnId,
            String payNo,
            String parentOrderNo,
            String bizNo,
            String refBizType,
            String refBizNo,
            String bizCode) {
        PayFlowRow f = new PayFlowRow();
        f.id = ids.nextId();
        f.flowNo = no("FL");
        f.type = type;
        f.direction = direction;
        f.amount = amount.amount();
        f.currency = amount.currency().getCurrencyCode();
        f.provider = provider;
        f.channelRef = channelRef;
        f.balanceTxnId = balanceTxnId;
        f.payNo = payNo;
        f.bizNo = bizNo;
        f.occurredAt = nowUtc();
        f.createdAt = f.occurredAt;
        if (flows.insertFlowIgnore(f) == 0) {
            return false;
        }
        publisher.publishEvent(new PayFlowRecorded(
                DomainEvent.newEventId(),
                f.flowNo,
                now(),
                f.flowNo,
                type,
                direction,
                amount,
                provider,
                channelRef,
                balanceTxnId,
                payNo,
                parentOrderNo,
                refBizType,
                refBizNo,
                bizCode));
        return true;
    }

    /**
     * 当前事务提交后执行（渠道调用不放在数据库事务里）；没有实际事务时立即执行。异常只记录，由兜底任务补偿。
     *
     * <p>挂在 afterCompletion(COMMITTED) 而不是 afterCommit：调用方本身可能正处在另一个同步回调的 afterCommit 阶段
     * （如售后在事务提交回调里调 PaymentApi.refund），此时新登记的同步收不到 afterCommit（Spring 已在遍历快照），
     * 但随后的 afterCompletion 会重新取同步列表，仍能执行；回滚时不执行（由兜底任务按尝试号补发）。
     */
    void afterCommit(String what, Runnable r) {
        Runnable safe = () -> {
            try {
                r.run();
            } catch (RuntimeException e) {
                log.warn("after-commit task {} failed, left for compensation job: {}", what, e.toString());
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()
                && TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status == STATUS_COMMITTED) {
                        safe.run();
                    }
                }
            });
        } else {
            safe.run();
        }
    }
}
