package com.yuanyuan.web.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import java.lang.reflect.Method;
import org.junit.jupiter.api.Test;

/** 切片 G 的 web-admin 纯逻辑（变更 iteration-5 #531、#538、#542）：反射调包内方法，免得为测试放宽可见性。 */
class RemainingFeaturesWebTest {

    private static Object call(String cls, String method, Class<?>[] types, Object... args) throws Exception {
        Method m = Class.forName(cls).getDeclaredMethod(method, types);
        m.setAccessible(true);
        try {
            return m.invoke(null, args);
        } catch (java.lang.reflect.InvocationTargetException e) {
            throw (Exception) e.getCause();
        }
    }

    @Test
    void consentTextVersionBumpsTheTrailingNumber() throws Exception {
        String c = "com.yuanyuan.web.admin.system.ConsentConfigAdminController";
        Class<?>[] s = {String.class};
        assertThat(call(c, "nextVersion", s, "cookie-v1")).isEqualTo("cookie-v2");
        assertThat(call(c, "nextVersion", s, "cookie-v19")).isEqualTo("cookie-v20");
        assertThat(call(c, "nextVersion", s, "custom")).isEqualTo("cookie-v2");
        assertThat(call(c, "nextVersion", s, (Object) null)).isEqualTo("cookie-v2");
    }

    @Test
    void zipRatesAreValidatedStructurally() throws Exception {
        String c = "com.yuanyuan.web.admin.settlement.TaxSettingsValidator";
        Class<?>[] s = {String.class, String.class};
        assertThatNoException()
                .isThrownBy(() -> call(
                        c, "validate", s, "tax.fallback.zip-rates", "{\"CA\":{\"900\":\"9.50\",\"90210\":\"10\"}}"));
        for (String bad : new String[] {
            "[]",
            "{\"CA\":\"9\"}",
            "{\"ca\":{\"900\":\"9\"}}",
            "{\"CA\":{\"9A\":\"9\"}}",
            "{\"CA\":{\"123456\":\"9\"}}",
            "{\"CA\":{\"900\":\"26\"}}",
            "{\"CA\":{\"900\":\"-1\"}}",
            "not json"
        }) {
            assertThatThrownBy(() -> call(c, "validate", s, "tax.fallback.zip-rates", bad))
                    .as(bad)
                    .isInstanceOf(BizException.class);
        }
    }

    @Test
    void msrpEvidenceKeysMustBelongToTheOffer() throws Exception {
        String c = "com.yuanyuan.web.admin.price.MsrpEvidenceFiles";
        Class<?>[] s = {long.class, String.class};
        String key = "price/msrp/101/" + "a".repeat(32) + ".pdf";
        assertThatNoException().isThrownBy(() -> call(c, "checkRef", s, 101L, key));
        // 文字与链接不管
        assertThatNoException().isThrownBy(() -> call(c, "checkRef", s, 101L, "Manufacturer price list 2026"));
        assertThatNoException().isThrownBy(() -> call(c, "checkRef", s, 101L, "https://example.com/msrp"));
        for (String bad : new String[] {
            "price/msrp/102/" + "a".repeat(32) + ".pdf",
            "price/msrp/101/../../x.pdf",
            "price/msrp/101/" + "a".repeat(32) + ".html"
        }) {
            assertThatThrownBy(() -> call(c, "checkRef", s, 101L, bad)).as(bad).isInstanceOf(BizException.class);
        }
    }
}
