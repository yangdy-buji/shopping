package com.yuanyuan.trade.domain;

import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.trade.api.OrderActionCodes;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.Viewer;
import java.util.Map;
import java.util.Set;

/**
 * 迭代 2 的内置订单流程（交易流程定制未启用，变更 #82）：flow_code 固定、stage 与主状态同名；各阶段按查看方的默认动作白名单。
 * order_flow_type 按履约类型与配送方判定（PHYSICAL_PLATFORM / PHYSICAL_SELLER / VOUCHER / CREDENTIAL）。
 *
 * <p>与设计的关系：设计中每个子单绑定一份 XML 流程定义（flow_code + flow_version，下单时锁定），在主状态之下细分 stage 与动作
 * （专题 02-交易流程定制）。一期只有这一份内置流程，stage 直接等于主状态，动作白名单由 {@link #stageActions} 给出，
 * 再由 {@link DefaultOrderActionPolicy} 结合订单事实判定是否可用（白名单决定“有没有这个按钮”，策略决定“按钮能不能点”）。
 * 已完成 / 已关闭没有订单级动作：售后由售后模块按行判定，不经本白名单。
 */
public final class BuiltinFlow {

    public static final String FLOW_CODE = "BUILTIN_V1";
    public static final int FLOW_VERSION = 1;

    private BuiltinFlow() {}

    /** 子单的订单流程类型：实物按配送方区分（平台配送与商家配送的发货方式、完成截止规则不同），虚拟按履约类型；为空按平台配送实物兜底。 */
    public static String orderFlowType(FulfillmentType fulfillmentType, DeliveryBy deliveryBy) {
        if (fulfillmentType == FulfillmentType.PHYSICAL) {
            return deliveryBy == DeliveryBy.SELLER ? "PHYSICAL_SELLER" : "PHYSICAL_PLATFORM";
        }
        return fulfillmentType == null ? "PHYSICAL_PLATFORM" : fulfillmentType.name();
    }

    /** 含安装类服务行的平台配送实物：PHYSICAL_WITH_INSTALL（专题“交易流程定制”，商家配送一期不提供安装）。 */
    public static String orderFlowType(FulfillmentType fulfillmentType, DeliveryBy deliveryBy, boolean hasInstall) {
        if (hasInstall && fulfillmentType == FulfillmentType.PHYSICAL && deliveryBy != DeliveryBy.SELLER) {
            return "PHYSICAL_WITH_INSTALL";
        }
        return orderFlowType(fulfillmentType, deliveryBy);
    }

    public static String stageOf(OrderStatus status) {
        return status.name();
    }

    /**
     * 当前阶段的动作白名单（迭代 2：待支付可支付与取消，已发货可看物流；迭代 3：付款后取消、改地址与运营动作）。
     */
    /**
     * 实物子单：中国站已发货时买家多一个“确认收货”（§5.11 第 3 条，C4-1a，cn-#40）；美国站按主流做法没有确认收货，白名单不变。
     */
    private static Map<Viewer, Set<String>> physical(OrderStatus status, Map<Viewer, Set<String>> base) {
        if (status != OrderStatus.SHIPPED || !com.yuanyuan.common.site.SiteContext.chinaSite()) {
            return base;
        }
        Map<Viewer, Set<String>> out = new java.util.EnumMap<>(Viewer.class);
        out.putAll(base);
        Set<String> buyer = new java.util.LinkedHashSet<>(base.getOrDefault(Viewer.BUYER, Set.of()));
        buyer.add(OrderActionCodes.CONFIRM_RECEIPT);
        out.put(Viewer.BUYER, Set.copyOf(buyer));
        return out;
    }

    public static Map<Viewer, Set<String>> stageActions(OrderStatus status) {
        // 再次购买与收据（phase1-closeout A12，iteration-4 #335）：付款后各阶段可下载收据（是否已付由 hasReceipt 判定）；
        // 再次购买在付款后各阶段与已关闭时可用（待支付时买家应直接去支付）
        return switch (status) {
            case WAIT_PAY ->
                Map.of(
                        Viewer.BUYER, Set.of(OrderActionCodes.PAY, OrderActionCodes.CANCEL),
                        Viewer.OPS, Set.of(OrderActionCodes.FORCE_CLOSE));
            case WAIT_SHIP ->
                Map.of(
                        Viewer.BUYER,
                        Set.of(
                                OrderActionCodes.CANCEL_AFTER_PAY,
                                OrderActionCodes.MODIFY_ADDRESS,
                                OrderActionCodes.REBUY,
                                OrderActionCodes.DOWNLOAD_RECEIPT),
                        Viewer.OPS,
                        Set.of(OrderActionCodes.CANCEL_BY_OPS, OrderActionCodes.MODIFY_ADDRESS));
            case SHIPPED ->
                Map.of(
                        Viewer.BUYER,
                        Set.of(
                                OrderActionCodes.VIEW_LOGISTICS,
                                OrderActionCodes.REBUY,
                                OrderActionCodes.DOWNLOAD_RECEIPT),
                        Viewer.OPS,
                        Set.of(OrderActionCodes.COMPLETE_BY_OPS, OrderActionCodes.POSTPONE_COMPLETION));
            // 删除订单（iteration-5 #1057）只在终态出现；售后或拒付处理中由策略判定不可用
            case COMPLETED, CLOSED ->
                Map.of(
                        Viewer.BUYER,
                        Set.of(OrderActionCodes.REBUY, OrderActionCodes.DOWNLOAD_RECEIPT, OrderActionCodes.DELETE));
        };
    }

    /**
     * 按履约类型的动作白名单（迭代 5 切片 5A，变更 iteration-5 #19）：服务券与数字凭证没有物流与收货地址——待发货不改地址，
     * 已交付 / 已完成用 VIEW_CODE（查看券 / 凭证）代替 VIEW_LOGISTICS。实物同 {@link #stageActions(OrderStatus)}。
     */
    public static Map<Viewer, Set<String>> stageActions(OrderStatus status, FulfillmentType fulfillmentType) {
        Map<Viewer, Set<String>> base = stageActions(status);
        if (fulfillmentType == null || fulfillmentType == FulfillmentType.PHYSICAL) {
            return physical(status, base);
        }
        Map<Viewer, Set<String>> out = new java.util.EnumMap<>(Viewer.class);
        for (Map.Entry<Viewer, Set<String>> e : base.entrySet()) {
            Set<String> actions = new java.util.LinkedHashSet<>(e.getValue());
            actions.remove(OrderActionCodes.MODIFY_ADDRESS);
            if (actions.remove(OrderActionCodes.VIEW_LOGISTICS)) {
                actions.add(OrderActionCodes.VIEW_CODE);
            }
            if (e.getKey() == Viewer.BUYER && status == OrderStatus.COMPLETED) {
                actions.add(OrderActionCodes.VIEW_CODE);
            }
            out.put(e.getKey(), Set.copyOf(actions));
        }
        return out;
    }

    /** 门店自提的动作白名单（cn-#144）：同实物，去掉改地址、查看物流与确认收货（交货由门店记录）。 */
    public static Map<Viewer, Set<String>> pickupActions(OrderStatus status) {
        Map<Viewer, Set<String>> out = new java.util.EnumMap<>(Viewer.class);
        stageActions(status).forEach((viewer, codes) -> {
            Set<String> actions = new java.util.LinkedHashSet<>(codes);
            actions.remove(OrderActionCodes.MODIFY_ADDRESS);
            actions.remove(OrderActionCodes.VIEW_LOGISTICS);
            out.put(viewer, Set.copyOf(actions));
        });
        return out;
    }

    /** 同城即时配送的动作白名单（cn-#170）：同实物，去掉改地址——配送费按距离算，门店也可能已经叫了骑手。 */
    public static Map<Viewer, Set<String>> instantActions(OrderStatus status) {
        Map<Viewer, Set<String>> out = new java.util.EnumMap<>(Viewer.class);
        stageActions(status, FulfillmentType.PHYSICAL).forEach((viewer, codes) -> {
            Set<String> actions = new java.util.LinkedHashSet<>(codes);
            actions.remove(OrderActionCodes.MODIFY_ADDRESS);
            out.put(viewer, Set.copyOf(actions));
        });
        return out;
    }

    /** 门店自提的买家文案；备货中还是待取货由履约给出，这里不细分。 */
    public static String pickupStatusText(OrderStatus status) {
        boolean zh = SiteContext.chinaSite();
        return switch (status) {
            case WAIT_SHIP -> zh ? "待自提" : "Store pickup";
            case SHIPPED -> zh ? "已取货" : "Picked up";
            default -> buyerStatusText(status);
        };
    }

    /** 逾期未取、门店已结案（不退款，cn-#149）。 */
    public static String pickupUncollectedText() {
        return SiteContext.chinaSite() ? "逾期未取，已结案" : "Not picked up";
    }

    /** 虚拟子单的买家文案：服务券已交付为 Ready to use、凭证为 Code issued，完成为 Completed（不显示 Shipped / Delivered）。 */
    public static String buyerStatusText(OrderStatus status, FulfillmentType fulfillmentType) {
        if (fulfillmentType == null || fulfillmentType == FulfillmentType.PHYSICAL) {
            return buyerStatusText(status);
        }
        boolean zh = SiteContext.chinaSite();
        return switch (status) {
            case SHIPPED ->
                fulfillmentType == FulfillmentType.VOUCHER
                        ? (zh ? "待使用" : "Ready to use")
                        : (zh ? "已发码" : "Code issued");
            case COMPLETED -> zh ? "已完成" : "Completed";
            default -> buyerStatusText(status);
        };
    }

    /**
     * 买家视角的阶段文案（买家端全局规范：Payment pending / Ordered / Shipped / Delivered / Canceled）。
     * 中国站给中文（小程序审计 S2，cn-#58；站点语言部署固定，与站内信 cn-#57 同一口径）。
     */
    public static String buyerStatusText(OrderStatus status) {
        boolean zh = SiteContext.chinaSite();
        return switch (status) {
            case WAIT_PAY -> zh ? "待付款" : "Payment pending";
            case WAIT_SHIP -> zh ? "待发货" : "Ordered";
            case SHIPPED -> zh ? "已发货" : "Shipped";
            case COMPLETED -> zh ? "已完成" : "Delivered";
            case CLOSED -> zh ? "已取消" : "Canceled";
        };
    }

    /** 已签收未完成（SHIPPED 且有签收时间）的买家文案。 */
    public static String buyerDeliveredText() {
        return SiteContext.chinaSite() ? "已签收" : "Delivered";
    }

    /** 管理后台文案。 */
    public static String opsStatusText(OrderStatus status) {
        return switch (status) {
            case WAIT_PAY -> "待支付";
            case WAIT_SHIP -> "待发货";
            case SHIPPED -> "已发货";
            case COMPLETED -> "已完成";
            case CLOSED -> "已关闭";
        };
    }

    /** 交易流程查看（管理后台 #23，变更 iteration-5 #252）：阶段迁移（与各服务的条件更新一致）。 */
    public static java.util.List<OrderStatus> nextStages(OrderStatus status) {
        return switch (status) {
            case WAIT_PAY -> java.util.List.of(OrderStatus.WAIT_SHIP, OrderStatus.CLOSED);
            case WAIT_SHIP -> java.util.List.of(OrderStatus.SHIPPED, OrderStatus.CLOSED);
            case SHIPPED -> java.util.List.of(OrderStatus.COMPLETED, OrderStatus.CLOSED);
            case COMPLETED, CLOSED -> java.util.List.of();
        };
    }

    /** 阶段超时：做什么 + sys_config 键。 */
    public record StageTimeout(String action, String configKey, String defaultValue) {}

    public static java.util.List<StageTimeout> timeouts(OrderStatus status, FulfillmentType fulfillmentType) {
        return switch (status) {
            case WAIT_PAY ->
                java.util.List.of(
                        new StageTimeout("超时关单（付款时限）", "trade.pay-timeout", "PT15M"),
                        new StageTimeout("超时关单（库存紧张时的付款时限）", "trade.pay-timeout-low-stock", "PT5M"),
                        new StageTimeout("关单宽限", "trade.pay-timeout-grace", "PT1M"));
            case SHIPPED ->
                fulfillmentType == FulfillmentType.PHYSICAL
                        ? java.util.List.of(
                                new StageTimeout("全部签收后自动完成", "trade.auto-complete.after-delivered", "P7D"),
                                new StageTimeout("无签收：承诺送达上限 + 缓冲后自动完成", "trade.auto-complete.promise-buffer", "P7D"),
                                new StageTimeout("无承诺：发货后自动完成", "trade.auto-complete.no-promise", "P10D"),
                                new StageTimeout("暂停解除后至少再等待", "trade.auto-complete.after-resume", "P3D"))
                        : java.util.List.of();
            default -> java.util.List.of();
        };
    }
}
