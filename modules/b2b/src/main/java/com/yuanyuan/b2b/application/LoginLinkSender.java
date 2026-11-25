package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.infrastructure.ContactRepository;
import com.yuanyuan.b2b.infrastructure.ContactRepository.ContactRow;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 后台线程里查联系人、签发令牌、发登录链接。不经事件：令牌原文不能落到事件发布登记表。进程退出丢了就由买家再点一次。
 * 用 sendNow（B2B_LOGIN_LINK 只试一次、不重投：过期的链接没有意义）。自己的有界线程池，不与事件监听器抢执行器；队列满了丢弃（买家可再点），
 * 免得有人大量请求时任务无限堆积。
 */
@Component
class LoginLinkSender implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(LoginLinkSender.class);
    private static final int THREADS = 4;
    private static final int QUEUE = 200;

    private final ContactRepository repo;
    private final ContactTokens tokens;
    private final B2bSecrets secrets;
    private final B2bMails mails;
    private final ThreadPoolExecutor pool;

    @Autowired
    LoginLinkSender(ContactRepository repo, ContactTokens tokens, B2bSecrets secrets, B2bMails mails) {
        this(repo, tokens, secrets, mails, THREADS, QUEUE);
    }

    LoginLinkSender(
            ContactRepository repo, ContactTokens tokens, B2bSecrets secrets, B2bMails mails, int threads, int queue) {
        this.repo = repo;
        this.tokens = tokens;
        this.secrets = secrets;
        this.mails = mails;
        this.pool = new ThreadPoolExecutor(
                threads,
                threads,
                60,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(queue),
                Thread.ofPlatform().name("b2b-login-link-", 0).daemon().factory());
        this.pool.allowCoreThreadTimeOut(true);
    }

    /** 立即返回，不查库。 */
    void send(String emailHash, String language) {
        try {
            pool.execute(() -> deliver(emailHash, language));
        } catch (RejectedExecutionException e) {
            log.warn("b2b login link dropped: sender is full");
        }
    }

    private void deliver(String emailHash, String language) {
        try {
            if (!tokens.linkable()) {
                log.warn("b2b login link not sent: shop.b2b.public-url and shop.b2b.site-url are empty");
                return;
            }
            ContactRow c = repo.findByEmailHash(emailHash).orElse(null);
            if (c == null) {
                return;
            }
            ContactTokens.Issued issued = tokens.issueLogin(c.id()).orElse(null);
            if (issued == null) {
                return;
            }
            String email = secrets.decrypt(issued.emailCipher());
            if (!secrets.emailHash(email).equals(emailHash)) {
                // 查到之后邮箱被更正了：要链接的是旧邮箱，不发
                return;
            }
            mails.loginLink(c.id(), email, language, issued.id(), tokens.link(issued.token(), language));
        } catch (RuntimeException e) {
            log.warn("b2b login link not sent: cause={}", e.getClass().getSimpleName());
        }
    }

    @Override
    public void destroy() {
        pool.shutdownNow();
    }
}
