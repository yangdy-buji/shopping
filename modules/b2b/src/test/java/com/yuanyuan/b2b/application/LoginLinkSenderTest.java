package com.yuanyuan.b2b.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.b2b.infrastructure.ContactRepository;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** 登录链接的后台发送：请求线程从不等待，满了就丢。 */
class LoginLinkSenderTest {

    final ContactRepository repo = mock(ContactRepository.class);
    final ContactTokens tokens = mock(ContactTokens.class);

    LoginLinkSender sender(int threads, int queue) {
        return new LoginLinkSender(repo, tokens, mock(B2bSecrets.class), mock(B2bMails.class), threads, queue);
    }

    @Test
    void whenFullRequestsAreDroppedWithoutWaiting() throws Exception {
        when(tokens.linkable()).thenReturn(true);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(repo.findByEmailHash(any())).thenAnswer(i -> {
            started.countDown();
            release.await();
            return Optional.empty();
        });
        LoginLinkSender s = sender(1, 1);
        s.send("running", "en");
        assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();
        s.send("queued", "en");
        s.send("dropped", "en");
        release.countDown();
        verify(repo, timeout(10_000)).findByEmailHash("queued");
        s.destroy();
        verify(repo, never()).findByEmailHash("dropped");
    }

    @Test
    void withoutASiteUrlNothingIsIssued() throws Exception {
        CountDownLatch asked = new CountDownLatch(1);
        when(tokens.linkable()).thenAnswer(i -> {
            asked.countDown();
            return false;
        });
        LoginLinkSender s = sender(1, 1);
        s.send("h", "en");
        assertThat(asked.await(10, TimeUnit.SECONDS)).isTrue();
        s.destroy();
        verify(repo, never()).findByEmailHash(any());
        verify(tokens, never()).issueLogin(org.mockito.ArgumentMatchers.anyLong());
    }
}
