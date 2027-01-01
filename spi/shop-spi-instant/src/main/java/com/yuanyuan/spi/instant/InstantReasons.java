package com.yuanyuan.spi.instant;

/** 即时配送契约的标准原因码（拒单、报不出价、不能取消的原因与 {@code SpiException#reasonCode()}）。 */
public final class InstantReasons {

    /** 账户余额不足（平台充值后再叫）。 */
    public static final String INSUFFICIENT_BALANCE = "INSUFFICIENT_BALANCE";

    /** 账号没开通该服务或该运力、合同到期。 */
    public static final String NOT_ENABLED = "NOT_ENABLED";

    /** 门店没建档或没审核通过（达达等要求先建门店）。 */
    public static final String STORE_NOT_APPROVED = "STORE_NOT_APPROVED";

    /** 收货地超出配送距离。 */
    public static final String OUT_OF_RANGE = "OUT_OF_RANGE";

    /** 超重或超大。 */
    public static final String OVERWEIGHT = "OVERWEIGHT";

    /** 当前区域或时段没有运力、没有报价。 */
    public static final String NO_COURIER = "NO_COURIER";

    /** 收发件人、地址或坐标不合格。 */
    public static final String ADDRESS_INVALID = "ADDRESS_INVALID";

    /** 已取货或已完成，不能取消。 */
    public static final String TOO_LATE = "TOO_LATE";

    /** 服务商没有这个单号。 */
    public static final String NOT_FOUND = "NOT_FOUND";

    /** 推送验签失败、没配密钥或不是合法报文（{@code INVALID_REQUEST}）。 */
    public static final String CALLBACK_SIGNATURE_INVALID = "CALLBACK_SIGNATURE_INVALID";

    /** 其他（看说明）。 */
    public static final String OTHER = "OTHER";

    private InstantReasons() {}
}
