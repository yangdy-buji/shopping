package com.yuanyuan.spi.invoice;

/** 发票契约的标准原因码（{@link InvoiceSubmission.Rejected#reasonCode()}、{@code SpiException#reasonCode()}）。 */
public final class InvoiceReasons {

    /** 购方名称或税号不合格（买家改抬头后重开）。 */
    public static final String BUYER_INVALID = "BUYER_INVALID";

    /** 商品行不合格：税收分类编码、税率、金额（运营改商品或税率后重开）。 */
    public static final String LINE_INVALID = "LINE_INVALID";

    /** 开票额度或授信不足（运营去税局调额度后重试）。 */
    public static final String QUOTA_EXCEEDED = "QUOTA_EXCEEDED";

    /** 销方信息或开票资格有问题（销方税号未开通、未授权给服务商……）。 */
    public static final String SELLER_INVALID = "SELLER_INVALID";

    /** 红冲的原票不存在、未开成或已红冲。 */
    public static final String ORIGINAL_INVALID = "ORIGINAL_INVALID";

    /** 其他拒绝（看 message）。 */
    public static final String OTHER = "OTHER";

    private InvoiceReasons() {}
}
