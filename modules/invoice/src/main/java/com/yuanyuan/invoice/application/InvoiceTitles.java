package com.yuanyuan.invoice.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.invoice.api.InvoiceError;
import com.yuanyuan.invoice.api.InvoiceTitleInput;
import com.yuanyuan.invoice.infrastructure.InvoiceRequestRow;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/** 抬头校验、归一与掩码（cn-#39）。规则与发票契约 InvoiceTitle 一致：单位须 15–20 位税号（数字与大写字母），专票只能单位抬头。 */
final class InvoiceTitles {

    private InvoiceTitles() {}

    record Normalized(
            boolean company,
            boolean special,
            String name,
            String taxNo,
            String address,
            String phone,
            String bankName,
            String bankAccount,
            String mobile,
            String email) {}

    /**
     * 校验并归一。出错时一次带出全部出错字段（小程序审计 S2，cn-#58）：{@code details.fields} 是 InvoiceTitleInput 的字段名数组
     * （name、taxNo、special、mobile、email、address、phone、bankName、bankAccount；请求体缺抬头为 title），表单据此标红。
     */
    static Normalized normalize(InvoiceTitleInput in) {
        if (in == null) {
            throw invalid(List.of("title"));
        }
        List<String> bad = new ArrayList<>();
        String name = trim(in.name());
        if (name == null || name.length() > 100) {
            bad.add("name");
        }
        String taxNo = trim(in.taxNo());
        if (taxNo != null) {
            taxNo = taxNo.toUpperCase(Locale.ROOT);
        }
        if (in.company()) {
            if (taxNo == null || !taxNo.matches("[0-9A-Z]{15,20}")) {
                bad.add("taxNo");
            }
        } else {
            if (in.special()) {
                bad.add("special");
            }
            taxNo = null;
        }
        String mobile = trim(in.mobile());
        if (mobile != null && !mobile.matches("1\\d{10}")) {
            bad.add("mobile");
        }
        String email = trim(in.email());
        if (email != null && (email.length() > 128 || !email.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+"))) {
            bad.add("email");
        }
        String address = limit(trim(in.address()), 200, "address", bad);
        String phone = limit(trim(in.phone()), 32, "phone", bad);
        String bankName = limit(trim(in.bankName()), 100, "bankName", bad);
        String bankAccount = limit(trim(in.bankAccount()), 64, "bankAccount", bad);
        if (!bad.isEmpty()) {
            throw invalid(bad);
        }
        if (!in.company()) {
            address = null;
            phone = null;
            bankName = null;
            bankAccount = null;
        }
        return new Normalized(
                in.company(), in.special(), name, taxNo, address, phone, bankName, bankAccount, mobile, email);
    }

    static boolean same(InvoiceRequestRow r, Normalized t) {
        return r.company() == t.company()
                && Boolean.TRUE.equals(r.special) == t.special()
                && Objects.equals(r.titleName, t.name())
                && Objects.equals(r.taxNo, t.taxNo())
                && Objects.equals(r.address, t.address())
                && Objects.equals(r.phone, t.phone())
                && Objects.equals(r.bankName, t.bankName())
                && Objects.equals(r.bankAccount, t.bankAccount())
                && Objects.equals(r.mobile, t.mobile())
                && Objects.equals(r.email, t.email());
    }

    /** 名称只露首字。 */
    static String maskName(String name) {
        if (name == null || name.isEmpty()) {
            return name;
        }
        return name.charAt(0) + "***";
    }

    /** 税号只露后 4 位。 */
    static String maskTaxNo(String taxNo) {
        if (taxNo == null || taxNo.length() <= 4) {
            return taxNo == null ? null : "***";
        }
        return "***" + taxNo.substring(taxNo.length() - 4);
    }

    private static String trim(String s) {
        if (s == null) {
            return null;
        }
        String t = s.strip();
        return t.isEmpty() ? null : t;
    }

    /** 只对单位抬头校验长度：个人抬头的这些字段随后丢弃，不报错。 */
    private static String limit(String s, int max, String field, List<String> bad) {
        if (s != null && s.length() > max) {
            bad.add(field);
        }
        return s;
    }

    private static BizException invalid(List<String> fields) {
        return new BizException(
                InvoiceError.INVOICE_TITLE_INVALID,
                MessageText.of(InvoiceError.INVOICE_TITLE_INVALID),
                Map.of("fields", List.copyOf(fields)));
    }
}
