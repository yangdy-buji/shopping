package com.yuanyuan.b2b.application;

import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.yuanyuan.b2b.api.PublishFailCode;
import com.yuanyuan.b2b.domain.PublishFailure;
import com.yuanyuan.b2b.domain.SiteStorage;
import com.yuanyuan.b2b.domain.SnapshotRules;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import tools.jackson.core.JacksonException;

/** 按站点契约校验快照：JSON Schema（不取远程资源，format 当断言）与 {@link SnapshotRules}。 */
final class SnapshotValidator {

    private static final Schema SCHEMA = load();

    private SnapshotValidator() {}

    static List<String> problems(String json) {
        List<String> schema = SCHEMA
                .validate(json, InputFormat.JSON, ctx -> ctx.executionConfig(c -> c.formatAssertionsEnabled(true)))
                .stream()
                .map(e -> e.getInstanceLocation() + " " + e.getKeyword())
                .toList();
        return schema.isEmpty() ? SnapshotRules.problems(SnapshotJson.model(SnapshotJson.parse(json))) : schema;
    }

    static void requireValid(String json) {
        if (json.getBytes(StandardCharsets.UTF_8).length > SiteStorage.MAX_OBJECT_BYTES) {
            // 写上去也读不回来（回滚要读），站点构建也不该收这么大的
            throw new PublishFailure(PublishFailCode.INVALID_SNAPSHOT, "snapshot larger than 20 MB");
        }
        List<String> problems;
        try {
            problems = problems(json);
        } catch (JacksonException | IllegalArgumentException e) {
            throw new PublishFailure(PublishFailCode.INVALID_SNAPSHOT, "not a JSON snapshot");
        }
        if (!problems.isEmpty()) {
            String shown = String.join("; ", problems.subList(0, Math.min(3, problems.size())));
            throw new PublishFailure(
                    PublishFailCode.INVALID_SNAPSHOT,
                    problems.size() > 3 ? shown + "; +" + (problems.size() - 3) : shown);
        }
    }

    private static Schema load() {
        try (InputStream in = Objects.requireNonNull(
                SnapshotValidator.class.getResourceAsStream("/b2b/snapshot.schema.json"), "snapshot.schema.json")) {
            return SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
                    .getSchema(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
