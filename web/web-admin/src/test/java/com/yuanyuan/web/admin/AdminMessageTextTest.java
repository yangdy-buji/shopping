package com.yuanyuan.web.admin;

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
 * 管理后台入参校验的提示文案（提示文案 I18N 第二阶段 Y 组，设计变更 iteration-4 #270）：迁移到资源 key 后，英文与迁移前代码中的字面量
 * 逐字一致，且异常带有 {@code CODE.variant} key（接口层按 Accept-Language 解析）。入参解析多为控制器的私有静态方法，这里经反射直接调用。
 */
class AdminMessageTextTest {

    private static final String P = "com.yuanyuan.web.admin.";

    @Test
    void orderAndLimitParsing() throws Exception {
        String c = P + "trade.OrderAdminController";
        expect(
                c,
                "receiverOf",
                "Address is incomplete.",
                "COMMON_INVALID_ARGUMENT.webAdmin.addressIsIncomplete",
                (Object) null);
        expect(c, "status", "Status is invalid.", "COMMON_INVALID_ARGUMENT.webAdmin.statusIsInvalid", "NOPE");
        expect(c, "limitScope", "Scope is invalid.", "COMMON_INVALID_ARGUMENT.webAdmin.scopeIsInvalid", "NOPE");
        expect(c, "quantity", "Quantity is invalid.", "COMMON_INVALID_ARGUMENT.webAdmin.quantityIsInvalid", "x");
        expect(c, "id", "Id is invalid.", "COMMON_INVALID_ARGUMENT.webAdmin.idIsInvalid", "x");
        Object idem = newInstance(P + "trade.AdminIdempotency", null, null);
        expectOn(
                idem,
                "run",
                "Idempotency-Key must be 8-64 characters of [A-Za-z0-9_-].",
                "COMMON_INVALID_ARGUMENT.webAdmin.idempotencyKeyFormat",
                "c",
                "e",
                "bad key!",
                null,
                Object.class,
                (Supplier<Object>) () -> null);
    }

    @Test
    void fulfillmentParsing() throws Exception {
        String t = P + "fulfillment.FreightTemplateAdminController";
        expect(t, "deliveryBy", "deliveryBy must be PLATFORM or SELLER.", null, "NOPE");
        expect(
                t,
                "parse",
                "Invalid amount.",
                "FUL_FREIGHT_TEMPLATE_INVALID.invalidAmount",
                newInstance(t + "$FreightMoney", "1.234", "USD"));
        expect(t, "decimal", "Invalid number.", "FUL_FREIGHT_TEMPLATE_INVALID.invalidNumber", "x");
        expect(t, "id", "Invalid id.", "COMMON_INVALID_ARGUMENT.webAdmin.invalidId", "0");
        String s = P + "fulfillment.ShippingCenterAdminController";
        expect(s, "line", "Invalid item or quantity.", null, (Object) null);
        expect(s, "decimal", "Invalid weight.", null, "-1");
        expect(P + "fulfillment.ShippingSettingAdminController", "decimal", "Invalid number.", null, "x");
    }

    @Test
    void inventoryListingPaymentAndPriceParsing() throws Exception {
        String i = P + "inventory.InventoryAdminController";
        expect(i, "id", "Invalid id.", null, "x");
        expect(i, "id", "Invalid id.", null, "99999999999999999999".substring(0, 19));
        expect(i, "decimal", "Invalid number.", null, "x");
        expect(P + "listing.ListingSubmissionAdminController", "parse", "categoryId must be a number.", null, "x");
        expect(P + "payment.DisputeAdminController", "parseId", "Invalid assigneeId.", null, "x");
        String r = P + "payment.RefundExceptionAdminController";
        expect(r, "parseId", "Invalid id.", null, "x");
        expect(r, "parseAction", "Unknown action.", "COMMON_INVALID_ARGUMENT.webAdmin.unknownAction", "NOPE");
        expect(P + "price.PriceAdminDtos", "requestId", "requestId is required (max 64 characters).", null, (Object)
                null);
        expect(P + "cms.HomeConfigAdminController", "version", "version is required", null, (Object) null);
    }

    @Test
    void csParsingKeepsFieldDetails() throws Exception {
        String d = P + "cs.CsAdminDtos";
        expect(d, "money", "amount is required.", "COMMON_INVALID_ARGUMENT.webAdmin.fieldRequired", null, "amount");
        expect(
                d,
                "money",
                "Amount must be a USD value with at most 2 decimals.",
                null,
                newInstance(d + "$CsMoney", "1.234", "USD"),
                "amount");
        expect(d, "id", "caseNo must be a positive id.", null, "-3", "caseNo");
        BizException e = expect(
                d,
                "enumOf",
                "Unknown type.",
                "COMMON_INVALID_ARGUMENT.webAdmin.unknownField",
                DayOfWeek.class,
                "nope",
                "type");
        assertThat(e.details()).containsEntry("field", "type");
        assertThat(e.messageArgs()).containsExactly("type");
    }

    @Test
    void warehouseInput() throws Exception {
        String w = P + "inventory.WarehouseAdminController";
        Object cutoff = record(w + "$WarehouseSaveRequest", java.util.Map.of("cutoffTime", "25:99"));
        expect(
                w,
                "command",
                "cutoffTime must be HH:mm.",
                "COMMON_INVALID_ARGUMENT.webAdmin.cutoffTimeMustBeHHMm",
                cutoff,
                1L);
        Object controller = newInstance(
                w, new Object[Class.forName(w).getDeclaredConstructors()[0].getParameterCount()]);
        expectOn(
                controller,
                "updateWarehouse",
                "version is required.",
                "COMMON_INVALID_ARGUMENT.webAdmin.versionRequired",
                "1",
                record(w + "$WarehouseSaveRequest", java.util.Map.of()),
                null);
    }

    /** 按组件名填值，其余为类型默认值（null / 0 / false）。 */
    static Object record(String cls, java.util.Map<String, Object> values) throws Exception {
        Class<?> type = Class.forName(cls);
        var cs = type.getRecordComponents();
        Class<?>[] types = Arrays.stream(cs)
                .map(java.lang.reflect.RecordComponent::getType)
                .toArray(Class<?>[]::new);
        Object[] args = new Object[cs.length];
        for (int i = 0; i < cs.length; i++) {
            Object v = values.get(cs[i].getName());
            if (v == null && types[i].isPrimitive()) {
                v = types[i] == boolean.class ? (Object) false : types[i] == long.class ? (Object) 0L : (Object) 0;
            }
            args[i] = v;
        }
        Constructor<?> c = type.getDeclaredConstructor(types);
        c.setAccessible(true);
        return c.newInstance(args);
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
