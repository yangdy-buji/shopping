package com.yuanyuan.spi;

/**
 * 契约共用的地址值对象（SPI 规范页「契约模块」列出的标准模型；平台 SPI 计划波次 5：第一个需要它的契约补上，M4 税先用，M3 物流复用）。
 * 地址属于个人信息：{@link #toString()} 只输出州与国家，不输出街道、城市、区县、区划代码与邮编；包与平台都不得把整个地址写日志。
 *
 * <p>小版本只加不改（中国站设计 §5.5，变更 cn-#6、cn-#24）：末尾加 {@code district}、{@code regionCode}，可空，美国站不填；原 6 参构造器保留，
 * 未升级的包照常编译运行。
 *
 * @param line1 街道第一行
 * @param line2 街道第二行，可为 {@code null}
 * @param city 城市
 * @param state 州 / 属地（美国为两位代码，如 {@code CA}、{@code PR}）；中国为省级名称（如 {@code 浙江省}）
 * @param postalCode 邮编
 * @param country 国家（ISO 3166-1 两位代码）；为 {@code null} 时由提供方按 {@code US} 处理
 * @param district 区 / 县（中国地址），美国站为 {@code null}
 * @param regionCode 行政区划代码（中国民政部 6 位，区县级），美国站为 {@code null}
 */
public record Address(
        String line1,
        String line2,
        String city,
        String state,
        String postalCode,
        String country,
        String district,
        String regionCode) {

    /** 契约 1.0 的形状（美国地址）：区县与区划代码为空。 */
    public Address(String line1, String line2, String city, String state, String postalCode, String country) {
        this(line1, line2, city, state, postalCode, country, null, null);
    }

    @Override
    public String toString() {
        return "Address[state=" + state + ", country=" + country + "]";
    }
}
