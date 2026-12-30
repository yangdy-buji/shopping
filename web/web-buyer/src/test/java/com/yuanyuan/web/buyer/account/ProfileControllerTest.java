package com.yuanyuan.web.buyer.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.user.api.BuyerApi;
import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import tools.jackson.databind.ObjectMapper;

/** 账户资料（变更 iteration-5 #705）：保存后当前会话显示名随之更新。 */
class ProfileControllerTest {

    static final Instant NOW = Instant.parse("2026-11-11T00:00:00Z");
    final BuyerApi buyers = mock(BuyerApi.class);
    final ProfileController controller = new ProfileController(buyers);

    static MockHttpServletRequest buyer() {
        MockHttpServletRequest http = new MockHttpServletRequest();
        http.getSession(true)
                .setAttribute(
                        Auth.PRINCIPAL_ATTR,
                        new SessionPrincipal(SessionPrincipal.BUYER, 42L, null, "ann", Set.of(), NOW, NOW, 1L));
        return http;
    }

    static ProfileController.ProfileUpdateRequest request(String json) {
        return new ObjectMapper().readValue(json, ProfileController.ProfileUpdateRequest.class);
    }

    @Test
    void omittedAvatarStaysWhileNullOrEmptyClearsIt() {
        assertThat(request("{\"nickname\":\"Ann\"}").getAvatarUrl()).isNull();
        assertThat(request("{\"avatarUrl\":null}").getAvatarUrl()).isEmpty();
        assertThat(request("{\"avatarUrl\":\"\"}").getAvatarUrl()).isEmpty();
        assertThat(request("{\"avatarUrl\":\"k\"}").getAvatarUrl()).isEqualTo("k");
    }

    @Test
    void avatarIsReturnedOrEmpty() {
        when(buyers.getBuyer(42L)).thenReturn(new BuyerApi.BuyerView(42L, null, "小安", "NORMAL"));
        assertThat(controller.get(buyer()).avatarUrl()).isEmpty();
        when(buyers.getBuyer(42L))
                .thenReturn(new BuyerApi.BuyerView(42L, null, "小安", "NORMAL", null, "https://s/assets/avatar/a.jpg"));
        assertThat(controller.get(buyer()).avatarUrl()).isEqualTo("https://s/assets/avatar/a.jpg");
    }

    @Test
    void getReturnsOwnProfile() {
        when(buyers.getBuyer(42L)).thenReturn(new BuyerApi.BuyerView(42L, "ann@example.com", null, "NORMAL"));
        var r = controller.get(buyer());
        assertThat(r.userId()).isEqualTo("42");
        assertThat(r.email()).isEqualTo("ann@example.com");
        assertThat(r.nickname()).isNull();
        assertThat(r.phoneMasked()).isNull();
    }

    @Test
    void getReturnsTheMaskedPhoneGivenByTheUserModule() {
        when(buyers.getBuyer(42L)).thenReturn(new BuyerApi.BuyerView(42L, null, "小安", "NORMAL", "138****5678"));
        assertThat(controller.get(buyer()).phoneMasked()).isEqualTo("138****5678");
    }

    @Test
    void updateSendsOnlyTheNicknameAndRebindsTheSessionDisplayName() {
        when(buyers.updateProfile(eq(42L), any()))
                .thenReturn(new BuyerApi.BuyerView(42L, "ann@example.com", "Ann Lee", "NORMAL"));
        MockHttpServletRequest http = buyer();
        var r = controller.update(request("{\"nickname\":\" Ann Lee \"}"), http);
        assertThat(r.nickname()).isEqualTo("Ann Lee");
        ArgumentCaptor<BuyerApi.UpdateProfileCommand> c = ArgumentCaptor.forClass(BuyerApi.UpdateProfileCommand.class);
        verify(buyers).updateProfile(eq(42L), c.capture());
        assertThat(c.getValue().nickname()).isEqualTo(" Ann Lee ");
        assertThat(c.getValue().avatarUrl()).isNull();
        assertThat(Auth.current(http).orElseThrow().displayName()).isEqualTo("Ann Lee");

        // 显示名未变时不重写会话；空请求体按空昵称交给用户模块校验
        when(buyers.updateProfile(eq(42L), any()))
                .thenReturn(new BuyerApi.BuyerView(42L, "ann@example.com", "Ann Lee", "NORMAL"));
        assertThat(controller.update(null, http).nickname()).isEqualTo("Ann Lee");
    }
}
