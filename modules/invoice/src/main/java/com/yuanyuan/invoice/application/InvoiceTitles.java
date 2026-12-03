package com.yuanyuan.invoice.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.invoice.api.InvoiceError;
import com.yuanyuan.invoice.api.InvoiceTitleInput;
import com.yuanyuan.invoice.infrastructure.InvoiceRequestRow;
import java.util.Locale;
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

    static Normalized normalize(InvoiceTitleInput in) {
        if (in == null) {
            throw invalid();
        }
        String name = trim(in.name());
        if (name == null || name.length() > 100) {
            throw invalid();
        }
        String taxNo = trim(in.taxNo());
        if (taxNo != null) {
            taxNo = taxNo.toUpperCase(Locale.ROOT);
        }
        if (in.company()) {
            if (taxNo == null || !taxNo.matches("[0-9A-Z]{15,20}")) {
                throw invalid();
            }
        } else {
            if (in.special()) {
                throw invalid();
            }
            taxNo = null;
        }
        String mobile = trim(in.mobile());
        if (mobile != null && !mobile.matches("1\\d{10}")) {
            throw invalid();
        }
        String email = trim(in.email());
        if (email != null && (email.length() > 128 || !email.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+"))) {
            throw invalid();
        }
        String address = limit(trim(in.address()), 200);
        String phone = limit(trim(in.phone()), 32);
        String bankName = limit(trim(in.bankName()), 100);
        String bankAccount = limit(trim(in.bankAccount()), 64);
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

    private static String limit(String s, int max) {
        if (s != null && s.length() > max) {
            throw invalid();
        }
        return s;
    }

    private static BizException invalid() {
        return new BizException(InvoiceError.INVOICE_TITLE_INVALID);
    }
}
