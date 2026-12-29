package com.yuanyuan.web.admin.settlement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.yuanyuan.common.BizException;
import com.yuanyuan.merchant.api.SellerOnboardingApi;
import com.yuanyuan.merchant.api.SellerOnboardingApi.SellerIdentity;
import com.yuanyuan.settlement.api.SellerIncomeApi;
import com.yuanyuan.settlement.api.SellerIncomeApi.SellerIncome;
import com.yuanyuan.user.api.AuditApi;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.support.TransactionTemplate;

/** 入驻商家的报送数据导出（iteration-5 #1073）。 */
class SellerTaxReportControllerTest {

    static final SellerIdentity SELLER = new SellerIdentity(
            9L,
            "茶壶铺",
            "杭州茶壶有限公司",
            "91330106MA2KXXXX0B",
            "COMPANY",
            "浙江省杭州市文一西路 1 号",
            "李四",
            "13800002222",
            "ACTIVE",
            Instant.parse("2027-01-05T12:00:00Z"));

    @Test
    void identitiesListTheLicenseNumberAndContact() {
        assertThat(SellerTaxReportController.identityCsv(List.of(SELLER)).content())
                .contains("9,茶壶铺,杭州茶壶有限公司,91330106MA2KXXXX0B,企业,浙江省杭州市文一西路 1 号,李四,13800002222,经营中,2027-01-05");
    }

    @Test
    void incomeRowsCarryTheNetAmount() {
        SellerIncome income = new SellerIncome(
                9L, new BigDecimal("200.00"), new BigDecimal("230.00"), new BigDecimal("-3.00"), 1, "CNY");
        assertThat(SellerTaxReportController.incomeCsv(List.of(SELLER), List.of(income))
                        .content())
                .contains("9,茶壶铺,杭州茶壶有限公司,91330106MA2KXXXX0B,200.00,230.00,-30.00,-3.00,1,CNY");
    }

    /** 报送要求只针对境内平台；美国站没有这个接口。 */
    @Test
    void otherSitesHaveNoSuchReport() {
        SellerOnboardingApi onboarding = mock(SellerOnboardingApi.class);
        AuditApi audit = mock(AuditApi.class);
        SellerTaxReportController c = new SellerTaxReportController(
                onboarding, mock(SellerIncomeApi.class), audit, mock(TransactionTemplate.class));
        assertThatThrownBy(() -> c.identities(new MockHttpServletRequest())).isInstanceOf(BizException.class);
        verifyNoInteractions(onboarding, audit);
    }
}
