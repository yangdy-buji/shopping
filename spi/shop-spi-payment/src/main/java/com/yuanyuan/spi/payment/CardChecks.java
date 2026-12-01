package com.yuanyuan.spi.payment;

/**
 * 卡校验结果（拒付举证与风控参考，变更 iteration-5 #805）：发卡行对地址（AVS）、安全码（CVC）的校验结果与 3DS 认证结果，规范化值加渠道原始码
 * （申诉时原样引用）。不含卡号与安全码本身（PCI SAQ A 边界不变）。字段取不到时为空；整个对象为空表示渠道没有给卡校验信息（如 PayPal 钱包付款）。
 *
 * @param avs 地址校验综合结果：地址与邮编都匹配 MATCH、只有一项匹配 PARTIAL、都不匹配 NO_MATCH
 * @param addressLine 地址第一行（Stripe address_line1_check；PayPal 由 AVS 码拆出）
 * @param postalCode 邮编（Stripe address_postal_code_check；PayPal 由 AVS 码拆出）
 * @param avsRaw AVS 原始码（Stripe {@code line1=pass;postal=pass}；PayPal processor_response.avs_code）
 * @param cvcRaw CVC 原始码（Stripe cvc_check；PayPal processor_response.cvv_code）
 * @param liabilityShift 3DS 是否责任转移（Stripe 按 result 推导：authenticated / attempt_acknowledged 为是；PayPal 取 liability_shift）
 * @param threeDsVersion 3DS 协议版本（如 2.2.0）
 * @param threeDsRaw 3DS 原文（Stripe {@code result=…;flow=…;eci=…}；PayPal {@code liability_shift=…;authentication_status=…;enrollment_status=…}）
 * @param riskLevel 渠道风险等级原文（Stripe outcome.risk_level）
 * @param riskScore 渠道风险分（Stripe outcome.risk_score，0–99）
 */
public record CardChecks(
        Check avs,
        Check addressLine,
        Check postalCode,
        String avsRaw,
        Check cvc,
        String cvcRaw,
        ThreeDs threeDs,
        Boolean liabilityShift,
        String threeDsVersion,
        String threeDsRaw,
        String riskLevel,
        Integer riskScore) {

    /** 单项校验结果。 */
    public enum Check {
        MATCH,
        PARTIAL,
        NO_MATCH,
        /** 发卡行或网络不支持该校验 / 未返回结果。 */
        UNAVAILABLE,
        /** 未提交可校验的数据（如未填账单地址）。 */
        UNCHECKED
    }

    /** 3DS 认证结果。 */
    public enum ThreeDs {
        AUTHENTICATED,
        /** 已尝试（发卡行未参与，attempt acknowledged），通常仍转移责任。 */
        ATTEMPTED,
        FAILED,
        NOT_PERFORMED
    }

    /** 全部为空（渠道没有给任何卡校验信息）。 */
    public boolean isEmpty() {
        return avs == null
                && addressLine == null
                && postalCode == null
                && avsRaw == null
                && cvc == null
                && cvcRaw == null
                && threeDs == null
                && liabilityShift == null
                && threeDsVersion == null
                && threeDsRaw == null
                && riskLevel == null
                && riskScore == null;
    }

    /** 由地址与邮编两项推出综合结果（只有一项有结果时取该项）。 */
    public static Check combine(Check line, Check postal) {
        if (line == null) {
            return postal;
        }
        if (postal == null) {
            return line;
        }
        boolean lineMatch = line == Check.MATCH;
        boolean postalMatch = postal == Check.MATCH;
        if (lineMatch && postalMatch) {
            return Check.MATCH;
        }
        if (lineMatch || postalMatch || line == Check.PARTIAL || postal == Check.PARTIAL) {
            return Check.PARTIAL;
        }
        if (line == Check.NO_MATCH || postal == Check.NO_MATCH) {
            return Check.NO_MATCH;
        }
        return line == Check.UNAVAILABLE || postal == Check.UNAVAILABLE ? Check.UNAVAILABLE : Check.UNCHECKED;
    }
}
