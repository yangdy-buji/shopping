package com.yuanyuan.plugin.supplycj;

import com.yuanyuan.spi.supply.SupplierOrderStatus;
import java.util.Locale;
import java.util.Set;

/**
 * CJ 订单状态 → 标准状态（供应链页「状态映射」，纯函数）。CJ 的 {@code orderStatus}：CREATED、IN_CART、UNPAID、UNSHIPPED（子状态 PENDING /
 * PROCESSING，也可能直接给 PENDING / PROCESSING）、SHIPPED、DELIVERED、CANCELLED、CLOSED（以及 OTHER）。原始状态放 {@code rawStatus}。
 */
final class CjStatusMapping {

    /** 已付款的状态（付款后续传给受理、付款幂等直接返回已付）。 */
    static final Set<String> PAID = Set.of("UNSHIPPED", "PENDING", "PROCESSING", "SHIPPED", "DELIVERED");

    private CjStatusMapping() {}

    /**
     * @param partiallyShipped 拆单中只有部分子单已发货（SHIPPED 时给 PARTIALLY_SHIPPED）
     */
    static SupplierOrderStatus map(String orderStatus, String subStatus, boolean partiallyShipped) {
        String s = norm(orderStatus);
        String sub = norm(subStatus);
        return switch (s) {
            case "CREATED", "IN_CART" -> SupplierOrderStatus.SUBMITTING;
            case "UNPAID" -> SupplierOrderStatus.AWAITING_PAYMENT;
            case "UNSHIPPED" ->
                "PROCESSING".equals(sub) ? SupplierOrderStatus.IN_FULFILLMENT : SupplierOrderStatus.ACCEPTED;
            case "PENDING" -> SupplierOrderStatus.ACCEPTED;
            case "PROCESSING" -> SupplierOrderStatus.IN_FULFILLMENT;
            case "SHIPPED" -> partiallyShipped ? SupplierOrderStatus.PARTIALLY_SHIPPED : SupplierOrderStatus.SHIPPED;
            case "DELIVERED" -> SupplierOrderStatus.DELIVERED;
            case "CANCELLED", "CLOSED" -> SupplierOrderStatus.CANCELLED;
            // OTHER 与没见过的状态：当作已受理（核心对受理后的单不因它迁移），原始状态留在 rawStatus 里排查
            default -> SupplierOrderStatus.ACCEPTED;
        };
    }

    static boolean paid(String orderStatus) {
        return PAID.contains(norm(orderStatus));
    }

    static boolean cancelled(String orderStatus) {
        String s = norm(orderStatus);
        return "CANCELLED".equals(s) || "CLOSED".equals(s);
    }

    /**
     * 原始状态：{@code 状态[:子状态]}；付款后出现的取消带 {@code ;afterPay=true}（核心开 SUPPLIER_CANCELLED 工单核对退款，#342）。
     */
    static String raw(String orderStatus, String subStatus, boolean paidBefore) {
        String s = norm(orderStatus);
        StringBuilder b = new StringBuilder(s.isEmpty() ? "UNKNOWN" : s);
        if (!norm(subStatus).isEmpty()) {
            b.append(':').append(norm(subStatus));
        }
        if (paidBefore && cancelled(s)) {
            b.append(";afterPay=true");
        }
        return b.toString();
    }

    private static String norm(String s) {
        return s == null ? "" : s.trim().toUpperCase(Locale.ROOT);
    }
}
