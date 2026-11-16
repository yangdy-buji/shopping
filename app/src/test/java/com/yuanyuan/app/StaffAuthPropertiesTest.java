package com.yuanyuan.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.user.api.PassportProperties;
import com.yuanyuan.user.api.StaffAuthProperties;
import com.yuanyuan.user.api.StaffAuthProperties.StaffMode;
import com.yuanyuan.web.admin.auth.StaffAuthConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** 员工认证模式开关与 Passport 配置（变更 5-#785）：默认本地账号；PASSPORT 模式缺发行方时启动失败。 */
class StaffAuthPropertiesTest {

    private final ApplicationContextRunner runner =
            new ApplicationContextRunner().withUserConfiguration(StaffAuthConfiguration.class);

    @Test
    void defaultsToLocalModeWithBreakGlassOff() {
        runner.run(ctx -> {
            assertThat(ctx).hasNotFailed();
            StaffAuthProperties p = ctx.getBean(StaffAuthProperties.class);
            assertThat(p.staffMode()).isEqualTo(StaffMode.LOCAL);
            assertThat(p.breakGlass().isEnabled()).isFalse();
            assertThat(p.breakGlass().getNotify()).isEmpty();
            assertThat(ctx.getBean(PassportProperties.class).catalogSync()).isFalse();
        });
    }

    @Test
    void bindsBreakGlassNotifyList() {
        runner.withPropertyValues(
                        "shop.auth.break-glass.enabled=true", "shop.auth.break-glass.notify=a@x.test, b@x.test")
                .run(ctx -> {
                    StaffAuthProperties p = ctx.getBean(StaffAuthProperties.class);
                    assertThat(p.breakGlass().isEnabled()).isTrue();
                    assertThat(p.breakGlass().getNotify()).containsExactly("a@x.test", "b@x.test");
                });
    }

    @Test
    void passportModeWithoutIssuerFailsStartupWithClearMessage() {
        runner.withPropertyValues("shop.auth.staff-mode=PASSPORT").run(ctx -> {
            assertThat(ctx).hasFailed();
            assertThat(ctx.getStartupFailure()).rootCause().hasMessageContaining("shop.passport.issuer");
        });
        runner.withPropertyValues("shop.auth.staff-mode=PASSPORT", "shop.passport.issuer=  ")
                .run(ctx -> {
                    assertThat(ctx).hasFailed();
                });
    }

    @Test
    void passportModeWithoutClientCredentialsFailsStartup() {
        // M8：缺 client-id / client-secret 时启动能过、却在每次登录与对账时失败；改为启动即失败
        runner.withPropertyValues(
                        "shop.auth.staff-mode=PASSPORT",
                        "shop.passport.issuer=https://passport.example.test",
                        "shop.passport.client-secret=s3cret")
                .run(ctx -> {
                    assertThat(ctx).hasFailed();
                    assertThat(ctx.getStartupFailure()).rootCause().hasMessageContaining("shop.passport.client-id");
                });
        runner.withPropertyValues(
                        "shop.auth.staff-mode=PASSPORT",
                        "shop.passport.issuer=https://passport.example.test",
                        "shop.passport.client-id=shopping-admin",
                        "shop.passport.client-secret= ")
                .run(ctx -> {
                    assertThat(ctx).hasFailed();
                    assertThat(ctx.getStartupFailure()).rootCause().hasMessageContaining("shop.passport.client-secret");
                });
    }

    @Test
    void passportModeWithIssuerStarts() {
        runner.withPropertyValues(
                        "shop.auth.staff-mode=PASSPORT",
                        "shop.passport.issuer=https://passport.example.test",
                        "shop.passport.client-id=shopping-admin",
                        "shop.passport.client-secret=s3cret")
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    assertThat(ctx.getBean(PassportProperties.class).issuer())
                            .isEqualTo("https://passport.example.test");
                });
    }

    @Test
    void localModeIgnoresMissingIssuer() {
        runner.withPropertyValues("shop.auth.staff-mode=LOCAL")
                .run(ctx -> assertThat(ctx).hasNotFailed());
    }
}
