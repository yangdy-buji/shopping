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
import java.util.List;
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

    /** 待执行的批次号（最早的若干个）。 */
    List<String> pending(int limit) {
        return batches
                .selectList(new QueryWrapper<CouponIssueBatchRow>()
                        .select("batch_no")
                        .eq("status", "PENDING")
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
        if (batches.start(batchNo, PromoSupport.ldt(clock.instant())) == 0) {
            return;
        }
        CouponIssueBatchRow b = batches.selectById(batchNo);
        CouponTemplateRow t = templates.selectById(b.templateId);
        int issued = 0;
        int skipped = 0;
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
            }
        }
        batches.finish(
                batchNo,
                "DONE",
                issued,
                skipped,
                exhausted ? "TEMPLATE_EXHAUSTED" : null,
                PromoSupport.ldt(clock.instant()));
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
