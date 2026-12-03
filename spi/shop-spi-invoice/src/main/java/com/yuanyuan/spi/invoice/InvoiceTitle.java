package com.yuanyuan.spi.invoice;

import java.util.Objects;

/**
 * 购方抬头。个人只要名称（姓名或“个人”）；单位须带税号（统一社会信用代码，15–20 位字母数字）。手机、邮箱是开票后交付用的（服务商推送短信、邮件），
 * 可以为空。{@code toString} 不输出名称、税号、地址、电话、开户行账号、手机与邮箱。
 *
 * @param type 个人 / 单位
 * @param name 名称（个人为姓名或“个人”）
 * @param taxNo 税号（单位必填；个人为空）
 * @param address 地址（专票选填）
 * @param phone 电话（专票选填）
 * @param bankName 开户行（专票选填）
 * @param bankAccount 账号（专票选填）
 * @param mobile 交付手机号（可空）
 * @param email 交付邮箱（可空）
 */
public record InvoiceTitle(
        Type type,
        String name,
        String taxNo,
        String address,
        String phone,
        String bankName,
        String bankAccount,
        String mobile,
        String email) {

    /** 抬头类型。 */
    public enum Type {
        PERSONAL,
        COMPANY
    }

    public InvoiceTitle {
        Objects.requireNonNull(type, "type");
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("title name is required");
        }
        if (type == Type.COMPANY && !validTaxNo(taxNo)) {
            throw new IllegalArgumentException("company title needs a 15-20 character tax number");
        }
        if (type == Type.PERSONAL && taxNo != null && !taxNo.isBlank()) {
            throw new IllegalArgumentException("personal title has no tax number");
        }
    }

    /** 个人抬头。 */
    public static InvoiceTitle personal(String name, String mobile, String email) {
        return new InvoiceTitle(Type.PERSONAL, name, null, null, null, null, null, mobile, email);
    }

    /** 单位抬头（普票）。 */
    public static InvoiceTitle company(String name, String taxNo, String mobile, String email) {
        return new InvoiceTitle(Type.COMPANY, name, taxNo, null, null, null, null, mobile, email);
    }

    /** 统一社会信用代码或旧税号：15–20 位大写字母与数字。 */
    public static boolean validTaxNo(String taxNo) {
        return taxNo != null && taxNo.matches("[0-9A-Z]{15,20}");
    }

    @Override
    public String toString() {
        return "InvoiceTitle[type=" + type + ", name=***, taxNo=" + (taxNo == null ? "null" : "***") + ", contact=***]";
    }
}
