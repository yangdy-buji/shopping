package com.yuanyuan.invoice.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import com.yuanyuan.invoice.api.InvoiceTitleInput;
import org.junit.jupiter.api.Test;

class InvoiceTitlesTest {

    private static InvoiceTitleInput company(String taxNo, boolean special) {
        return new InvoiceTitleInput(
                true, special, " 某某科技有限公司 ", taxNo, "上海市某路 1 号", "021-12345678", "某银行", "6222", null, "a@b.cn");
    }

    @Test
    void companyNeedsTaxNumberAndIsNormalized() {
        var t = InvoiceTitles.normalize(company("91310000mA1k2l3x4y", true));
        assertThat(t.name()).isEqualTo("某某科技有限公司");
        assertThat(t.taxNo()).isEqualTo("91310000MA1K2L3X4Y");
        assertThat(t.special()).isTrue();
        assertThatThrownBy(() -> InvoiceTitles.normalize(company(null, false))).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> InvoiceTitles.normalize(company("123", false))).isInstanceOf(BizException.class);
    }

    @Test
    void personalCannotAskForSpecialInvoiceAndDropsCompanyFields() {
        var p = new InvoiceTitleInput(
                false, false, "张三", "91310000MA1K2L3X4Y", "地址", "电话", "银行", "账号", "13800138000", null);
        var t = InvoiceTitles.normalize(p);
        assertThat(t.taxNo()).isNull();
        assertThat(t.address()).isNull();
        assertThat(t.mobile()).isEqualTo("13800138000");
        var special = new InvoiceTitleInput(false, true, "张三", null, null, null, null, null, null, null);
        assertThatThrownBy(() -> InvoiceTitles.normalize(special)).isInstanceOf(BizException.class);
    }

    @Test
    void contactFormatsAreChecked() {
        assertThatThrownBy(() -> InvoiceTitles.normalize(
                        new InvoiceTitleInput(false, false, "张三", null, null, null, null, null, "12345", null)))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> InvoiceTitles.normalize(
                        new InvoiceTitleInput(false, false, "张三", null, null, null, null, null, null, "not-an-email")))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> InvoiceTitles.normalize(
                        new InvoiceTitleInput(false, false, "  ", null, null, null, null, null, null, null)))
                .isInstanceOf(BizException.class);
    }

    @Test
    void invalidTitleListsEveryBadFieldAtOnce() {
        // 小程序审计 S2（cn-#58）：details.fields 一次带出全部出错字段，表单据此标红
        assertThatThrownBy(() -> InvoiceTitles.normalize(
                        new InvoiceTitleInput(true, false, " ", "123", null, null, null, null, "12345", "bad")))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.details())
                                .containsEntry("fields", java.util.List.of("name", "taxNo", "mobile", "email")));
        assertThatThrownBy(() -> InvoiceTitles.normalize(null))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.details()).containsEntry("fields", java.util.List.of("title")));
    }

    @Test
    void masksForAdmin() {
        assertThat(InvoiceTitles.maskName("某某科技有限公司")).isEqualTo("某***");
        assertThat(InvoiceTitles.maskTaxNo("91310000MA1K2L3X4Y")).isEqualTo("***3X4Y");
        assertThat(new InvoiceTitleInput(
                                true, false, "某某", "91310000MA1K2L3X4Y", null, null, null, null, "13800138000", null)
                        .toString())
                .doesNotContain("某某", "91310000", "13800138000");
    }
}
