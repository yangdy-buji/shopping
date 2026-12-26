package com.yuanyuan.user.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.config.api.ExtDefinitionQueryApi;
import com.yuanyuan.config.api.ExtDefinitionView;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.api.UserTagApi.UserTagCommand;
import com.yuanyuan.user.infrastructure.UserMapper;
import com.yuanyuan.user.infrastructure.UserRow;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/** 会员标的写入校验（变更 iteration-5 #1056）；读写库的部分见 TradeChainIntegrationTest。 */
class UserTagServiceTest {

    static final Instant NOW = Instant.parse("2026-12-26T00:00:00Z");

    final JdbcClient jdbc = mock(JdbcClient.class);
    final UserMapper users = mock(UserMapper.class);
    final ExtDefinitionQueryApi defs = mock(ExtDefinitionQueryApi.class);
    final UserTagService service = new UserTagService(jdbc, users, defs, () -> 1L, Clock.fixed(NOW, ZoneOffset.UTC));

    static ExtDefinitionView def(Set<String> targets, Set<String> writers, String status) {
        return new ExtDefinitionView(
                "plat.x",
                "PLATFORM",
                0,
                "TAG",
                "BOOL",
                List.of(),
                targets,
                writers,
                false,
                true,
                List.of(),
                Map.of(),
                false,
                null,
                status,
                1,
                null,
                null,
                0,
                null);
    }

    void user(String status) {
        UserRow u = new UserRow();
        u.status = status;
        when(users.selectById(5L)).thenReturn(u);
    }

    void rejected(ExtDefinitionView d, Instant expireAt) {
        when(defs.find("plat.x")).thenReturn(Optional.ofNullable(d));
        assertThatThrownBy(() -> service.tag(new UserTagCommand(5, "plat.x", null, expireAt, 1)))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.errorCode()).isEqualTo(UserError.USER_TAG_NOT_ALLOWED));
    }

    @Test
    void onlyActiveMemberTagsWritableByOpsWithAFutureExpiry() {
        user("NORMAL");
        rejected(null, null);
        rejected(def(Set.of("USER"), Set.of("OPS"), "DEPRECATED"), null);
        rejected(def(Set.of("OFFER"), Set.of("OPS"), "ACTIVE"), null);
        rejected(def(Set.of("USER"), Set.of("SYSTEM"), "ACTIVE"), null);
        rejected(def(Set.of("USER"), Set.of("OPS"), "ACTIVE"), NOW);
        verifyNoInteractions(jdbc);
    }

    @Test
    void missingOrClosedMembersCannotBeTagged() {
        UserTagCommand cmd = new UserTagCommand(5, "plat.x", null, null, 1);
        assertThatThrownBy(() -> service.tag(cmd))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.errorCode()).isEqualTo(CommonError.COMMON_NOT_FOUND));
        user("CLOSED");
        assertThatThrownBy(() -> service.tag(cmd)).isInstanceOf(BizException.class);
    }

    @Test
    void guestsHaveNoTags() {
        assertThat(service.activeCodes(null)).isEmpty();
        verifyNoInteractions(jdbc);
    }
}
