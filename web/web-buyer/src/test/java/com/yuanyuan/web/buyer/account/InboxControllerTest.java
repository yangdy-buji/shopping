package com.yuanyuan.web.buyer.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.notification.api.InboxApi;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

/** 消息中心按分类筛选与单条详情（cn-#56）。 */
class InboxControllerTest {

    static final Instant NOW = Instant.parse("2026-12-07T00:00:00Z");
    final InboxApi inbox = mock(InboxApi.class);
    final InboxController controller = new InboxController(inbox);

    static MockHttpServletRequest buyer() {
        MockHttpServletRequest http = new MockHttpServletRequest();
        http.getSession(true)
                .setAttribute(
                        Auth.PRINCIPAL_ATTR,
                        new SessionPrincipal(SessionPrincipal.BUYER, 42L, null, "ann", Set.of(), NOW, NOW, 1L));
        return http;
    }

    static InboxApi.InboxMessageView message() {
        return new InboxApi.InboxMessageView(9L, "MARKETING", "Title", "Body", "/account/coupons", NOW, false);
    }

    @Test
    void listPassesTheCategoryAndTreatsBlankAsNoFilter() {
        when(inbox.list(eq("BUYER"), eq(42L), eq(false), any(), any()))
                .thenReturn(new PageResult<>(List.of(message()), 1, 1, 20));
        var body = controller.list(false, "MARKETING", 1, 20, buyer()).getBody();
        assertThat(body.items()).singleElement().satisfies(i -> {
            assertThat(i.id()).isEqualTo("9");
            assertThat(i.category()).isEqualTo("MARKETING");
        });
        verify(inbox).list(eq("BUYER"), eq(42L), eq(false), eq("MARKETING"), any());

        controller.list(false, " ", 1, 20, buyer());
        verify(inbox).list(eq("BUYER"), eq(42L), eq(false), isNull(), any());
    }

    @Test
    void unknownCategoryIsRejectedBeforeReachingTheModule() {
        assertThatThrownBy(() -> controller.list(false, "OPS", 1, 20, buyer()))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.errorCode()).isEqualTo(CommonError.COMMON_INVALID_ARGUMENT));
        assertThatThrownBy(() -> controller.unread("transactional", buyer())).isInstanceOf(BizException.class);
        verifyNoInteractions(inbox);
    }

    @Test
    void unreadCountCanBeScopedToACategory() {
        when(inbox.unreadCount("BUYER", 42L, "TRANSACTIONAL")).thenReturn(3L);
        when(inbox.unreadCount("BUYER", 42L, null)).thenReturn(5L);
        assertThat(controller.unread("TRANSACTIONAL", buyer()).getBody().unread())
                .isEqualTo(3);
        assertThat(controller.unread(null, buyer()).getBody().unread()).isEqualTo(5);
    }

    @Test
    void getReturnsOwnMessageAndHidesOthersAsNotFound() {
        when(inbox.get("BUYER", 42L, 9L)).thenReturn(Optional.of(message()));
        when(inbox.get("BUYER", 42L, 10L)).thenReturn(Optional.empty());
        assertThat(controller.get("9", buyer()).getBody().title()).isEqualTo("Title");
        assertThatThrownBy(() -> controller.get("10", buyer()))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.errorCode()).isEqualTo(CommonError.COMMON_NOT_FOUND));
        assertThatThrownBy(() -> controller.get("abc", buyer()))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.errorCode()).isEqualTo(CommonError.COMMON_NOT_FOUND));
    }
}
