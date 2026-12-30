package com.yuanyuan.user.application;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.yuanyuan.user.infrastructure.BuyerPasswordStore;
import com.yuanyuan.user.infrastructure.PasswordHasher;
import com.yuanyuan.user.infrastructure.RedisRateLimiter;
import java.time.Clock;
import org.junit.jupiter.api.Test;

/** 测试账号只能用 142 号段（cn-#157）：这个命令不能拿来改真实买家的密码。新建与重设见 CnSiteIntegrationTest。 */
class TestAccountServiceTest {

    @Test
    void refusesNumbersThatCanBelongToRealPeople() {
        UserAccounts accounts = mock(UserAccounts.class);
        BuyerPasswordStore store = mock(BuyerPasswordStore.class);
        TestAccountService svc = new TestAccountService(
                accounts,
                store,
                mock(PasswordHasher.class),
                mock(LoginSessions.class),
                mock(RedisRateLimiter.class),
                Clock.systemUTC());
        assertThatThrownBy(() -> svc.save("+8613800138000", "x7k9m2p4", "t1", "p1"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> svc.save(null, "x7k9m2p4", "t1", "p1")).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(accounts, store);
    }
}
