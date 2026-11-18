package com.yuanyuan.spi;

/**
 * 契约共用的地址值对象（SPI 规范页「契约模块」列出的标准模型；平台 SPI 计划波次 5：第一个需要它的契约补上，M4 税先用，M3 物流复用）。
 * 地址属于个人信息：{@link #toString()} 只输出州与国家，不输出街道、城市与邮编；包与平台都不得把整个地址写日志。
 *
 * @param line1 街道第一行
 * @param line2 街道第二行，可为 {@code null}
 * @param city 城市
 * @param state 州 / 属地（美国为两位代码，如 {@code CA}、{@code PR}）
 * @param postalCode 邮编
 * @param country 国家（ISO 3166-1 两位代码）；为 {@code null} 时由提供方按 {@code US} 处理
 */
public record Address(String line1, String line2, String city, String state, String postalCode, String country) {

    @Override
    public String toString() {
        return "Address[state=" + state + ", country=" + country + "]";
    }
}
