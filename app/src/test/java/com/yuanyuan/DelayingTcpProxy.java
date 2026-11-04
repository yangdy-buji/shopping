package com.yuanyuan;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;

/**
 * 测试用 TCP 代理：{@link #open(String, int)} 前连接被拒，之后转发到目标，服务端方向的每段数据延迟 {@link #delayMillis}。
 * 用来模拟 Redis 启动慢 / 连不上（2026-11-04 dev worker 崩溃的场景）。
 */
final class DelayingTcpProxy implements AutoCloseable {

    final int port;
    volatile long delayMillis;
    private volatile ServerSocket server;

    DelayingTcpProxy() throws IOException {
        try (ServerSocket probe = new ServerSocket(0)) {
            port = probe.getLocalPort();
        }
    }

    void open(String targetHost, int targetPort) throws IOException {
        ServerSocket s = new ServerSocket(port, 64, InetAddress.getLoopbackAddress());
        server = s;
        Thread.ofVirtual().start(() -> {
            while (!s.isClosed()) {
                try {
                    Socket client = s.accept();
                    Socket target = new Socket(targetHost, targetPort);
                    Thread.ofVirtual().start(() -> pump(client, target, 0));
                    Thread.ofVirtual().start(() -> pump(target, client, delayMillis));
                } catch (IOException e) {
                    return;
                }
            }
        });
    }

    private static void pump(Socket from, Socket to, long delay) {
        byte[] buf = new byte[8192];
        try (from;
                to;
                InputStream in = from.getInputStream();
                OutputStream out = to.getOutputStream()) {
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (delay > 0) {
                    Thread.sleep(delay);
                }
                out.write(buf, 0, n);
                out.flush();
            }
        } catch (IOException e) {
            // 一端断开
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() throws IOException {
        if (server != null) {
            server.close();
        }
    }
}
