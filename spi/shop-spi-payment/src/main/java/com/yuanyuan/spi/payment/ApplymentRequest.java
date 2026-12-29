package com.yuanyuan.spi.payment;

import java.util.Objects;

/**
 * 商家进件资料（契约 1.5，#1070）。图片字段是 {@link SellerApplymentPort#uploadImage} 返回的标识；日期为 {@code yyyy-MM-dd}，长期有效填「长期」。
 *
 * @param applymentNo 平台申请号，幂等键
 * @param company true 企业，false 个体工商户
 * @param shortName 商户简称，买家付款时看到
 */
public record ApplymentRequest(
        String applymentNo,
        boolean company,
        String shortName,
        License license,
        LegalPerson legalPerson,
        BankAccount bankAccount,
        String contactPhone,
        String storeName,
        String storeUrl) {

    public ApplymentRequest {
        Objects.requireNonNull(applymentNo, "applymentNo");
        Objects.requireNonNull(license, "license");
        Objects.requireNonNull(legalPerson, "legalPerson");
        Objects.requireNonNull(bankAccount, "bankAccount");
    }

    /** 营业执照。 */
    public record License(String image, String number, String name, String address, String validFrom, String validTo) {}

    /** 法定代表人或经营者的身份证。 */
    public record LegalPerson(
            String name, String idNumber, String frontImage, String backImage, String validFrom, String validTo) {

        @Override
        public String toString() {
            return "LegalPerson[***]";
        }
    }

    /**
     * 结算银行账户。
     *
     * @param corporate true 对公账户，false 经营者个人账户（只有个体工商户可用）
     * @param branch 开户支行全称
     */
    public record BankAccount(boolean corporate, String bank, String branch, String accountName, String accountNumber) {

        @Override
        public String toString() {
            return "BankAccount[***]";
        }
    }

    @Override
    public String toString() {
        return "ApplymentRequest[applymentNo=" + applymentNo + ", company=" + company + "]";
    }
}
