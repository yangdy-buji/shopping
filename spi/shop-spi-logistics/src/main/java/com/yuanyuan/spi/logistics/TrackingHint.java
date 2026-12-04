package com.yuanyuan.spi.logistics;

/**
 * 轨迹订阅与查询的可选提示（契约 1.2，中国站 C3-3e，变更 cn-#49）：顺丰按寄件人或收件人手机号后四位校验查询权限，平台从收货人手机号取后四位传入。
 * 不是 4 位数字时为空；toString 不输出号码。
 *
 * @param phoneLast4 寄件人或收件人手机号后四位，没有为 null
 */
public record TrackingHint(String phoneLast4) {

    /** 没有提示。 */
    public static final TrackingHint NONE = new TrackingHint(null);

    public TrackingHint {
        phoneLast4 = phoneLast4 != null && phoneLast4.matches("\\d{4}") ? phoneLast4 : null;
    }

    /** 由完整电话号码取后四位（只看数字）；不足 4 位数字为 {@link #NONE}。 */
    public static TrackingHint ofPhone(String phone) {
        if (phone == null) {
            return NONE;
        }
        String digits = phone.replaceAll("\\D", "");
        return digits.length() < 4 ? NONE : new TrackingHint(digits.substring(digits.length() - 4));
    }

    @Override
    public String toString() {
        return "TrackingHint[phoneLast4=" + (phoneLast4 == null ? "none" : "****") + "]";
    }
}
