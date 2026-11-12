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
    private final ServerSocket server;

    private volatile String targetHost;
    private volatile int targetPort;

    /**
     * 构造时就绑定端口并一直持有（原来先探测空闲端口、关掉、{@link #open} 时再绑定，中间可能被其他进程占用 → BindException，
     * 门禁并行时偶发）。{@link #open} 之前接受的连接立即以 RST 关闭，对客户端等同于连不上。
     */
    DelayingTcpProxy() throws IOException {
        ServerSocket s = new ServerSocket();
        s.setReuseAddress(true);
        s.bind(new java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 64);
        server = s;
        port = s.getLocalPort();
        Thread.ofVirtual().start(() -> {
            while (!s.isClosed()) {
                try {
                    Socket client = s.accept();
                    String host = targetHost;
                    if (host == null) {
                        client.setSoLinger(true, 0);
                        client.close();
                        continue;
                    }
                    Socket target = new Socket(host, targetPort);
                    Thread.ofVirtual().start(() -> pump(client, target, 0));
                    Thread.ofVirtual().start(() -> pump(target, client, delayMillis));
                } catch (IOException e) {
                    if (s.isClosed()) {
                        return;
                    }
                }
            }
        });
    }

    void open(String targetHost, int targetPort) {
        this.targetPort = targetPort;
        this.targetHost = targetHost;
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
        server.close();
    }
}
