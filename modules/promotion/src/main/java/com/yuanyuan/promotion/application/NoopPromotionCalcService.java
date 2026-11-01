package com.yuanyuan.promotion.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.promotion.api.PromotionCalcApi;
import com.yuanyuan.promotion.api.PromotionError;
import com.yuanyuan.promotion.domain.PromoCodeValidator;
import com.yuanyuan.promotion.infrastructure.PromotionOrderLockMapper;
import com.yuanyuan.promotion.infrastructure.PromotionOrderLockRow;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * 迭代 2 营销空实现（一期实施计划：计价流水线预留营销步骤，满减 / 券 / 包邮 / 优惠码真实规则随迭代 3）：
 * <ul>
 *   <li>quote：不命中任何活动，优惠为 0，券候选为空；输入了优惠码时经 {@link PromoCodeValidator} 桩返回无效</li>
 *   <li>lock：按父单号幂等登记占用（LOCKED）；父单已释放且墓碑未过期抛 PROMO_ORDER_ABORTED；expectedDiscount 不为 0 抛 PROMO_QUOTE_CHANGED</li>
 *   <li>markUsed / release：幂等；release 未锁定也写 RELEASED 与墓碑（7 天，读时判定）</li>
 *   <li>dropGift：无赠品，空操作；checkIdentityOnPay：一律允许</li>
 * </ul>
 */
@Service
public class NoopPromotionCalcService implements PromotionCalcApi {

    /** 空实现的活动版本摘要：固定值，SUBMIT 与快照比对时不会误报“活动变化”。 */
    static final String DIGEST = "noop-v1";

    /** 墓碑保留期（专题“废单与资源补偿”：保留 7 天）。 */
    static final Duration TOMBSTONE_TTL = Duration.ofDays(7);

    private final PromotionOrderLockMapper locks;
    private final PromoCodeValidator promoCodes;
    private final Clock clock;

    public NoopPromotionCalcService(PromotionOrderLockMapper locks, PromoCodeValidator promoCodes, Clock clock) {
        this.locks = locks;
        this.promoCodes = promoCodes;
        this.clock = clock;
    }

    @Override
    public QuoteResult quote(QuoteRequest request) {
        Currency currency = Currency.getInstance(request.currency() == null ? "USD" : request.currency());
        PromoCodeOutcome code = null;
        if (request.promoCode() != null && !request.promoCode().isBlank()) {
            code = promoCodes.validate(request.promoCode().trim(), request.buyerId());
        }
        return new QuoteResult(
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                request.selection(),
                List.of(),
                code,
                Money.zero(currency),
                "noop",
                DIGEST);
    }

    @Override
    public QuoteResult lock(LockCommand command) {
        QuoteResult result = quote(command.request());
        if (command.expectedDiscount() != null && command.expectedDiscount().compareTo(result.totalDiscount()) != 0) {
            throw new BizException(PromotionError.PROMO_QUOTE_CHANGED);
        }
        LocalDateTime now = now();
        String no = command.parentOrderNo();
        locks.insertLocked(
                no, command.request().buyerId(), result.totalDiscount().amount(), "USD", now);
        PromotionOrderLockRow row = locks.find(no);
        if ("RELEASED".equals(row.status)) {
            if (tombstoneActive(row, now)
                    || locks.relock(
                                    no,
                                    row.version,
                                    command.request().buyerId(),
                                    result.totalDiscount().amount(),
                                    now)
                            == 0) {
                throw new BizException(PromotionError.PROMO_ORDER_ABORTED);
            }
        }
        return result;
    }

    @Override
    public void dropGift(String parentOrderNo, String giftLineKey) {
        // 迭代 2 没有赠品
    }

    @Override
    public IdentityCheckResult checkIdentityOnPay(String parentOrderNo, String identityHash) {
        return new IdentityCheckResult(true, null, List.of());
    }

    @Override
    public void markUsed(String parentOrderNo) {
        locks.markUsed(parentOrderNo, now());
    }

    @Override
    public void release(String parentOrderNo) {
        LocalDateTime now = now();
        locks.release(parentOrderNo, now.plus(TOMBSTONE_TTL), now);
    }

    @Override
    public UsageStatusView getUsage(String parentOrderNo) {
        PromotionOrderLockRow row = locks.find(parentOrderNo);
        if (row == null) {
            return new UsageStatusView(parentOrderNo, "NONE", false);
        }
        return new UsageStatusView(parentOrderNo, row.status, tombstoneActive(row, now()));
    }

    private static boolean tombstoneActive(PromotionOrderLockRow row, LocalDateTime now) {
        return "RELEASED".equals(row.status) && row.tombstoneUntil != null && row.tombstoneUntil.isAfter(now);
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
