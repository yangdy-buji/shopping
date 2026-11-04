package com.yuanyuan.cs.api;

/**
 * 反通知要素（17 U.S.C. §512(g)(3)：签名、被移除材料及其原位置、善意认为系错误或误认而移除的声明（under penalty of perjury）、
 * 姓名地址电话、同意联邦法院管辖并接受送达）。含明文联系方式：只用于存证，加密落库，toString 已掩码。
 *
 * @param statement 善意声明（材料系因错误或误认被移除）
 * @param materialLocation 被移除材料及其移除前的位置（商品链接或 offer）
 * @param consentToJurisdiction 同意联邦地区法院管辖并接受原通知方送达
 */
public record CounterNoticeInput(
        String statement,
        String materialLocation,
        String contactName,
        String contactEmail,
        String contactPhone,
        String contactAddress,
        boolean consentToJurisdiction,
        String signature) {

    @Override
    public String toString() {
        return "CounterNoticeInput[statement=" + (statement == null ? 0 : statement.length())
                + " chars, contactName=***, contactEmail=***, contactPhone=***, contactAddress=***,"
                + " consentToJurisdiction=" + consentToJurisdiction + ", signature=***]";
    }
}
