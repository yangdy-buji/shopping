package com.yuanyuan.spi.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.bmf.BmfInvoker;
import com.yuanyuan.bmf.spec.BizCodeHierarchy;
import com.yuanyuan.bmf.spec.BizInstance;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.BizIdentity;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SpiRuntimeConfigurationTest {

    static final List<String> PRESET = List.of(
            "2c",
            "vsmall.2c",
            "self.vsmall.2c",
            "dropship.self.vsmall.2c",
            "voucher.self.vsmall.2c",
            "credential.self.vsmall.2c");

    @Test
    void invokerAndGuardShareTheInstanceSwitches() {
        SpiRuntimeProperties p = new SpiRuntimeProperties();
        p.setTimeoutMs(Map.of("com.x.Ext#run", 250L));
        Map<String, String> params = SpiRuntimeConfiguration.invokerParameters(p);
        assertThat(params)
                .containsEntry("bizCodeHierarchy", "domain")
                .containsEntry("scenarioFallback", "true")
                .containsEntry("invocationTimeoutMillis", "100")
                .containsEntry("invocationTimeoutMillis.com.x.Ext#run", "250")
                .containsEntry("maxConcurrentPerPlugin", "64")
                .containsEntry("wrapInvocationErrors", "true")
                .containsEntry("selectionCache", "true")
                .doesNotContainKeys("scriptEnabled", "useTransmittableThreadLocal");
    }

    @Test
    void processLevelParametersUseTheDomainHierarchyAndKeepExistingValues() {
        org.springframework.util.LinkedMultiValueMap<String, String> before =
                new org.springframework.util.LinkedMultiValueMap<>();
        before.add("someOther", "kept");
        BmfInvoker.setParameters(before);
        SpiRuntimeConfiguration.applyProcessParameters();
        assertThat(BmfInvoker.getParameters().getFirst("bizCodeHierarchy")).isEqualTo("domain");
        assertThat(BmfInvoker.getParameters().getFirst("pluginLoadIsolation")).isEqualTo("true");
        assertThat(BmfInvoker.getParameters().getFirst("someOther")).isEqualTo("kept");
        // 无参 getParent() 读进程级参数：与 shop-spi-base 的 BizIdentity.parent() 一致
        BizInstance instance = SpiBizInstance.of(BizContext.of("dropship.self.vsmall.2c"));
        assertThat(instance.getParent().getBizInstanceId().getBizCode()).isEqualTo("self.vsmall.2c");
    }

    @Test
    void bmfDomainHierarchyAgreesWithBizIdentityOnThePresetIdentities() {
        for (String code : PRESET) {
            String expected =
                    BizIdentity.of(code).parent().map(BizIdentity::code).orElse(null);
            assertThat(BizCodeHierarchy.DOMAIN.parentOf(code)).as(code).isEqualTo(expected);
        }
    }

    @Test
    void timeoutsMustBePositive() {
        SpiRuntimeProperties p = new SpiRuntimeProperties();
        SpiRuntimeConfiguration.validate(p);
        p.setProviderTimeoutMs(0);
        assertThatThrownBy(() -> SpiRuntimeConfiguration.validate(p)).isInstanceOf(IllegalArgumentException.class);
        SpiRuntimeProperties q = new SpiRuntimeProperties();
        q.setTimeoutMs(Map.of("a#b", 0L));
        assertThatThrownBy(() -> SpiRuntimeConfiguration.validate(q)).hasMessageContaining("a#b");
    }

    @Test
    void sharedPackagesListValueObjectsByClassAndAcceptExtras() {
        SpiRuntimeProperties p = new SpiRuntimeProperties();
        p.setSharedPackages(List.of(" com.yuanyuan.common.Address ", ""));
        assertThat(p.effectiveSharedPackages())
                .containsExactly(
                        "com.yuanyuan.spi",
                        "com.yuanyuan.common.Money",
                        "com.yuanyuan.common.Quantity",
                        "com.yuanyuan.common.model",
                        "com.yuanyuan.common.Address")
                .doesNotContain("com.yuanyuan.common");
    }
}
