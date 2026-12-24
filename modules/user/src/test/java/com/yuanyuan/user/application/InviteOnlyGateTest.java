package com.yuanyuan.user.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.infrastructure.UserMapper;
import com.yuanyuan.user.infrastructure.UserRow;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** 邀约内测（cn-#108）：缺省关闭；打开后只有名单里的手机号能注册和下单。单元测试不经 Spring，站点取美国站缺省值，号码带国家码。 */
class InviteOnlyGateTest {

    static final String INVITED = "+8613800138000";
    static final String OTHER = "+8613800138001";

    final Map<String, String> settings = new HashMap<>();
    final UserMapper users = mock(UserMapper.class);
    final InviteOnlyGate gate = new InviteOnlyGate(key -> Optional.ofNullable(settings.get(key)), users);

    void open() {
        settings.put(InviteOnlyGate.ENABLED_KEY, "true");
        settings.put(InviteOnlyGate.PHONES_KEY, "oops, " + INVITED + "；+8613900139000");
        settings.put(InviteOnlyGate.NOTICE_KEY, " 内测公告 ");
    }

    void user(long id, String phone) {
        UserRow u = new UserRow();
        u.id = id;
        u.phone = phone;
        when(users.selectById(id)).thenReturn(u);
    }

    @Test
    void offByDefaultNothingChanges() {
        settings.put(InviteOnlyGate.NOTICE_KEY, "内测公告");
        assertThatCode(() -> gate.requireSignUp(OTHER)).doesNotThrowAnyException();
        assertThatCode(() -> gate.requireSignUp(null)).doesNotThrowAnyException();
        assertThat(gate.canOrder(7)).isTrue();
        assertThat(gate.notice()).isEmpty();
    }

    @Test
    void onlyInvitedPhonesSignUp() {
        open();
        assertThatCode(() -> gate.requireSignUp(INVITED)).doesNotThrowAnyException();
        assertThatCode(() -> gate.requireSignUp("+8613900139000")).doesNotThrowAnyException();
        for (String refused : new String[] {OTHER, null}) {
            assertThatThrownBy(() -> gate.requireSignUp(refused))
                    .isInstanceOfSatisfying(
                            BizException.class, e -> assertThat(e.code()).isEqualTo(UserError.AUTH_INVITE_ONLY.code()));
        }
        assertThat(gate.notice()).contains("内测公告");
    }

    @Test
    void onlyInvitedAccountsOrder() {
        open();
        user(1, INVITED);
        user(2, OTHER);
        user(3, null);
        assertThat(gate.canOrder(1)).isTrue();
        assertThat(gate.canOrder(2)).isFalse();
        assertThat(gate.canOrder(3)).isFalse();
        assertThat(gate.canOrder(404)).isFalse();
    }

    @Test
    void anEmptyListInvitesNobody() {
        settings.put(InviteOnlyGate.ENABLED_KEY, "true");
        assertThatThrownBy(() -> gate.requireSignUp(INVITED)).isInstanceOf(BizException.class);
        assertThat(gate.notice()).isEmpty();
    }
}
