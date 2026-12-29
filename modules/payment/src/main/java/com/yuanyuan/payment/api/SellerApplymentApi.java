package com.yuanyuan.payment.api;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 商家开户申请（多商家中国站，iteration-5 #1072）：渠道没有自己的开户页，由平台把商家填的资料交给渠道（微信支付平台收付通的二级商户进件）。
 * 开通后写进商家收款账户（{@link SellerPayoutApi#account}），之后才能收款。调用方：web-seller。写方法会访问渠道，不能在事务里调用。
 *
 * <p>证件图片、证件号、银行账号只从这里经过：不落库、不进日志，平台只留账号后四位。
 */
public interface SellerApplymentApi {

    /** 单张图片上限（微信 2 MB）。 */
    int MAX_IMAGE_BYTES = 2 * 1024 * 1024;

    /** 长期有效的证件，截止日期填这个。 */
    String LONG_TERM = "长期";

    /** 微信支付认的开户银行；不在前面几家的选“其他银行”，支行全称要写完整。 */
    List<String> BANKS = List.of(
            "工商银行", "农业银行", "中国银行", "建设银行", "交通银行", "邮政储蓄银行", "招商银行", "浦发银行", "中信银行", "光大银行", "华夏银行", "民生银行", "广发银行",
            "平安银行", "兴业银行", "北京银行", "宁波银行", "其他银行");

    /** 本站点的商家是不是要经平台提交开户资料。 */
    boolean available();

    /** 上次核对时的状态；没提交过为空。 */
    Optional<SellerApplymentView> applyment(long sellerId);

    /** 审核中、待验证、待签约的向渠道核对最新状态；渠道暂时不可用时返回上次的。 */
    Optional<SellerApplymentView> refreshApplyment(long sellerId);

    /** 把一张证件图片（jpg 或 png）交给渠道，返回渠道的图片标识，提交申请时带上。 */
    String uploadImage(byte[] content);

    /** 提交，或被驳回后改了再交。资料不对抛 PAY_SELLER_APPLYMENT_INVALID（details.field 是哪一项，渠道拒收时没有）。 */
    SellerApplymentView submitApplyment(long sellerId, long staffId, SellerApplymentForm form);

    /**
     * @param status SUBMITTING 提交结果没确认，可再交 / REVIEWING / NEED_VERIFY / NEED_SIGN / REJECTED 可再交 / ACTIVE / DISABLED
     * @param accountTail 结算账号后四位
     * @param actionUrl 要商家用微信扫码打开的页面，没有时为空
     * @param notes 渠道的说明：驳回原因、验证打款信息
     */
    record SellerApplymentView(
            String applymentNo,
            String provider,
            String status,
            String accountTail,
            String actionUrl,
            List<String> notes,
            Instant submittedAt,
            Instant checkedAt) {

        /** 还能提交（被驳回，或上次提交没有确认结果）。 */
        public boolean editable() {
            return "REJECTED".equals(status) || "SUBMITTING".equals(status);
        }
    }

    /**
     * 图片是 {@link #uploadImage} 返回的标识；日期为 {@code yyyy-MM-dd}，截止日期可填 {@link #LONG_TERM}。
     *
     * @param company true 企业，false 个体工商户
     * @param shortName 买家付款时看到的商户简称
     * @param corporateAccount true 对公账户；false 经营者个人账户，只有个体工商户能用
     * @param bank 开户银行，{@link #BANKS} 之一
     * @param branch 开户支行全称
     * @param contactPhone 法定代表人或经营者的手机号，渠道会发短信
     */
    record SellerApplymentForm(
            boolean company,
            String shortName,
            String licenseImage,
            String licenseNumber,
            String licenseName,
            String licenseAddress,
            String licenseFrom,
            String licenseTo,
            String personName,
            String idNumber,
            String idFrontImage,
            String idBackImage,
            String idFrom,
            String idTo,
            boolean corporateAccount,
            String bank,
            String branch,
            String accountName,
            String accountNumber,
            String contactPhone,
            String storeName,
            String storeUrl) {

        @Override
        public String toString() {
            return "SellerApplymentForm[***]";
        }
    }
}
