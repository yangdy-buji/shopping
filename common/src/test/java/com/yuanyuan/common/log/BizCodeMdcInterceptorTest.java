package com.yuanyuan.common.log;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizCoded;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.aop.support.DefaultPointcutAdvisor;
import org.springframework.aop.support.annotation.AnnotationMatchingPointcut;
import org.springframework.modulith.events.ApplicationModuleListener;

/** 事件监听入口的业务身份 MDC（平台 SPI 计划 A7，变更 platform-spi #62）。 */
class BizCodeMdcInterceptorTest {

    record Coded(String bizCode) implements BizCoded {}

    record Plain(String bizNo) {}

    static class Listener {
        final List<String> seen = new ArrayList<>();
        RuntimeException fail;

        @ApplicationModuleListener
        void on(Coded e) {
            seen.add(MDC.get(BizLogContext.MDC_KEY));
            if (fail != null) {
                throw fail;
            }
        }

        @ApplicationModuleListener
        void on(Plain e) {
            seen.add(MDC.get(BizLogContext.MDC_KEY));
        }
    }

    @AfterEach
    void clear() {
        MDC.clear();
    }

    static Listener proxy(Listener target) {
        ProxyFactory pf = new ProxyFactory(target);
        pf.setProxyTargetClass(true);
        pf.addAdvisor(new DefaultPointcutAdvisor(
                AnnotationMatchingPointcut.forMethodAnnotation(ApplicationModuleListener.class),
                new BizCodeMdcInterceptor()));
        return (Listener) pf.getProxy();
    }

    @Test
    void putsEventBizCodeDuringListenerAndRestoresAfter() {
        Listener target = new Listener();
        MDC.put(BizLogContext.MDC_KEY, "outer.2c");
        proxy(target).on(new Coded("self.vsmall.2c"));
        assertThat(target.seen).containsExactly("self.vsmall.2c");
        assertThat(MDC.get(BizLogContext.MDC_KEY)).isEqualTo("outer.2c");
    }

    @Test
    void restoresEvenWhenTheListenerThrows() {
        Listener target = new Listener();
        target.fail = new IllegalStateException("boom");
        assertThatThrownBy(() -> proxy(target).on(new Coded("voucher.self.vsmall.2c")))
                .isInstanceOf(IllegalStateException.class);
        assertThat(target.seen).containsExactly("voucher.self.vsmall.2c");
        assertThat(MDC.get(BizLogContext.MDC_KEY)).isNull();
    }

    @Test
    void emptyOrMissingBizCodeLeavesMdcUntouched() {
        Listener target = new Listener();
        proxy(target).on(new Coded(""));
        proxy(target).on(new Plain("P1"));
        assertThat(target.seen).containsExactly(null, null);
        assertThat(MDC.get(BizLogContext.MDC_KEY)).isNull();
    }

    @Test
    void scopeRestoresPreviousValueAndBlankIsNoop() {
        try (BizLogContext.Scope ignored = BizLogContext.open("vsmall.2c")) {
            assertThat(BizLogContext.current()).isEqualTo("vsmall.2c");
            try (BizLogContext.Scope inner = BizLogContext.open(" ")) {
                assertThat(BizLogContext.current()).isEqualTo("vsmall.2c");
            }
            try (BizLogContext.Scope inner = BizLogContext.open("self.vsmall.2c")) {
                assertThat(BizLogContext.current()).isEqualTo("self.vsmall.2c");
            }
            assertThat(BizLogContext.current()).isEqualTo("vsmall.2c");
        }
        assertThat(BizLogContext.current()).isNull();
    }
}
