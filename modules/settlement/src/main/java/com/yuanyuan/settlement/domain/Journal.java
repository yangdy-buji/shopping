package com.yuanyuan.settlement.domain;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.settlement.api.SettlementError;
import java.time.Instant;
import java.util.List;

/**
 * 记账凭证：构造时去掉 0 金额分录并校验借贷平衡（不平即程序缺陷，拒绝写入，SETTLE_LEDGER_UNBALANCED）。
 *
 * <p>{@code bizCode}：业务身份编码（平台 SPI 计划 A6，变更 platform-spi #45）。记账规则只算分录、不管身份，{@link #of} 一律为空串；
 * 由监听器按触发事件取值后用 {@link #withBizCode} 带上。与订单无关的凭证保持空串。只存储与传递，不参与任何记账判定。
 */
public record Journal(
        String bizType,
        String bizNo,
        String sourceEventId,
        Instant occurredAt,
        List<Posting> postings,
        String bizCode) {

    public Journal {
        bizCode = bizCode == null ? "" : bizCode;
    }

    /** 带上业务身份的副本（null 归一为空串）。 */
    public Journal withBizCode(String code) {
        return new Journal(bizType, bizNo, sourceEventId, occurredAt, postings, code);
    }

    public static Journal of(
            String bizType, String bizNo, String sourceEventId, Instant occurredAt, List<Posting> all) {
        List<Posting> ps = all.stream().filter(p -> !p.amount().isZero()).toList();
        if (ps.isEmpty()) {
            throw new BizException(
                    SettlementError.SETTLE_LEDGER_UNBALANCED,
                    MessageText.variant(SettlementError.SETTLE_LEDGER_UNBALANCED, "empty", sourceEventId));
        }
        Money zero = Money.zero(ps.getFirst().amount().currency());
        Money d = zero;
        Money c = zero;
        for (Posting p : ps) {
            if (Posting.DEBIT.equals(p.direction())) {
                d = d.plus(p.amount());
            } else {
                c = c.plus(p.amount());
            }
        }
        if (d.compareTo(c) != 0) {
            throw new BizException(
                    SettlementError.SETTLE_LEDGER_UNBALANCED,
                    MessageText.variant(
                            SettlementError.SETTLE_LEDGER_UNBALANCED,
                            "debitCredit",
                            sourceEventId,
                            d.toPlainString(),
                            c.toPlainString()));
        }
        return new Journal(bizType, bizNo, sourceEventId, occurredAt, ps, "");
    }
}
