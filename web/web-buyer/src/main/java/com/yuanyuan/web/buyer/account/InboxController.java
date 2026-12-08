package com.yuanyuan.web.buyer.account;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.BuyerOnly;
import com.yuanyuan.notification.api.InboxApi;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 消息中心（买家端 #23；通知与统计 §6 InboxApi；一期收尾 A3，变更 iteration-4 #313）：列表、未读数（顶栏角标）、标记已读、全部已读；
 * 按分类筛选与单条详情（小程序消息页，cn-#56）。
 * 只读写当前买家自己的消息；id 以字符串收发。
 */
@Tag(name = "buyer-inbox")
@RestController
@RequestMapping("/api/buyer/v1/inbox")
@BuyerOnly
class InboxController {

    static final String BUYER = "BUYER";

    private final InboxApi inbox;

    InboxController(InboxApi inbox) {
        this.inbox = inbox;
    }

    record InboxItem(
            String id, String category, String title, String body, String link, Instant createdAt, boolean read) {}

    record InboxPage(List<InboxItem> items, long total, int page, int size) {}

    record UnreadCount(long unread) {}

    /** ids 为空表示全部已读。 */
    record MarkReadRequest(List<String> ids) {}

    record MarkReadResponse(int marked) {}

    @Operation(summary = "站内信列表（新到旧，size ≤ 50；category 可选 TRANSACTIONAL / MARKETING）")
    @GetMapping
    ResponseEntity<InboxPage> list(
            @RequestParam(defaultValue = "false") boolean unreadOnly,
            @RequestParam(required = false) String category,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            HttpServletRequest http) {
        if (page < 1 || size < 1) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        PageResult<InboxApi.InboxMessageView> r =
                inbox.list(BUYER, buyer(http), unreadOnly, category(category), new PageQuery(page, Math.min(size, 50)));
        List<InboxItem> items = r.items().stream().map(InboxController::item).toList();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new InboxPage(items, r.total(), r.page(), r.size()));
    }

    @Operation(summary = "未读站内信数（顶栏角标；category 可选，按分类计）")
    @GetMapping("/unread-count")
    ResponseEntity<UnreadCount> unread(@RequestParam(required = false) String category, HttpServletRequest http) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new UnreadCount(inbox.unreadCount(BUYER, buyer(http), category(category))));
    }

    @Operation(summary = "单条站内信（只能看自己的；不改已读状态）")
    @GetMapping("/{id}")
    ResponseEntity<InboxItem> get(@PathVariable String id, HttpServletRequest http) {
        long messageId;
        try {
            messageId = Long.parseLong(id);
        } catch (NumberFormatException e) {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }
        InboxApi.InboxMessageView v = inbox.get(BUYER, buyer(http), messageId)
                .orElseThrow(() -> new BizException(CommonError.COMMON_NOT_FOUND));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(item(v));
    }

    @Operation(summary = "标记已读（ids 为空 = 全部已读；只影响自己的未读消息）")
    @PostMapping("/read")
    MarkReadResponse markRead(@RequestBody MarkReadRequest req, HttpServletRequest http) {
        List<Long> ids = new ArrayList<>();
        if (req != null && req.ids() != null) {
            if (req.ids().size() > 200) {
                throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
            }
            for (String s : req.ids()) {
                try {
                    ids.add(Long.parseLong(s));
                } catch (NumberFormatException e) {
                    throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
                }
            }
        }
        return new MarkReadResponse(inbox.markRead(BUYER, buyer(http), ids));
    }

    @Operation(summary = "全部已读（category 可选：只标该分类）")
    @PostMapping("/read-all")
    MarkReadResponse markAllRead(@RequestParam(required = false) String category, HttpServletRequest http) {
        // category 可选（小程序审计 S2，cn-#58）：只把该分类标为已读；空为全部
        return new MarkReadResponse(inbox.markAllRead(BUYER, buyer(http), category(category)));
    }

    private static InboxItem item(InboxApi.InboxMessageView v) {
        return new InboxItem(
                String.valueOf(v.id()), v.category(), v.title(), v.body(), v.link(), v.createdAt(), v.read());
    }

    /** 空串当作不筛选；不在目录里的分类 400。 */
    private static String category(String category) {
        if (category == null || category.isBlank()) {
            return null;
        }
        if (!InboxApi.CATEGORIES.contains(category)) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        return category;
    }

    private static long buyer(HttpServletRequest http) {
        return Auth.buyer(http).accountId();
    }
}
