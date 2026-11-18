package com.yuanyuan.spi.tck.messaging;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 按脚本回码、并录下会话的最小 SMTP 服务器（消息 TCK 与 SMTP 接入包的测试用；平台 SPI 计划 M1）。只走 EHLO / HELO、AUTH、MAIL、RCPT、DATA、RSET、QUIT。
 *
 * <ul>
 *   <li>每个连接在线程池里处理（{@link #slowReplies(Duration)} 的慢应答不会卡住其他连接与接受循环）；
 *   <li>{@link #stop()} 后连接被拒（模拟不可达），{@link #start()} 在同一端口恢复；
 *   <li>{@link #requireAuth(boolean)} 为真时 EHLO 声明 AUTH，AUTH 一律回 535（鉴权失败）；
 *   <li>{@link #transcript()} 记 MAIL / RCPT 命令原文、DATA 正文（每行加前缀 {@code D: }），用于线格式对比。
 * </ul>
 */
public final class SmtpStubServer implements AutoCloseable {

    /** 一封被接受的邮件：信封与 DATA 原文（不含结束的点行）。 */
    public record Mail(String mailFrom, List<String> rcptTo, List<String> data) {}

    private final int port;
    private final ExecutorService pool = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "smtp-stub");
        t.setDaemon(true);
        return t;
    });

    private volatile int greeting = 220;
    private volatile int mailFrom = 250;
    private volatile int rcptTo = 250;
    private volatile int dataEnd = 250;
    private volatile boolean requireAuth;
    private volatile Duration delay = Duration.ZERO;
    private volatile ServerSocket server;

    private final AtomicInteger connections = new AtomicInteger();
    private final List<Mail> accepted = new CopyOnWriteArrayList<>();
    private final List<String> transcript = new CopyOnWriteArrayList<>();

    public SmtpStubServer() {
        try (ServerSocket probe = new ServerSocket(0, 16, InetAddress.getLoopbackAddress())) {
            port = probe.getLocalPort();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        start();
    }

    public int port() {
        return port;
    }

    public String host() {
        return "127.0.0.1";
    }

    /** 恢复正常应答并清空记录。 */
    public SmtpStubServer reset() {
        greeting = 220;
        mailFrom = 250;
        rcptTo = 250;
        dataEnd = 250;
        requireAuth = false;
        delay = Duration.ZERO;
        accepted.clear();
        transcript.clear();
        connections.set(0);
        return this;
    }

    public SmtpStubServer greeting(int code) {
        greeting = code;
        return this;
    }

    public SmtpStubServer mailFrom(int code) {
        mailFrom = code;
        return this;
    }

    public SmtpStubServer rcptTo(int code) {
        rcptTo = code;
        return this;
    }

    /** DATA 结束（点行）之后的应答码。 */
    public SmtpStubServer dataEnd(int code) {
        dataEnd = code;
        return this;
    }

    public SmtpStubServer requireAuth(boolean required) {
        requireAuth = required;
        return this;
    }

    /** 每条应答前等待（模拟慢服务器，超时用例）。 */
    public SmtpStubServer slowReplies(Duration d) {
        delay = d;
        return this;
    }

    /** 被接受的邮件（DATA 结束回了 2xx）。 */
    public List<Mail> accepted() {
        return List.copyOf(accepted);
    }

    /** 建立过的连接数（health 不应连接服务器）。 */
    public int connections() {
        return connections.get();
    }

    /** 会话记录：{@code C: MAIL FROM:<…>}、{@code C: RCPT TO:<…>}、{@code C: DATA}、{@code D: <正文行>}、{@code C: .}。 */
    public List<String> transcript() {
        return List.copyOf(transcript);
    }

    /** 开始监听（已在监听时不做任何事）。 */
    public synchronized void start() {
        if (server != null && !server.isClosed()) {
            return;
        }
        try {
            ServerSocket s = new ServerSocket(port, 16, InetAddress.getLoopbackAddress());
            server = s;
            pool.execute(() -> {
                while (!s.isClosed()) {
                    try {
                        Socket client = s.accept();
                        connections.incrementAndGet();
                        pool.execute(() -> serve(client));
                    } catch (IOException e) {
                        return;
                    }
                }
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public synchronized void stop() {
        try {
            if (server != null) {
                server.close();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void close() {
        stop();
        pool.shutdownNow();
    }

    private void serve(Socket client) {
        try (client;
                BufferedReader in =
                        new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
                OutputStream out = client.getOutputStream()) {
            reply(out, greeting + " stub");
            if (greeting >= 400) {
                return;
            }
            String from = null;
            List<String> rcpts = new ArrayList<>();
            String line;
            while ((line = in.readLine()) != null) {
                String cmd = line.toUpperCase(Locale.ROOT);
                if (cmd.startsWith("EHLO")) {
                    reply(out, requireAuth ? "250-stub\r\n250 AUTH PLAIN LOGIN" : "250 stub");
                } else if (cmd.startsWith("AUTH")) {
                    reply(out, "535 authentication failed");
                } else if (cmd.startsWith("MAIL")) {
                    transcript.add("C: " + line);
                    from = line;
                    reply(out, mailFrom + " sender");
                } else if (cmd.startsWith("RCPT")) {
                    transcript.add("C: " + line);
                    rcpts.add(line);
                    reply(out, rcptTo + " recipient");
                } else if (cmd.startsWith("DATA")) {
                    transcript.add("C: DATA");
                    reply(out, "354 go ahead");
                    List<String> data = new ArrayList<>();
                    while ((line = in.readLine()) != null && !".".equals(line)) {
                        data.add(line);
                        transcript.add("D: " + line);
                    }
                    transcript.add("C: .");
                    int code = dataEnd;
                    if (code < 300) {
                        accepted.add(new Mail(from, List.copyOf(rcpts), List.copyOf(data)));
                    }
                    reply(out, code + " data");
                    rcpts.clear();
                } else if (cmd.startsWith("RSET")) {
                    rcpts.clear();
                    reply(out, "250 reset");
                } else if (cmd.startsWith("QUIT")) {
                    reply(out, "221 bye");
                    return;
                } else {
                    reply(out, "250 ok");
                }
            }
        } catch (IOException e) {
            // 客户端断开
        }
    }

    private void reply(OutputStream out, String text) throws IOException {
        Duration d = delay;
        if (!d.isZero()) {
            try {
                Thread.sleep(d);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        out.write((text + "\r\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }
}
