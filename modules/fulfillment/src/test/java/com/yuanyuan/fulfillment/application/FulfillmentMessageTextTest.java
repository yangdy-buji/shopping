package com.yuanyuan.fulfillment.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.BizException;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.BatchLabelCommand;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.FulfillmentSettingDto;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.PackagingPresetDto;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.PrintContent;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

/**
 * 履约入参校验文案（提示文案 I18N 第二阶段 Y 组，设计变更 iteration-4 #270）：英文与迁移前逐字一致，异常带 {@code CODE.variant} key。
 * 校验都在方法开头、早于任何依赖调用，用不经构造器的实例（依赖全为 null）直接调用。
 */
class FulfillmentMessageTextTest {

    @Test
    void selectionLimitsAndSettings() throws Exception {
        WarehouseOps ops = bare(WarehouseOps.class);
        expect(
                () -> ops.mergeLabels(1, List.of(), PrintContent.ALL, 1),
                "Select 1 to 200 packages.",
                "select1To200Packages");

        SellerFulfillmentService seller = bare(SellerFulfillmentService.class);
        expect(
                () -> seller.batchCreateLabels(new BatchLabelCommand(1, List.of(), List.of(), 1)),
                "Select 1 to 100 shipments.",
                "select1To100Shipments");

        DeliveryQueries queries = bare(DeliveryQueries.class);
        expect(() -> queries.savePresets(1, List.of()), "At least one box size is required.", "atLeastOneBoxSize");
        expect(
                () -> queries.savePresets(1, List.of(record(PackagingPresetDto.class, Map.of()))),
                "Box size is invalid.",
                "boxSizeIsInvalid");
        FulfillmentSettingDto negative = record(FulfillmentSettingDto.class, Map.of("coolingMinutes", -1));
        expect(
                () -> queries.saveSetting(negative),
                "Cooling-off period must be 0 to 1440 minutes.",
                "coolingMinutesRange");
        FulfillmentSettingDto tooLong = record(FulfillmentSettingDto.class, Map.of("coolingMinutes", 2000));
        expect(
                () -> queries.saveSetting(tooLong),
                "Cooling-off period must be 0 to 1440 minutes.",
                "coolingMinutesRange");
        FulfillmentSettingDto bad = record(
                FulfillmentSettingDto.class, Map.of("coolingMinutes", 30, "labelMode", "NOPE", "shipTrigger", "SCAN"));
        expect(() -> queries.saveSetting(bad), "Setting is invalid.", "settingIsInvalid");
        expect(() -> invokeStatic(DeliveryQueries.class, "applyTab", null, "NOPE"), "Unknown tab.", "unknownTab");

        expect(
                () -> invokeStatic(FulfillCreator.class, "validate", (Object) null),
                "orderNo, lines and shipTo are required.",
                "orderNoLinesAndShipToAre");
    }

    // ---------------------------------------------------------------- 工具

    private static void expect(ThrowingCallable call, String english, String variant) {
        try {
            call.call();
        } catch (Throwable t) {
            Throwable e = t instanceof InvocationTargetException ite ? ite.getCause() : t;
            assertThat(e).isInstanceOf(BizException.class).hasMessage(english);
            assertThat(((BizException) e).messageKey()).isEqualTo("COMMON_INVALID_ARGUMENT.fulfillment." + variant);
            return;
        }
        throw new AssertionError("应抛 BizException: " + english);
    }

    private static Object invokeStatic(Class<?> type, String name, Object... args) throws Exception {
        Method m = Arrays.stream(type.getDeclaredMethods())
                .filter(x -> x.getName().equals(name) && x.getParameterCount() == args.length)
                .findFirst()
                .orElseThrow();
        m.setAccessible(true);
        return m.invoke(null, args);
    }

    /** 按组件名填值，其余为类型默认值（null / 0 / false）。 */
    static <T> T record(Class<T> type, Map<String, Object> values) throws Exception {
        RecordComponent[] cs = type.getRecordComponents();
        Class<?>[] types = Arrays.stream(cs).map(RecordComponent::getType).toArray(Class<?>[]::new);
        Object[] args = new Object[cs.length];
        for (int i = 0; i < cs.length; i++) {
            Object v = values.get(cs[i].getName());
            if (v == null && types[i].isPrimitive()) {
                v = types[i] == boolean.class ? (Object) false : types[i] == long.class ? (Object) 0L : (Object) 0;
            }
            args[i] = v;
        }
        return type.getDeclaredConstructor(types).newInstance(args);
    }

    /** 依赖全为 null 的实例（不用 Mockito 内联 mock：重定义类会让 JaCoCo 丢失该类在同一 JVM 中的覆盖率数据）。 */
    @SuppressWarnings("unchecked")
    static <T> T bare(Class<T> type) throws Exception {
        var c = type.getDeclaredConstructors()[0];
        c.setAccessible(true);
        return (T) c.newInstance(new Object[c.getParameterCount()]);
    }
}
