package com.yuanyuan.fulfillment.api;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;
import java.util.stream.Collectors;

/** 发货单状态（设计在 fulfillment.domain，api 视图引用故放 api）。PENDING_SELLER_SHIP 为商家配送待发货；PENDING_PROVIDER_PICKUP 为送装一体待服务方到仓提货（不打单、不参与自动打单与 FTC 延迟通知，变更 iteration-5 #124）；
 * PENDING_PICKUP_PREP（备货中）、READY_FOR_PICKUP（待取货）为门店自提，交货即 DELIVERED（不打单，变更 cn-#144）；
 * PENDING_INSTANT_PREP（备货中）、READY_FOR_RIDER（已备好、等骑手取货）为同城即时配送，骑手取走即 SHIPPED（不打单，变更 cn-#170）。 */
public enum DeliveryStatus {
    PENDING_LABEL,
    PENDING_SELLER_SHIP,
    PENDING_PROVIDER_PICKUP,
    PENDING_PICKUP_PREP,
    READY_FOR_PICKUP,
    PENDING_INSTANT_PREP,
    READY_FOR_RIDER,
    LABELED,
    PARTIALLY_SHIPPED,
    SHIPPED,
    DELIVERED,
    INTERCEPTED,
    CANCELLED;

    /**
     * 未出库（已占库存 committed、尚未出库扣减）的发货单状态：可拦截、可暂停（履约内部 INTERCEPTABLE 即此集合）；库存对账按它统计未发数量
     * （UAT E18，变更 iteration-5 #722）。其余状态都已结束出库流程，二者构成全部状态的分区（DeliveryStatusPartitionTest 守护）。
     * 注意与履约内部的 UNSHIPPED 不同：后者不含送装一体待提货、门店自提与即时配送，只用于 FTC 延迟与超期扫描。
     */
    public static final Set<DeliveryStatus> AWAITING_OUTBOUND = Collections.unmodifiableSet(EnumSet.of(
            PENDING_LABEL,
            PENDING_SELLER_SHIP,
            PENDING_PROVIDER_PICKUP,
            PENDING_PICKUP_PREP,
            READY_FOR_PICKUP,
            PENDING_INSTANT_PREP,
            READY_FOR_RIDER,
            LABELED,
            PARTIALLY_SHIPPED));

    private static final Set<String> AWAITING_OUTBOUND_NAMES =
            AWAITING_OUTBOUND.stream().map(Enum::name).collect(Collectors.toUnmodifiableSet());

    /** {@link #AWAITING_OUTBOUND} 的枚举名（库里按名字存取，供 SQL 绑定参数）。 */
    public static Set<String> awaitingOutboundNames() {
        return AWAITING_OUTBOUND_NAMES;
    }
}
