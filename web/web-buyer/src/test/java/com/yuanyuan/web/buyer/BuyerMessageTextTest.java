package com.yuanyuan.web.buyer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import com.yuanyuan.common.BizException;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.time.DayOfWeek;
import java.util.Arrays;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * 买家接口入参校验的提示文案（提示文案 I18N 第二阶段 Y 组，设计变更 iteration-4 #270）：迁移到资源 key 后，英文与迁移前代码中的字面量
 * 逐字一致，且异常带有 {@code CODE.variant} key（接口层按 Accept-Language 解析）。入参解析多为控制器的私有静态方法，这里经反射直接调用。
 */
class BuyerMessageTextTest {

    private static final String P = "com.yuanyuan.web.buyer.";

    @Test
    void tradeRequests() throws Exception {
        String t = P + "trade.TradeRequests";
        BizException e =
                expect(t, "id", "offerId is invalid.", "COMMON_INVALID_ARGUMENT.webBuyer.fieldInvalid", "x", "offerId");
        assertThat(e.messageArgs()).containsExactly("offerId");
        expect(t, "quantity", "Quantity is invalid.", "COMMON_INVALID_ARGUMENT.webBuyer.quantityIsInvalid", "x");
        expect(t, "money", "Currency is invalid.", null, newInstance(t + "$MoneyRequest", "1", "EUR"));
        expect(t, "money", "Amount is invalid.", null, newInstance(t + "$MoneyRequest", "x", "USD"));
        expect(t, "couponMode", "Coupon mode is invalid.", null, "NOPE");
        expect(
                P + "trade.OrderController",
                "id",
                "Id is invalid.",
                "COMMON_INVALID_ARGUMENT.webBuyer.idIsInvalid",
                "x");
        Object idem = newInstance(P + "trade.BuyerIdempotency", null, null);
        expectOn(
                idem,
                "run",
                "Idempotency-Key must be 8-64 characters of [A-Za-z0-9_-].",
                "COMMON_INVALID_ARGUMENT.webBuyer.idempotencyKeyFormat",
                "c",
                "e",
                "bad key!",
                null,
                Object.class,
                (Supplier<Object>) () -> null);
    }

    @Test
    void aftersaleCatalogAndCases() throws Exception {
        String a = P + "aftersale.AftersaleController";
        expect(a, "items", "Please choose at least one item.", null, (Object) null);
        expect(a, "parseId", "Id is invalid.", null, "x");
        BizException e = expect(a, "enumOf", "DayOfWeek is invalid.", null, DayOfWeek.class, "NOPE");
        assertThat(e.messageArgs()).containsExactly("DayOfWeek");
        String c = P + "catalog.CatalogController";
        expect(c, "sort", "unknown sort", "COMMON_INVALID_ARGUMENT.webBuyer.unknownSort", "nope");
        expect(c, "parseId", "invalid id", "COMMON_INVALID_ARGUMENT.webBuyer.invalidIdLower", "x");
        String k = P + "cs.CaseController";
        BizException r = expect(k, "requestId", "requestId is required (max 64).", null, null, null);
        assertThat(r.details()).containsEntry("field", "requestId");
        BizException s =
                expect(k, "status", "Unknown status.", "COMMON_INVALID_ARGUMENT.webBuyer.unknownStatus", "nope");
        assertThat(s.details()).containsEntry("field", "statuses");
    }

    @Test
    void cartInput() throws Exception {
        String c = P + "trade.CartController";
        Object cart = newInstance(
                c, new Object[Class.forName(c).getDeclaredConstructors()[0].getParameterCount()]);
        expectOn(
                cart,
                "add",
                "Choose an item.",
                "COMMON_INVALID_ARGUMENT.webBuyer.chooseAnItem",
                null,
                null,
                null,
                null);
        expectOn(
                cart,
                "purchaseLimits",
                "Too many items.",
                "COMMON_INVALID_ARGUMENT.webBuyer.tooManyItems",
                java.util.Collections.nCopies(51, "1"),
                null);
    }

    // ---------------------------------------------------------------- 反射

    static BizException expect(String cls, String method, String english, String key, Object... args) throws Exception {
        return expectOn(Class.forName(cls), method, english, key, args);
    }

    static BizException expectOn(Object target, String method, String english, String key, Object... args)
            throws Exception {
        Class<?> type = target instanceof Class<?> c ? c : target.getClass();
        Method m = Arrays.stream(type.getDeclaredMethods())
                .filter(x -> x.getName().equals(method) && x.getParameterCount() == args.length)
                .findFirst()
                .orElseThrow(() -> new AssertionError(type.getName() + "#" + method));
        m.setAccessible(true);
        try {
            m.invoke(target instanceof Class<?> ? null : target, args);
        } catch (InvocationTargetException ex) {
            assertThat(ex.getCause()).isInstanceOf(BizException.class);
            BizException e = (BizException) ex.getCause();
            assertThat(e.getMessage()).as(method).isEqualTo(english);
            assertThat(e.messageKey()).as(method).isNotNull().contains(".");
            if (key != null) {
                assertThat(e.messageKey()).isEqualTo(key);
            }
            return e;
        }
        return fail("%s#%s 应抛 BizException", type.getSimpleName(), method);
    }

    static Object newInstance(String cls, Object... args) throws Exception {
        Constructor<?> c = Arrays.stream(Class.forName(cls).getDeclaredConstructors())
                .filter(x -> x.getParameterCount() == args.length)
                .findFirst()
                .orElseThrow();
        c.setAccessible(true);
        return c.newInstance(args);
    }
}
