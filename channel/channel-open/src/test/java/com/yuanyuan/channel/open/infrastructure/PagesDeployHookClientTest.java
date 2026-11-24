package com.yuanyuan.channel.open.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import com.sun.net.httpserver.HttpServer;
import com.yuanyuan.channel.open.api.SiteDeployApi;
import com.yuanyuan.channel.open.api.SiteDeployApi.DeployTriggerResult;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

/** Pages 部署钩子：地址等同密钥，日志、返回值与异常里都不能出现（本地桩服务，不访问外部网络）。 */
class PagesDeployHookClientTest {

    static final String SECRET = "deploy_hooks/7f3a-very-secret-id";

    HttpServer server;
    volatile int status = 200;
    volatile long delayMs;
    final AtomicInteger calls = new AtomicInteger();
    final AtomicReference<String> method = new AtomicReference<>();
    String url;

    final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    final Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            calls.incrementAndGet();
            method.set(ex.getRequestMethod());
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            byte[] b = ("{\"url\":\"" + SECRET + "\"}").getBytes();
            if (status / 100 == 3) {
                ex.getResponseHeaders().add("Location", "/elsewhere");
            }
            ex.sendResponseHeaders(status, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
        url = "http://127.0.0.1:" + server.getAddress().getPort() + "/" + SECRET;
        appender.start();
        root.addAppender(appender);
    }

    @AfterEach
    void stop() {
        root.detachAppender(appender);
        server.stop(0);
    }

    private static PagesDeployHookClient client(String hook) {
        return new PagesDeployHookClient(hook, Duration.ofMillis(500), Duration.ofMillis(800));
    }

    @Test
    void postsOnceAndAccepts() {
        PagesDeployHookClient c = client(url);
        assertThat(c.configured(SiteDeployApi.VOYAGESEEK)).isTrue();
        DeployTriggerResult r = c.trigger(SiteDeployApi.VOYAGESEEK);
        assertThat(r.accepted()).isTrue();
        assertThat(calls).hasValue(1);
        assertThat(method).hasValue("POST");
    }

    @Test
    void onlyKnownSite() {
        PagesDeployHookClient c = client(url);
        for (String site : new String[] {"other", "", null, "VOYAGESEEK"}) {
            assertThat(c.configured(site)).isFalse();
            assertThat(c.trigger(site).accepted()).isFalse();
        }
        assertThat(calls).hasValue(0);
    }

    @Test
    void notConfigured() {
        for (String hook :
                new String[] {null, "", " ", "not a url with deploy_hooks", "ftp://x/y", "http://example.com/x"}) {
            PagesDeployHookClient c = client(hook);
            assertThat(c.configured(SiteDeployApi.VOYAGESEEK))
                    .as(String.valueOf(hook))
                    .isFalse();
            assertThat(c.trigger(SiteDeployApi.VOYAGESEEK)).isEqualTo(new DeployTriggerResult(false, "not-configured"));
        }
        assertThat(client("https://api.example.com/x").configured(SiteDeployApi.VOYAGESEEK))
                .isTrue();
    }

    @Test
    void errorStatusAndRedirectAreNotAccepted() {
        for (int s : new int[] {404, 500, 302}) {
            status = s;
            DeployTriggerResult r = client(url).trigger(SiteDeployApi.VOYAGESEEK);
            assertThat(r).isEqualTo(new DeployTriggerResult(false, "http-" + s));
        }
        // 不跟随重定向
        assertThat(calls).hasValue(3);
    }

    @Test
    void hookUrlNeverLogged() throws Exception {
        ((Logger) LoggerFactory.getLogger("com.yuanyuan")).setLevel(ch.qos.logback.classic.Level.DEBUG);
        StringBuilder seen = new StringBuilder();
        seen.append(client(url).trigger(SiteDeployApi.VOYAGESEEK));
        status = 500;
        seen.append(client(url).trigger(SiteDeployApi.VOYAGESEEK));
        delayMs = 2000;
        DeployTriggerResult slow = client(url).trigger(SiteDeployApi.VOYAGESEEK);
        assertThat(slow).isEqualTo(new DeployTriggerResult(false, "timeout"));
        int closed;
        try (ServerSocket s = new ServerSocket(0)) {
            closed = s.getLocalPort();
        }
        DeployTriggerResult refused =
                client("http://127.0.0.1:" + closed + "/" + SECRET).trigger(SiteDeployApi.VOYAGESEEK);
        assertThat(refused).isEqualTo(new DeployTriggerResult(false, "unreachable"));
        seen.append(slow).append(refused);
        PagesDeployHookClient malformed = client("https://bad host/" + SECRET);
        seen.append(malformed.trigger(SiteDeployApi.VOYAGESEEK)).append(malformed);
        for (ILoggingEvent e : appender.list) {
            seen.append(e.getFormattedMessage()).append('\n');
            if (e.getThrowableProxy() != null) {
                seen.append(ThrowableProxyUtil.asString(e.getThrowableProxy()));
            }
        }
        assertThat(seen.toString()).doesNotContain(SECRET).doesNotContain("very-secret");
        assertThat(appender.list).as("failures are still logged").isNotEmpty();
    }
}
