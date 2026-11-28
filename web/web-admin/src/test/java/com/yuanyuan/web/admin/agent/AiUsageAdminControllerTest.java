package com.yuanyuan.web.admin.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.agent.api.AiUsageApi;
import com.yuanyuan.agent.api.AiUsageApi.MonthOverview;
import com.yuanyuan.agent.api.AiUsageApi.RoleUsage;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.config.api.ConfigAdminApi;
import com.yuanyuan.config.api.ConfigAdminApi.SysConfigView;
import com.yuanyuan.user.api.Permissions;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.GetMapping;

/** 后台「AI 花费」只读接口（变更 5-#795）：权限、角色来自已配子预算、字段原样转出。 */
class AiUsageAdminControllerTest {

    final AiUsageApi usage = mock(AiUsageApi.class);
    final ConfigAdminApi config = mock(ConfigAdminApi.class);
    final AiUsageAdminController controller = new AiUsageAdminController(usage, config);

    static SysConfigView cfg(String key, String value) {
        return new SysConfigView(key, value, "DECIMAL", "", false, 0, 0, Instant.EPOCH);
    }

    @Test
    void readOnlyAndGuardedByPolicyOrDashboardPermission() throws Exception {
        var m = AiUsageAdminController.class.getDeclaredMethod("get");
        assertThat(m.getAnnotation(GetMapping.class)).isNotNull();
        assertThat(m.getAnnotation(RequirePermission.class).value())
                .containsExactlyInAnyOrder(Permissions.AGENT_POLICY, Permissions.REPORT_DASHBOARD);
        assertThat(AiUsageAdminController.class.getDeclaredMethods())
                .filteredOn(x -> x.getAnnotation(org.springframework.web.bind.annotation.PostMapping.class) != null
                        || x.getAnnotation(org.springframework.web.bind.annotation.PutMapping.class) != null
                        || x.getAnnotation(org.springframework.web.bind.annotation.DeleteMapping.class) != null)
                .isEmpty();
    }

    @Test
    void passesConfiguredRoleBudgetsAndMapsTheOverview() {
        when(config.listConfigs())
                .thenReturn(List.of(
                        cfg("agent.ai.monthly-budget-usd", "200"),
                        cfg("agent.ai.role-budget.b2b-chat", "50"),
                        cfg("agent.ai.role-budget.selector", "120"),
                        cfg("agent.ai.role-budget.", "9"),
                        cfg("search.merchant-feed.x", "1")));
        when(usage.overview(List.of("b2b-chat", "selector")))
                .thenReturn(new MonthOverview(
                        "2026-11",
                        true,
                        new BigDecimal("61.20"),
                        new BigDecimal("200"),
                        false,
                        List.of(
                                new RoleUsage("b2b-chat", new BigDecimal("50"), new BigDecimal("50"), true),
                                new RoleUsage("cs", new BigDecimal("1.20"), null, false),
                                new RoleUsage("selector", new BigDecimal("10"), new BigDecimal("120"), false))));

        AiUsageAdminController.AgentAiUsage r = controller.get();

        verify(usage).overview(List.of("b2b-chat", "selector"));
        assertThat(r.month()).isEqualTo("2026-11");
        assertThat(r.aiEnabled()).isTrue();
        assertThat(r.spentUsd()).isEqualByComparingTo("61.20");
        assertThat(r.budgetUsd()).isEqualByComparingTo("200");
        assertThat(r.exhausted()).isFalse();
        assertThat(r.roles())
                .extracting(AiUsageAdminController.AgentAiRoleUsage::role)
                .containsExactly("b2b-chat", "cs", "selector");
        assertThat(r.roles().get(0).exhausted()).isTrue();
        assertThat(r.roles().get(1).limitUsd()).isNull();
    }
}
