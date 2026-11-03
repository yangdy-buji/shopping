package com.yuanyuan;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.fulfillment.api.FulfillmentApi.InterceptCommand;
import com.yuanyuan.fulfillment.api.FulfillmentApi.InterceptLineResult;
import com.yuanyuan.fulfillment.api.FulfillmentApi.InterceptResultView;
import com.yuanyuan.fulfillment.api.FulfillmentApi.PackageView;
import com.yuanyuan.fulfillment.api.FulfillmentApi.ReshipCommand;
import com.yuanyuan.fulfillment.api.FulfillmentApi.ReshipView;
import com.yuanyuan.fulfillment.api.FulfillmentApi.ReturnLabelView;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.inventory.api.StockApi.AllocationView;
import com.yuanyuan.inventory.api.StockShortageException;
import com.yuanyuan.payment.api.PayOrderStatus;
import com.yuanyuan.payment.api.PaymentApi;
import com.yuanyuan.payment.api.PaymentError;
import com.yuanyuan.payment.api.RefundBizType;
import com.yuanyuan.payment.api.RefundMethod;
import com.yuanyuan.payment.api.RefundStatus;
import com.yuanyuan.promotion.api.PromotionCalcApi;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * 售后集成测试的可控替身（只在售后自己的测试上下文以 @Primary 注册，不影响其他测试）：
 * 履约（拦截、暂停、退货面单、补发、包裹）、营销（退赠判定）、库存（分配、回补、补发扣减）、支付（退款、重试、支付单可退）。
 * 其余方法：有真实实现时委托给它（delegate 非空），否则抛 UnsupportedOperationException。
 */
final class AftersaleTestDoubles {

    private AftersaleTestDoubles() {}

    /** 调用记录：方法名 + 参数。 */
    record Call(String method, Object[] args) {}

    @SuppressWarnings("unchecked")
    static <T> T proxy(
            Class<T> type, Supplier<Object> delegate, Map<String, InvocationHandler> handlers, List<Call> calls) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (p, m, args) -> {
            if (m.getDeclaringClass() == Object.class) {
                return switch (m.getName()) {
                    case "toString" -> "AftersaleTestDouble(" + type.getSimpleName() + ")";
                    case "hashCode" -> System.identityHashCode(p);
                    case "equals" -> p == args[0];
                    default -> null;
                };
            }
            InvocationHandler h = handlers.get(m.getName());
            if (h != null) {
                calls.add(new Call(m.getName(), args));
                return h.invoke(p, m, args);
            }
            Object target = delegate == null ? null : delegate.get();
            if (target != null) {
                try {
                    return m.invoke(target, args);
                } catch (InvocationTargetException e) {
                    throw e.getCause();
                }
            }
            throw new UnsupportedOperationException(type.getSimpleName() + "." + m.getName());
        });
    }

    /** 延迟取真实实现（排除替身代理本身）。 */
    static Supplier<Object> real(ApplicationContext ctx, Class<?> type) {
        return () -> ctx.getBeansOfType(type).values().stream()
                .filter(b -> !Proxy.isProxyClass(b.getClass()))
                .findFirst()
                .orElse(null);
    }

    // ---------------------------------------------------------------- 履约

    static final class Fulfillment {
        final List<Call> calls = new CopyOnWriteArrayList<>();
        /** 拦截失败的订单行；pendingIntercept 为 true 时拦截等事件（3PL）。 */
        final Set<Long> interceptFail = ConcurrentHashMap.newKeySet();

        volatile boolean pendingIntercept;
        volatile List<PackageView> packages = List.of();
        volatile Money labelFee = Money.usd("6.50");
        /** 拦截被调用时回调（参数为售后单号），用于断言此刻还没有退款。 */
        volatile java.util.function.Consumer<String> onIntercept = no -> {};
        /** 买退货面单时回调（参数为售后单号），用于在购买期间并发改动售后单。 */
        volatile java.util.function.Consumer<String> onCreateLabel = no -> {};

        FulfillmentApi create(Supplier<Object> delegate) {
            Map<String, InvocationHandler> h = new ConcurrentHashMap<>();
            h.put("holdDelivery", (p, m, a) -> null);
            h.put("releaseDelivery", (p, m, a) -> null);
            h.put("interceptDelivery", (p, m, a) -> {
                InterceptCommand cmd = (InterceptCommand) a[0];
                onIntercept.accept(cmd.aftersaleNo());
                List<InterceptLineResult> lines = new ArrayList<>();
                for (FulfillmentApi.InterceptLine l : cmd.lines()) {
                    boolean ok = !interceptFail.contains(l.itemId());
                    lines.add(new InterceptLineResult(
                            l.itemId(), l.quantity(), ok ? l.quantity() : Quantity.ZERO, ok, ok ? null : "OUTBOUND"));
                }
                return new InterceptResultView(pendingIntercept, lines, List.of());
            });
            h.put("createReturnLabel", (p, m, a) -> {
                FulfillmentApi.CreateReturnLabelCommand cmd = (FulfillmentApi.CreateReturnLabelCommand) a[0];
                onCreateLabel.accept(cmd.aftersaleNo());
                return new ReturnLabelView(
                        "PKR" + cmd.aftersaleNo(),
                        "USPS",
                        "9400" + Math.abs(cmd.aftersaleNo().hashCode()),
                        "https://labels.example.test/" + cmd.aftersaleNo() + ".pdf",
                        "https://labels.example.test/" + cmd.aftersaleNo() + ".png",
                        labelFee,
                        Instant.now().plusSeconds(30L * 86400));
            });
            h.put("voidReturnLabel", (p, m, a) -> null);
            h.put("trackReturn", (p, m, a) -> null);
            h.put("createReshipDelivery", (p, m, a) -> {
                ReshipCommand cmd = (ReshipCommand) a[0];
                return new ReshipView(cmd.aftersaleNo(), List.of("DLR" + cmd.aftersaleNo()));
            });
            h.put("listPackages", (p, m, a) -> packages);
            return proxy(FulfillmentApi.class, delegate, h, calls);
        }

        long count(String method) {
            return calls.stream().filter(c -> c.method().equals(method)).count();
        }
    }

    // ---------------------------------------------------------------- 营销

    static final class Promotion {
        final List<Call> calls = new CopyOnWriteArrayList<>();
        volatile List<PromotionCalcApi.GiftReturnItem> giftReturn = List.of();

        PromotionCalcApi create(Supplier<Object> delegate) {
            Map<String, InvocationHandler> h = new ConcurrentHashMap<>();
            h.put("checkGiftReturn", (p, m, a) -> new PromotionCalcApi.GiftReturnRequirement(giftReturn));
            return proxy(PromotionCalcApi.class, delegate, h, calls);
        }
    }

    // ---------------------------------------------------------------- 库存

    static final class Stock {
        final List<Call> calls = new CopyOnWriteArrayList<>();
        final List<StockApi.RestoreCommand> restored = new CopyOnWriteArrayList<>();
        volatile boolean shortage;
        final JdbcClient jdbc;

        Stock(JdbcClient jdbc) {
            this.jdbc = jdbc;
        }

        StockApi create(Supplier<Object> delegate) {
            Map<String, InvocationHandler> h = new ConcurrentHashMap<>();
            h.put("getAllocations", (p, m, a) -> allocations((String) a[0], 77L));
            h.put("restore", (p, m, a) -> {
                restored.add((StockApi.RestoreCommand) a[0]);
                return null;
            });
            h.put("deductForReship", (p, m, a) -> {
                StockApi.ReshipDeductCommand cmd = (StockApi.ReshipDeductCommand) a[0];
                if (shortage) {
                    throw new StockShortageException(cmd.lines().stream()
                            .map(l -> new StockApi.ShortageLine(
                                    l.itemId(), "GOODS", l.offerId(), l.quantity(), BigDecimal.ZERO))
                            .toList());
                }
                return cmd.lines().stream()
                        .map(l -> new AllocationView(
                                cmd.orderNo(),
                                l.itemId(),
                                "GOODS",
                                l.offerId(),
                                l.quantity(),
                                warehouse(78L),
                                "DEDUCTED"))
                        .toList();
            });
            return proxy(StockApi.class, delegate, h, calls);
        }

        List<AllocationView> allocations(String orderNo, long warehouseId) {
            List<AllocationView> out = new ArrayList<>();
            for (Map<String, Object> r : jdbc.sql(
                            "SELECT item_id, item_type, offer_id, quantity FROM order_item WHERE order_no = ?")
                    .param(orderNo)
                    .query()
                    .listOfRows()) {
                out.add(new AllocationView(
                        orderNo,
                        ((Number) r.get("item_id")).longValue(),
                        (String) r.get("item_type"),
                        ((Number) r.get("offer_id")).longValue(),
                        new Quantity((BigDecimal) r.get("quantity")),
                        warehouse(warehouseId),
                        "DEDUCTED"));
            }
            return out;
        }

        static StockApi.WarehouseBrief warehouse(long id) {
            return new StockApi.WarehouseBrief(
                    id, "WH" + id, "08817", "NJ", "America/New_York", LocalTime.of(14, 0), 1);
        }
    }

    // ---------------------------------------------------------------- 支付

    static final class Payment {
        final List<Call> calls = new CopyOnWriteArrayList<>();
        final Map<String, Money> refunds = new ConcurrentHashMap<>();
        volatile boolean rejectNext;
        volatile boolean holdNext;
        /** 下一次 retryRefund 被支付拒绝（退款暂停）。 */
        volatile boolean rejectRetryNext;
        /** 下一次 retryRefund 模拟进程在售后占位后、调支付前退出（抛 Error，售后侧不走恢复分支）。 */
        volatile boolean crashRetryNext;
        /** 支付侧退款单状态（queryRefund 返回；未登记的按处理中、第 1 次尝试）。 */
        final Map<String, PaymentApi.RefundView> refundStates = new ConcurrentHashMap<>();

        volatile Money paid = Money.usd("100000.00");

        PaymentApi create(Supplier<Object> delegate) {
            Map<String, InvocationHandler> h = new ConcurrentHashMap<>();
            h.put("refund", (p, m, a) -> {
                PaymentApi.RefundRequestCommand cmd = (PaymentApi.RefundRequestCommand) a[0];
                if (holdNext) {
                    holdNext = false;
                    throw new BizException(PaymentError.PAY_REFUND_ON_HOLD);
                }
                if (rejectNext) {
                    rejectNext = false;
                    throw new BizException(PaymentError.PAY_REFUND_EXCEEDED);
                }
                refunds.put(cmd.bizNo(), cmd.amount());
                return view(cmd.bizNo(), cmd.amount(), RefundStatus.PROCESSING);
            });
            h.put("retryRefund", (p, m, a) -> {
                if (crashRetryNext) {
                    crashRetryNext = false;
                    throw new Error("simulated process exit before calling payment");
                }
                if (rejectRetryNext) {
                    rejectRetryNext = false;
                    throw new BizException(PaymentError.PAY_REFUND_ON_HOLD);
                }
                String refundNo = (String) a[0];
                PaymentApi.RefundView cur = refundStates.get(refundNo);
                if (cur == null) {
                    return view("retry", Money.zero(), RefundStatus.PROCESSING);
                }
                if (cur.status() != RefundStatus.FAILED) {
                    return cur; // 处理中或已成功：幂等
                }
                PaymentApi.RefundView reopened = new PaymentApi.RefundView(
                        cur.refundNo(),
                        cur.bizType(),
                        cur.bizNo(),
                        cur.txnNo(),
                        cur.amount(),
                        cur.method(),
                        RefundStatus.PROCESSING,
                        cur.attemptCount() + 1,
                        null);
                refundStates.put(refundNo, reopened);
                return reopened;
            });
            h.put("queryRefund", (p, m, a) -> {
                String refundNo = (String) a[0];
                PaymentApi.RefundView cur = refundStates.get(refundNo);
                return cur != null
                        ? cur
                        : new PaymentApi.RefundView(
                                refundNo,
                                RefundBizType.AFTERSALE,
                                refundNo.startsWith("RF") ? refundNo.substring(2) : refundNo,
                                "TXN",
                                Money.zero(),
                                RefundMethod.ONLINE,
                                RefundStatus.PROCESSING,
                                1,
                                null);
            });
            h.put(
                    "queryByParentOrder",
                    (p, m, a) -> new PaymentApi.PayOrderView(
                            "PAY-" + a[0],
                            (String) a[0],
                            PayOrderStatus.PAID,
                            paid,
                            paid,
                            Money.zero(),
                            null,
                            null,
                            null,
                            List.of()));
            return proxy(PaymentApi.class, delegate, h, calls);
        }

        static PaymentApi.RefundView view(String bizNo, Money amount, RefundStatus status) {
            return new PaymentApi.RefundView(
                    "RF" + bizNo, RefundBizType.AFTERSALE, bizNo, "TXN", amount, RefundMethod.ONLINE, status, 1, null);
        }
    }
}
