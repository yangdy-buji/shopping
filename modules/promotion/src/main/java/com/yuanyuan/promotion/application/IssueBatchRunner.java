package com.yuanyuan.promotion.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.promotion.api.CouponSource;
import com.yuanyuan.promotion.api.PromotionError;
import com.yuanyuan.promotion.infrastructure.CouponIssueBatchMapper;
import com.yuanyuan.promotion.infrastructure.CouponIssueBatchRow;
import com.yuanyuan.promotion.infrastructure.CouponTemplateMapper;
import com.yuanyuan.promotion.infrastructure.CouponTemplateRow;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 执行发券批次（设计“issue 异步执行，返回批次状态”）：逐个买家在独立事务内发券，(batchNo, buyerId) 唯一约束保证重跑不重发；
 * 已达每人持有上限或券已领完的计入 skipped。名单批次由 {@link IssueBatchJob} 扫描执行，客服单张补发在 issue 内同步执行。
 */
@Component
class IssueBatchRunner {

    private static final Logger log = LoggerFactory.getLogger(IssueBatchRunner.class);

    /**
     * RUNNING 批次的租期：超过它没有收尾就可以被重新认领。与 {@link IssueBatchJob} 的 lockAtMostFor 一致——
     * 锁到期前不会有第二个执行者，到期后才可能是执行者已经不在了。
     */
    static final Duration RUNNING_LEASE = Duration.ofMinutes(30);

    private final CouponIssueBatchMapper batches;
    private final CouponTemplateMapper templates;
    private final PromotionCatalog catalog;
    private final CouponIssuer issuer;
    private final TransactionTemplate txNew;
    private final Clock clock;

    IssueBatchRunner(
            CouponIssueBatchMapper batches,
            CouponTemplateMapper templates,
            PromotionCatalog catalog,
            CouponIssuer issuer,
            PlatformTransactionManager tx,
            Clock clock) {
        this.batches = batches;
        this.templates = templates;
        this.catalog = catalog;
        this.issuer = issuer;
        this.txNew = new TransactionTemplate(tx);
        this.txNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.clock = clock;
    }

    /** 待执行的批次号（最早的若干个）：PENDING 的，以及 RUNNING 超过租期没有收尾的。 */
    List<String> pending(int limit) {
        LocalDateTime staleBefore = PromoSupport.ldt(clock.instant().minus(RUNNING_LEASE));
        return batches
                .selectList(new QueryWrapper<CouponIssueBatchRow>()
                        .select("batch_no")
                        .and(w -> w.eq("status", "PENDING")
                                .or(r -> r.eq("status", "RUNNING").lt("updated_at", staleBefore)))
                        .orderByAsc("created_at")
                        .last("LIMIT " + limit))
                .stream()
                .map(b -> b.batchNo)
                .toList();
    }

    /**
     * @param inline true 时在调用方事务内逐个发放（单张补发），否则每个买家独立事务
     */
    void run(String batchNo, boolean inline) {
        LocalDateTime now = PromoSupport.ldt(clock.instant());
        if (batches.start(batchNo, now, PromoSupport.ldt(clock.instant().minus(RUNNING_LEASE))) == 0) {
            return;
        }
        CouponIssueBatchRow b = batches.selectById(batchNo);
        CouponTemplateRow t = templates.selectById(b.templateId);
        if (t == null) {
            // 模板已被删除：批次无法执行，直接收尾，不留在 RUNNING
            batches.finish(batchNo, "DONE", 0, planned(b), "TEMPLATE_NOT_FOUND", PromoSupport.ldt(clock.instant()));
            return;
        }
        int issued = 0;
        int skipped = 0;
        int errors = 0;
        boolean exhausted = false;
        for (Long buyer : CouponDistributionAdmin.parseBuyers(b.buyerIds)) {
            if (exhausted) {
                skipped++;
                continue;
            }
            try {
                boolean ok =
                        inline ? issueOne(b, t, buyer) : Boolean.TRUE.equals(txNew.execute(s -> issueOne(b, t, buyer)));
                if (ok) {
                    issued++;
                } else {
                    skipped++;
                }
            } catch (DuplicateKeyException e) {
                skipped++;
            } catch (BizException e) {
                skipped++;
                exhausted = PromotionError.PROMO_TEMPLATE_EXHAUSTED.code().equals(e.code());
            } catch (RuntimeException e) {
                if (inline) {
                    // 在调用方事务内：照旧抛出，由调用方整体回滚
                    throw e;
                }
                // 独立事务里的意外失败（死锁、取连接超时等）只影响这一个买家：记数后继续，批次照常收尾并标出失败数
                errors++;
                skipped++;
                log.warn("发券批次 {} 有买家发放失败（{}），继续处理其余买家", batchNo, e.getClass().getSimpleName());
            }
        }
        if (!inline) {
            // 被重新认领的批次里，上一轮已发的买家本轮会记成 skipped；以券表为准
            int actual = batches.countIssued(batchNo);
            skipped = Math.max(0, issued + skipped - actual);
            issued = actual;
        }
        String reason = exhausted ? "TEMPLATE_EXHAUSTED" : errors > 0 ? "PARTIAL_ERROR:" + errors : null;
        batches.finish(batchNo, "DONE", issued, skipped, reason, PromoSupport.ldt(clock.instant()));
    }

    private static int planned(CouponIssueBatchRow b) {
        return b.planned == null ? 0 : b.planned;
    }

    void run(String batchNo) {
        run(batchNo, true);
    }

    private boolean issueOne(CouponIssueBatchRow b, CouponTemplateRow t, long buyer) {
        int limit = t.perUserLimit == null || t.perUserLimit <= 0 ? 1 : t.perUserLimit;
        if (catalog.heldByTemplate(buyer, List.of(t.id)).getOrDefault(t.id, 0L) >= limit) {
            return false;
        }
        issuer.issue(new CouponIssuer.Spec(
                t,
                buyer,
                CouponSource.ISSUE,
                null,
                b.batchNo,
                null,
                null,
                null,
                null,
                null,
                false,
                Boolean.TRUE.equals(b.notify)));
        return true;
    }
}
