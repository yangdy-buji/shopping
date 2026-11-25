package com.yuanyuan.app.b2b;

import java.io.UncheckedIOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/** 测试用 SSE 客户端：后台线程按行读，拼成事件放进队列；流正常结束放 {@link #END}，异常断开放 {@link #BROKEN}。 */
final class SseClient implements AutoCloseable {

    record Event(String name, String id, String data) {}

    static final Event END = new Event("(end)", null, null);
    static final Event BROKEN = new Event("(broken)", null, null);

    final HttpResponse<Stream<String>> response;
    final LinkedBlockingQueue<Event> events = new LinkedBlockingQueue<>();

    private SseClient(HttpResponse<Stream<String>> response) {
        this.response = response;
        Thread.ofVirtual().start(this::read);
    }

    static SseClient open(HttpClient http, HttpRequest request) throws Exception {
        return new SseClient(http.send(request, HttpResponse.BodyHandlers.ofLines()));
    }

    private void read() {
        try {
            Map<String, String> fields = new LinkedHashMap<>();
            response.body().forEach(line -> {
                if (line.isEmpty()) {
                    if (!fields.isEmpty()) {
                        events.add(new Event(fields.get("event"), fields.get("id"), fields.get("data")));
                        fields.clear();
                    }
                    return;
                }
                int i = line.indexOf(':');
                if (i > 0) {
                    fields.merge(line.substring(0, i), line.substring(i + 1).strip(), (a, b) -> a + "\n" + b);
                }
            });
            // 最后一个事件没有以空行结束：流里混进了别的内容（例如错误体）
            events.add(fields.isEmpty() ? END : BROKEN);
        } catch (UncheckedIOException e) {
            events.add(BROKEN);
        }
    }

    Event next() throws InterruptedException {
        return events.poll(15, TimeUnit.SECONDS);
    }

    /** 跳过别的事件直到这一种（或流结束）。 */
    Event next(String name) throws InterruptedException {
        for (Event e = next(); e != null; e = next()) {
            if (e.name().equals(name) || e == END || e == BROKEN) {
                return e;
            }
        }
        return null;
    }

    @Override
    public void close() {
        response.body().close();
    }
}
