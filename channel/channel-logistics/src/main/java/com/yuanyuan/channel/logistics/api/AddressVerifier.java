package com.yuanyuan.channel.logistics.api;

import java.util.List;

/**
 * 地址校验（EasyPost Address Verification；非功能与安全基线 §4：超时 3 秒、不重试，失败时由调用方跳过校验并提示买家自行核对）。
 * 只被物流相关模块调用：用户模块保存地址前、履约打单前。
 */
public interface AddressVerifier {

    Verification verify(AddressInput address);

    record AddressInput(
            String name,
            String phone,
            String line1,
            String line2,
            String city,
            String region,
            String postalCode,
            String country) {}

    /**
     * @param deliverable 渠道确认可投递
     * @param suggested 标准化后的地址（大写、缩写统一、ZIP+4）；不可投递时为空
     * @param residential 住宅 / 商业；渠道未返回时为空
     * @param messages 面向用户的英文提示（如 "Apartment number is missing"）
     */
    record Verification(
            boolean deliverable,
            AddressInput suggested,
            boolean poBox,
            boolean military,
            Boolean residential,
            List<String> messages) {}
}
