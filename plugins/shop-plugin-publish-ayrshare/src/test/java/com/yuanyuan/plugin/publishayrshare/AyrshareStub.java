package com.yuanyuan.plugin.publishayrshare;

import com.yuanyuan.spi.tck.publish.PublisherBehaviorTck.Scenario;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Request;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Response;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 按 Ayrshare 形态应答的进程内替身（TCK 与单测共用）：帖子按 notes 记，故障只作用于发帖。 */
final class AyrshareStub {

    record Post(String id, String notes, String platform, String status) {}

    private static final Pattern NOTES = Pattern.compile("\"notes\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern PLATFORM = Pattern.compile("\"platforms\"\\s*:\\s*\\[\\s*\"([^\"]*)\"");

    volatile Scenario scenario = Scenario.OK;
    final List<Post> posts = new CopyOnWriteArrayList<>();
    final Map<String, String> deleted = new ConcurrentHashMap<>();

    Response respond(Request r) {
        if (!("Bearer " + AyrsharePublisherTckTest.KEY).equals(r.header("authorization"))
                || scenario == Scenario.AUTH_FAILED) {
            return error(401, 102, "API Key not valid.");
        }
        String path = r.pathOnly();
        if (r.method().equals("GET") && path.endsWith("/history")) {
            StringBuilder sb = new StringBuilder("[");
            for (int i = posts.size() - 1; i >= 0; i--) {
                Post p = posts.get(i);
                sb.append(sb.length() > 1 ? "," : "").append(view(p));
            }
            return Response.json(sb.append("]").toString());
        }
        if (r.method().equals("POST") && path.endsWith("/api/post")) {
            switch (scenario) {
                case RATE_LIMITED -> {
                    return error(429, 429, "Too many requests.").withHeader("retry-after", "5");
                }
                case SERVER_ERROR -> {
                    return error(500, 500, "Internal error.");
                }
                case NOT_LINKED -> {
                    return error(400, 156, "The account is not linked.");
                }
                case CONTENT_REJECTED -> {
                    return error(400, 230, "Post rejected by the network.");
                }
                default -> {}
            }
            String notes = group(NOTES, r.body());
            String platform = group(PLATFORM, r.body());
            Post p = new Post("ayr" + (posts.size() + 1), notes, platform, "success");
            posts.add(p);
            Response ok = Response.json(
                    "{\"status\":\"success\",\"id\":\"" + p.id() + "\",\"errors\":[],\"postIds\":[" + target(p) + "]}");
            return scenario == Scenario.READ_TIMEOUT ? ok.delayed(Duration.ofSeconds(3)) : ok;
        }
        if (r.method().equals("GET") && path.contains("/post/")) {
            String id = path.substring(path.lastIndexOf('/') + 1);
            return posts.stream()
                    .filter(p -> p.id().equals(id))
                    .findFirst()
                    .map(p -> Response.json(view(p)))
                    .orElseGet(() -> error(400, 221, "History not found."));
        }
        if (r.method().equals("DELETE") && path.endsWith("/post")) {
            for (int i = 0; i < posts.size(); i++) {
                Post p = posts.get(i);
                if (r.body().contains("\"" + p.id() + "\"")) {
                    if (p.status().equals("deleted")) {
                        return error(400, 383, "Post already deleted.");
                    }
                    posts.set(i, new Post(p.id(), p.notes(), p.platform(), "deleted"));
                    return Response.json("{\"status\":\"success\",\"id\":\"" + p.id() + "\"}");
                }
            }
            return error(400, 114, "Id not found.");
        }
        if (r.method().equals("POST") && path.endsWith("/analytics/post")) {
            return Response.json(
                    "{\"status\":\"success\",\"pinterest\":{\"id\":\"pin1\",\"analytics\":{\"impression\":120,"
                            + "\"save\":3,\"outboundClick\":7,\"pinClick\":9}}}");
        }
        if (r.method().equals("GET") && path.endsWith("/user")) {
            return Response.json(
                    "{\"activeSocialAccounts\":[\"pinterest\",\"instagram\",\"linkedin\"],\"displayNames\":["
                            + "{\"platform\":\"pinterest\",\"username\":\"vsmallshop\",\"displayName\":\"VSmall\"}]}");
        }
        return error(404, 404, "Not found.");
    }

    private static String view(Post p) {
        return "{\"id\":\"" + p.id() + "\",\"status\":\"" + p.status() + "\",\"notes\":\"" + p.notes()
                + "\",\"platforms\":[\"" + p.platform() + "\"],\"postIds\":[" + target(p) + "]}";
    }

    private static String target(Post p) {
        return "{\"status\":\"success\",\"platform\":\"" + p.platform() + "\",\"id\":\"pin-" + p.id()
                + "\",\"postUrl\":\"https://www.pinterest.com/pin/" + p.id() + "\"}";
    }

    static Response error(int status, int code, String message) {
        return Response.json(
                status,
                "{\"status\":\"error\",\"code\":" + code + ",\"message\":\"" + message
                        + "\",\"errors\":[{\"action\":\"post\"," + "\"status\":\"error\",\"code\":" + code
                        + ",\"message\":\"" + message + "\"}]}");
    }

    private static String group(Pattern p, String s) {
        Matcher m = p.matcher(s == null ? "" : s);
        return m.find() ? m.group(1) : "";
    }
}
