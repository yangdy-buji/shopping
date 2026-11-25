package com.yuanyuan.web.admin.b2b;

import static com.yuanyuan.web.admin.b2b.B2bAdminSupport.id;

import com.yuanyuan.b2b.api.KbAdminApi;
import com.yuanyuan.b2b.api.KbAdminApi.SaveKbDraftCommand;
import com.yuanyuan.b2b.api.KbCategory;
import com.yuanyuan.chat.api.ChatAiAdminApi;
import com.yuanyuan.chat.api.ChatAiAdminApi.PromptSize;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.b2b.B2bDtos.B2bKbArticle;
import com.yuanyuan.web.admin.b2b.B2bDtos.B2bKbEnabledRequest;
import com.yuanyuan.web.admin.b2b.B2bDtos.B2bKbSaveRequest;
import com.yuanyuan.web.admin.trade.AdminIdempotency;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** B2B 知识库（页面「B2B → 知识库」）。读 b2b:listing 或 b2b:kb，写 b2b:kb；草稿与已发布版本分开。 */
@Tag(name = "admin-b2b-kb")
@RestController
@RequestMapping("/api/admin/v1/b2b/kb")
class B2bKbController {

    private final KbAdminApi kb;
    private final ChatAiAdminApi ai;
    private final AdminIdempotency idempotency;
    private final B2bAdminSupport support;

    B2bKbController(KbAdminApi kb, ChatAiAdminApi ai, AdminIdempotency idempotency, B2bAdminSupport support) {
        this.kb = kb;
        this.ai = ai;
        this.idempotency = idempotency;
        this.support = support;
    }

    @Operation(operationId = "b2bKbArticles", summary = "知识库文章列表（category 为空 = 全部）")
    @GetMapping
    @RequirePermission({Permissions.B2B_LISTING, Permissions.B2B_KB})
    List<B2bKbArticle> list(@RequestParam(required = false) KbCategory category) {
        return kb.list(category).stream().map(B2bKbArticle::of).toList();
    }

    /** 估算口径见 {@link ChatAiAdminApi.PromptSize}：只算已发布的英文内容，目录或知识库变了最多 60 秒后反映。 */
    @Operation(operationId = "b2bKbPromptSize", summary = "AI 接待的系统提示大小（估算 token）：固定说明、已发布目录、知识库")
    @GetMapping("/prompt-size")
    @RequirePermission({Permissions.B2B_LISTING, Permissions.B2B_KB})
    B2bPromptSize promptSize() {
        PromptSize s = ai.promptSize();
        return new B2bPromptSize(
                s.instructions(),
                s.catalog(),
                s.articles(),
                s.total(),
                s.limit(),
                s.over(),
                s.itemCount(),
                s.articleCount());
    }

    record B2bPromptSize(
            int instructions,
            int catalog,
            int articles,
            int total,
            int limit,
            boolean over,
            int itemCount,
            int articleCount) {}

    @Operation(operationId = "b2bKbArticle", summary = "知识库文章详情（含已发布版本与最新版本）")
    @GetMapping("/{id}")
    @RequirePermission({Permissions.B2B_LISTING, Permissions.B2B_KB})
    B2bKbArticle get(@PathVariable String id) {
        return B2bKbArticle.of(kb.get(id(id)));
    }

    @Operation(operationId = "b2bCreateKbArticle", summary = "新建知识库文章（v1 草稿）")
    @PostMapping
    @RequirePermission(Permissions.B2B_KB)
    B2bKbArticle create(
            @Valid @RequestBody B2bKbSaveRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        long op = support.operator(http);
        return idempotency.run("admin:" + op, "b2b.admin.kb.create", idempotencyKey, req, B2bKbArticle.class, () -> {
            long id = support.audited(
                    http,
                    "b2b:kb-save",
                    "b2b_kb_article",
                    r -> r,
                    Map.of("code", req.code()),
                    () -> kb.saveDraft(command(null, req, op)));
            return B2bKbArticle.of(kb.get(id));
        });
    }

    @Operation(operationId = "b2bUpdateKbArticle", summary = "保存知识库草稿（最新版本已发布则新建下一版草稿）")
    @PutMapping("/{id}")
    @RequirePermission(Permissions.B2B_KB)
    B2bKbArticle update(
            @PathVariable String id,
            @Valid @RequestBody B2bKbSaveRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        long articleId = id(id);
        long op = support.operator(http);
        return idempotency.run(
                "admin:" + op,
                "b2b.admin.kb.update",
                idempotencyKey,
                Map.of("id", id, "body", req),
                B2bKbArticle.class,
                () -> {
                    support.audited(
                            http,
                            "b2b:kb-save",
                            "b2b_kb_article",
                            articleId,
                            Map.of("code", req.code()),
                            () -> kb.saveDraft(command(articleId, req, op)));
                    return B2bKbArticle.of(kb.get(articleId));
                });
    }

    @Operation(operationId = "b2bPublishKbArticle", summary = "发布知识库最新草稿（中英文完整、不含违禁词）")
    @PostMapping("/{id}/publish")
    @RequirePermission(Permissions.B2B_KB)
    B2bKbArticle publish(
            @PathVariable String id,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        long articleId = id(id);
        long op = support.operator(http);
        return support.localizingReasons(() -> idempotency.run(
                "admin:" + op, "b2b.admin.kb.publish", idempotencyKey, Map.of("id", id), B2bKbArticle.class, () -> {
                    support.audited(
                            http,
                            "b2b:kb-publish",
                            "b2b_kb_article",
                            articleId,
                            Map.of(),
                            () -> kb.publish(articleId, op));
                    return B2bKbArticle.of(kb.get(articleId));
                }));
    }

    @Operation(operationId = "b2bSetKbArticleEnabled", summary = "启用或停用知识库文章")
    @PostMapping("/{id}/enabled")
    @RequirePermission(Permissions.B2B_KB)
    B2bKbArticle setEnabled(
            @PathVariable String id,
            @Valid @RequestBody B2bKbEnabledRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        long articleId = id(id);
        long op = support.operator(http);
        return idempotency.run(
                "admin:" + op,
                "b2b.admin.kb.enabled",
                idempotencyKey,
                Map.of("id", id, "body", req),
                B2bKbArticle.class,
                () -> {
                    support.audited(
                            http,
                            "b2b:kb-enabled",
                            "b2b_kb_article",
                            articleId,
                            Map.of("enabled", req.enabled()),
                            () -> kb.setEnabled(articleId, req.enabled(), op));
                    return B2bKbArticle.of(kb.get(articleId));
                });
    }

    private static SaveKbDraftCommand command(Long id, B2bKbSaveRequest req, long operator) {
        return new SaveKbDraftCommand(
                id,
                req.code(),
                req.category(),
                req.sort(),
                req.title().toApi(),
                req.body().toApi(),
                operator);
    }
}
