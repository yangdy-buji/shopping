package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.api.AftersaleError;
import com.yuanyuan.aftersale.api.AftersaleType;
import com.yuanyuan.aftersale.api.ItemApply;
import com.yuanyuan.aftersale.application.AftersaleFlow.LineSpec;
import com.yuanyuan.aftersale.application.AftersaleStore.Agg;
import com.yuanyuan.aftersale.application.OrderFactsService.OrderContext;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.ReasonDef;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.ItemRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.fulfillment.api.FulfillmentApi.FreezeCommand;
import com.yuanyuan.fulfillment.api.FulfillmentApi.QuoteRefundQuery;
import com.yuanyuan.fulfillment.api.FulfillmentApi.RefundAsk;
import com.yuanyuan.fulfillment.api.FulfillmentApi.RefundBlock;
import com.yuanyuan.fulfillment.api.FulfillmentApi.RefundQuoteView;
import com.yuanyuan.pricing.core.ItemType;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 虚拟商品售后分支（售后“虚拟商品只有仅退款”、专题“虚拟商品与租赁”“售后”；迭代 5 切片 5A，变更 iteration-5 #14–#18）：
 * <ul>
 *   <li>申请：只开放 REFUND_ONLY_SHIPPED（交付后）；金额由履约 quoteRefund 计算（服务券按次、凭证按份），服务券行数量记 0、凭证记份数
 *   <li>政策：可退（未查看的凭证、可退策略的服务券）且原因不需核实 → 政策内自动同意；已查看的凭证（原因 CODE_INVALID）或不可退的券 → 政策外待客服审核
 *   <li>冻结：自动同意前、或客服同意时（override）调 freezeForRefund，冻结结果与申请金额不一致即冲突回滚（期间被核销）
 *   <li>退款成功 revoke，售后关闭 / 退款失败转人工关闭 unfreeze（在 {@link RefundFlow#releaseAll} 统一调用，revoke 后为空操作）
 * </ul>
 */
@Component
class VirtualAftersale {

    /** 买家可选的虚拟商品原因（迁移 V202612223264 预置）；实物申请不展示这些原因。 */
    static final String UNUSED_VOUCHER = "UNUSED_VOUCHER";

    static final String CODE_NOT_NEEDED = "CODE_NOT_NEEDED";
    static final String CODE_INVALID = "CODE_INVALID";
    /** 系统原因：服务券过期自动退款。 */
    static final String VOUCHER_EXPIRED = "VOUCHER_EXPIRED";

    static final Set<String> VIRTUAL_REASONS = Set.of(UNUSED_VOUCHER, CODE_NOT_NEEDED, CODE_INVALID, VOUCHER_EXPIRED);

    private final FulfillmentApi fulfillment;

    VirtualAftersale(FulfillmentApi fulfillment) {
        this.fulfillment = fulfillment;
    }

    static boolean isVirtual(FulfillmentType t) {
        return t == FulfillmentType.VOUCHER || t == FulfillmentType.CREDENTIAL;
    }

    static boolean isVirtual(OrderContext ctx) {
        return isVirtual(ctx.order().fulfillmentType());
    }

    /** 该类型可选的原因（服务券：剩余次数不要了；凭证：未查看不要了、凭证无效）。 */
    static Set<String> reasonsFor(FulfillmentType t) {
        return t == FulfillmentType.VOUCHER ? Set.of(UNUSED_VOUCHER) : Set.of(CODE_NOT_NEEDED, CODE_INVALID);
    }

    RefundQuoteView quote(String orderNo, long itemId, RefundAsk ask) {
        return fulfillment.quoteRefund(new QuoteRefundQuery(orderNo, itemId, ask));
    }

    /** 申请判定结果：行（金额来自履约）与是否政策内。 */
    record Plan(List<LineSpec> lines, boolean policyIn) {}

    /**
     * 虚拟申请的行与政策判定。
     *
     * @param force 客服强制退款：忽略不可退 / 已查看（仍须有可退次数 / 份数）
     */
    Plan plan(OrderContext ctx, AftersaleType type, ReasonDef reason, List<ItemApply> items, boolean force) {
        if (type != AftersaleType.REFUND_ONLY_SHIPPED) {
            throw new BizException(
                    AftersaleError.AFTERSALE_NOT_ELIGIBLE,
                    MessageText.variant(AftersaleError.AFTERSALE_NOT_ELIGIBLE, "virtualRefundOnly"));
        }
        if (items == null || items.isEmpty()) {
            throw new BizException(
                    AftersaleError.AFTERSALE_QUANTITY_EXCEEDED,
                    MessageText.variant(AftersaleError.AFTERSALE_QUANTITY_EXCEEDED, "noItems"));
        }
        boolean in = !CODE_INVALID.equals(reason.code());
        List<LineSpec> lines = new ArrayList<>();
        for (ItemApply i : items) {
            var it = ctx.item(i.itemId());
            if (it.itemType() != ItemType.GOODS) {
                throw new BizException(
                        AftersaleError.AFTERSALE_NOT_ELIGIBLE,
                        MessageText.variant(AftersaleError.AFTERSALE_NOT_ELIGIBLE, "item", i.itemId()));
            }
            RefundQuoteView q = quote(ctx.order().orderNo(), i.itemId(), new RefundAsk(i.quantity(), i.uses()));
            if (q.amount() == null || !q.amount().isPositive()) {
                throw notAllowed(q.block() == null ? RefundBlock.NOTHING_LEFT : q.block());
            }
            if (!q.refundable()) {
                if (q.block() != RefundBlock.CREDENTIAL_VIEWED && q.block() != RefundBlock.NON_REFUNDABLE) {
                    throw notAllowed(q.block());
                }
                // 不可退的券 / 已查看的凭证：买家仍可申请，转客服核实（政策外）
                in = false;
            }
            Quantity qty = q.quantity() == null ? Quantity.ZERO : q.quantity();
            lines.add(new LineSpec(i.itemId(), qty, q.amount(), q.type() == FulfillmentType.VOUCHER ? q.uses() : null));
        }
        return new Plan(lines, in || force);
    }

    /**
     * 冻结售后单各行的权益（自动同意前，或客服同意时 override = true）。冻结金额须与申请金额一致，否则期间权益有变化（如被核销），
     * 抛 COMMON_CONFLICT 回滚，由买家重新申请。
     */
    void freeze(Agg a, boolean override) {
        for (ItemRow it : a.items) {
            Integer uses = null;
            Quantity qty = it.quantity == null || it.quantity.signum() == 0 ? null : new Quantity(it.quantity);
            RefundQuoteView q = fulfillment.freezeForRefund(new FreezeCommand(
                    a.o.aftersaleNo,
                    a.o.orderNo,
                    it.itemId,
                    FulfillmentType.VOUCHER == a.o.fulfillmentType
                            ? new RefundAsk(null, usesOf(it))
                            : new RefundAsk(qty, uses),
                    override));
            if (q.amount() == null || q.amount().compareTo(Money.of(it.applyAmount, SiteContext.currency())) != 0) {
                throw new BizException(
                        CommonError.COMMON_CONFLICT,
                        MessageText.variant(CommonError.COMMON_CONFLICT, "aftersale.virtualChanged"));
            }
        }
    }

    /** 服务券行申请时定下的次数（aftersale_item.virtual_uses）。 */
    private static Integer usesOf(ItemRow it) {
        return it.virtualUses;
    }

    static BizException notAllowed(RefundBlock block) {
        // 变体写全名：资源守护测试按字面量检查 key 是否存在
        String variant = block == null
                ? "virtual.NOTHING_LEFT"
                : switch (block) {
                    case NOT_VIRTUAL -> "virtual.NOT_VIRTUAL";
                    case NOT_ISSUED -> "virtual.NOT_ISSUED";
                    case NON_REFUNDABLE -> "virtual.NON_REFUNDABLE";
                    case CREDENTIAL_VIEWED -> "virtual.CREDENTIAL_VIEWED";
                    case NOTHING_LEFT -> "virtual.NOTHING_LEFT";
                };
        return new BizException(
                AftersaleError.AFTERSALE_NOT_ELIGIBLE,
                MessageText.variant(AftersaleError.AFTERSALE_NOT_ELIGIBLE, variant));
    }
}
