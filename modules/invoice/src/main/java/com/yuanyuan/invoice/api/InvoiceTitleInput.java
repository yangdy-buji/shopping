package com.yuanyuan.invoice.api;

/**
 * 买家填写的发票抬头。{@code toString} 不输出名称、税号与联系方式。
 *
 * @param company 单位抬头（须税号）；否则个人
 * @param special 数电专票（只能单位抬头）；否则数电普票
 */
public record InvoiceTitleInput(
        boolean company,
        boolean special,
        String name,
        String taxNo,
        String address,
        String phone,
        String bankName,
        String bankAccount,
        String mobile,
        String email) {

    @Override
    public String toString() {
        return "InvoiceTitleInput[company=" + company + ", special=" + special + ", name=***, taxNo="
                + (taxNo == null ? "null" : "***") + ", contact=***]";
    }
}
