package com.yuanyuan.common.model;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** 配送方：PLATFORM 平台配送、SELLER 商家配送（offer.deliveryModes 与订单 / 发货单 deliveryBy 同一组值）。库与事件 JSON 按 name 存取。 */
public enum DeliveryBy {
    PLATFORM,
    SELLER;

    /** 外部输入解析：忽略大小写与首尾空白；空或非法返回 empty，由调用方抛自己的校验错误码。 */
    public static Optional<DeliveryBy> parse(String value) {
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        String v = value.trim().toUpperCase(Locale.ROOT);
        return Arrays.stream(values()).filter(t -> t.name().equals(v)).findFirst();
    }

    /** 历史数据与旧调用方未填时按平台配送处理。 */
    public static DeliveryBy orPlatform(DeliveryBy value) {
        return value == null ? PLATFORM : value;
    }

    /** offer 的配送方式取第一个；未配置按平台配送。 */
    public static DeliveryBy fromModes(List<DeliveryBy> modes) {
        return modes == null || modes.isEmpty() ? PLATFORM : orPlatform(modes.getFirst());
    }

    public static List<String> names() {
        return Arrays.stream(values()).map(Enum::name).toList();
    }
}
