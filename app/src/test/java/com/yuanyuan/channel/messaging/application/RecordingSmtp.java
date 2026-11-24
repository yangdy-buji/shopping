package com.yuanyuan.channel.messaging.application;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 按脚本回码、记下被接受邮件正文的最小 SMTP（平台 SPI 计划 M1 的 app 测试用；每个连接在线程池里处理）。
 * {@link #dropAfterData} 为真时 DATA 被接受后直接断开（不等 QUIT）。
 */
final class RecordingSmtp implements AutoCloseable {

    final int port;
    volatile int rcptTo = 250;
    volatile int dataEnd = 250;
    volatile boolean requireAuth;
    /** 为真时走完 AUTH LOGIN 并接受，账号与口令（base64）记在 {@link #commands}；否则一律 535。 */
    volatile boolean acceptAuth;

    volatile boolean dropAfterData;
    final List<List<String>> accepted = new CopyOnWriteArrayList<>();
    /** 收到的命令（不含邮件内容）：核对有没有连过来、发了什么凭证。 */
    final List<String> commands = new CopyOnWriteArrayList<>();

    private final ExecutorService pool = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "recording-smtp");
        t.setDaemon(true);
        return t;
    });
    private volatile ServerSocket server;

    RecordingSmtp() {
        try (ServerSocket probe = new ServerSocket(0, 16, InetAddress.getLoopbackAddress())) {
            port = probe.getLocalPort();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        start();
    }

    synchronized void start() {
        if (server != null && !server.isClosed()) {
            return;
        }
        try {
            ServerSocket s = new ServerSocket(port, 16, InetAddress.getLoopbackAddress());
            server = s;
            pool.execute(() -> {
                while (!s.isClosed()) {
                    try {
                        Socket c = s.accept();
                        pool.execute(() -> serve(c));
                    } catch (IOException e) {
                        return;
                    }
                }
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    synchronized void stop() {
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
            reply(out, "220 rec");
            String line;
            while ((line = in.readLine()) != null) {
                commands.add(line);
                String cmd = line.toUpperCase(Locale.ROOT);
                if (cmd.startsWith("EHLO")) {
                    reply(
                            out,
                            requireAuth ? "250-rec\r\n250 AUTH " + (acceptAuth ? "LOGIN" : "PLAIN LOGIN") : "250 rec");
                } else if (cmd.startsWith("AUTH")) {
                    if (!acceptAuth) {
                        reply(out, "535 authentication failed");
                        continue;
                    }
                    for (String challenge : List.of("VXNlcm5hbWU6", "UGFzc3dvcmQ6")) {
                        reply(out, "334 " + challenge);
                        commands.add(String.valueOf(in.readLine()));
                    }
                    reply(out, "235 ok");
                } else if (cmd.startsWith("RCPT")) {
                    reply(out, rcptTo + " rcpt");
                } else if (cmd.startsWith("DATA")) {
                    reply(out, "354 go");
                    List<String> data = new ArrayList<>();
                    while ((line = in.readLine()) != null && !".".equals(line)) {
                        data.add(line);
                    }
                    if (dataEnd < 300) {
                        accepted.add(data);
                    }
                    reply(out, dataEnd + " data");
                    if (dropAfterData && dataEnd < 300) {
                        return;
                    }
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

    private static void reply(OutputStream out, String text) throws IOException {
        out.write((text + "\r\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }
}
