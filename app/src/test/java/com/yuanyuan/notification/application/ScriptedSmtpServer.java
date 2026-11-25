package com.yuanyuan.notification.application;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 按脚本回码的最小 SMTP（只走 HELO / EHLO、MAIL、RCPT、DATA、QUIT）：用来走真实 JavaMail 的异常路径，Mailpit 回不了 4xx。
 * 端口固定，{@link #stop()} 后连接被拒（模拟不可达），{@link #start()} 在同一端口恢复。
 */
final class ScriptedSmtpServer {

    final int port;
    volatile int greeting = 220;
    volatile int mailFrom = 250;
    volatile int rcptTo = 250;
    volatile int dataEnd = 250;
    /** 服务器接受的邮件数。 */
    final AtomicInteger accepted = new AtomicInteger();
    /** 被接受邮件的原始内容（头与正文，逐行）。 */
    final List<List<String>> messages = new CopyOnWriteArrayList<>();

    private volatile ServerSocket server;

    ScriptedSmtpServer() throws IOException {
        try (ServerSocket probe = new ServerSocket(0)) {
            port = probe.getLocalPort();
        }
        start();
    }

    void respondNormally() {
        greeting = 220;
        mailFrom = 250;
        rcptTo = 250;
        dataEnd = 250;
    }

    void start() throws IOException {
        ServerSocket s = new ServerSocket(port, 16, InetAddress.getLoopbackAddress());
        server = s;
        Thread.ofVirtual().start(() -> {
            while (!s.isClosed()) {
                try {
                    Socket client = s.accept();
                    Thread.ofVirtual().start(() -> serve(client));
                } catch (IOException e) {
                    return;
                }
            }
        });
    }

    void stop() throws IOException {
        server.close();
    }

    private void serve(Socket client) {
        try (client;
                BufferedReader in =
                        new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
                PrintWriter out = new PrintWriter(client.getOutputStream(), true, StandardCharsets.UTF_8)) {
            reply(out, greeting);
            if (greeting >= 400) {
                return;
            }
            String line;
            while ((line = in.readLine()) != null) {
                String cmd = line.toUpperCase(Locale.ROOT);
                if (cmd.startsWith("MAIL")) {
                    reply(out, mailFrom);
                } else if (cmd.startsWith("RCPT")) {
                    reply(out, rcptTo);
                } else if (cmd.startsWith("DATA")) {
                    reply(out, 354);
                    List<String> data = new ArrayList<>();
                    while ((line = in.readLine()) != null && !".".equals(line)) {
                        data.add(line);
                    }
                    if (dataEnd < 300) {
                        messages.add(data);
                        accepted.incrementAndGet();
                    }
                    reply(out, dataEnd);
                } else if (cmd.startsWith("QUIT")) {
                    reply(out, 221);
                    return;
                } else {
                    reply(out, 250);
                }
            }
        } catch (IOException e) {
            // 客户端断开
        }
    }

    private static void reply(PrintWriter out, int code) {
        out.print(code + " scripted\r\n");
        out.flush();
    }
}
