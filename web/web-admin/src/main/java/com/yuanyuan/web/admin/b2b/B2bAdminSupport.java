package com.yuanyuan.web.admin.b2b;

import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.B2bViewer;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.common.pii.PiiMasker;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * B2B 后台接口的公共部分：写操作与审计在同一事务提交（AuditApi 要求与业务同事务）。
 *
 * <p>事务内第一件事就是调用 b2b 领域接口，不先做任何读：b2b 的发布与“改已发布的内容”依赖“先锁行再读”，
 * 外层事务里先有一致性读会拿到旧快照（B2B_CONFLICT）。入口幂等（{@code AdminIdempotency}）在事务之外。
 */
@Component
class B2bAdminSupport {

    private final AuditApi audit;
    private final TransactionTemplate tx;
    private final ShopMessages messages;
    private final ObjectStorage storage;

    B2bAdminSupport(AuditApi audit, TransactionTemplate tx, ShopMessages messages, ObjectStorage storage) {
        this.storage = storage;
        this.audit = audit;
        this.tx = tx;
        this.messages = messages;
    }

    /** 对象 key 的展示地址：只给公开前缀的 key（纯字符串拼接，不访问存储，列表里逐行调用也不产生 IO）；空或私有 key 为 null。 */
    String mediaUrl(String key) {
        if (key == null
                || key.isBlank()
                || ObjectStorage.PUBLIC_PREFIXES.stream().noneMatch(key::startsWith)) {
            return null;
        }
        return storage.publicUrl(key);
    }

    long operator(HttpServletRequest http) {
        return Auth.admin(http).accountId();
    }

    /** 商机的查看人：主管看全部，其余看自己负责的与未分派的。没有商机权限的 403（只有 b2b:contact 的进不来）。 */
    B2bViewer viewer(HttpServletRequest http) {
        SessionPrincipal me = Auth.admin(http);
        boolean lead = me.hasPermission(Permissions.B2B_OPPORTUNITY_LEAD);
        if (!lead && !me.hasPermission(Permissions.B2B_OPPORTUNITY)) {
            throw new BizException(CommonError.COMMON_FORBIDDEN);
        }
        return new B2bViewer(me.accountId(), lead);
    }

    /** 除声明的权限点之外还须有这一个（RequirePermission 是任一）。 */
    static void requirePermission(HttpServletRequest http, String permission) {
        if (!Auth.admin(http).hasPermission(permission)) {
            throw new BizException(CommonError.COMMON_FORBIDDEN);
        }
    }

    /** 必填理由（≤ 255），邮箱、电话、卡号掩码。 */
    static String reason(String raw) {
        String r = raw == null ? "" : raw.strip();
        if (r.isEmpty() || r.length() > 255) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "b2b.field", "reason"),
                    Map.of("field", "reason"));
        }
        // 理由留 7 年：里面写了邮箱、电话的掩掉
        String scrubbed = PiiMasker.scrub(r);
        return scrubbed.length() > 255 ? scrubbed.substring(0, 255) : scrubbed;
    }

    /** 执行写操作并记审计（审计详情只放编号与版本，不放个人信息）。 */
    <T> T audited(
            HttpServletRequest http,
            String action,
            String targetType,
            Function<T, Object> targetId,
            Map<String, Object> detail,
            Supplier<T> work) {
        return audited(http, action, targetType, targetId, detail, null, work);
    }

    /** @param reason 查看联系方式、导出明文、匿名化等必填理由的操作，记在审计的 reason；其他为 null */
    <T> T audited(
            HttpServletRequest http,
            String action,
            String targetType,
            Function<T, Object> targetId,
            Map<String, Object> detail,
            String reason,
            Supplier<T> work) {
        long operator = operator(http);
        return tx.execute(status -> {
            T result = work.get();
            audit.record(new AuditApi.AuditRecordCommand(
                    null,
                    "ADMIN",
                    operator,
                    MerchantApi.SELF_SELLER_ID,
                    action,
                    targetType,
                    String.valueOf(targetId.apply(result)),
                    detail,
                    reason,
                    http.getRemoteAddr()));
            return result;
        });
    }

    void audited(
            HttpServletRequest http,
            String action,
            String targetType,
            Object targetId,
            Map<String, Object> detail,
            Runnable work) {
        audited(http, action, targetType, r -> targetId, detail, () -> {
            work.run();
            return Boolean.TRUE;
        });
    }

    /** 路径里的 id：不是数字按未找到。 */
    static long id(String id) {
        try {
            return Long.parseLong(id == null ? "" : id.strip());
        } catch (NumberFormatException e) {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }
    }

    /** 请求体里的 id：不是数字按参数错误。 */
    static long bodyId(String id) {
        try {
            return Long.parseLong(id == null ? "" : id.strip());
        } catch (NumberFormatException e) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
    }

    static List<Long> bodyIds(List<String> ids) {
        return ids == null
                ? List.of()
                : ids.stream().map(B2bAdminSupport::bodyId).toList();
    }

    static List<String> strs(List<Long> ids) {
        return ids.stream().map(String::valueOf).toList();
    }

    /** 原因 key 转成按请求语言的文案（后台中文，设计变更 iteration-5 #779 的做法）；key 没有资源时文案退回 key。 */
    List<B2bDtos.B2bReason> reasons(List<String> keys) {
        Locale locale = ShopMessages.currentLocale();
        return keys.stream()
                .map(k -> new B2bDtos.B2bReason(k, messages.text(k, List.of(), k, locale)))
                .toList();
    }

    /** 导入待补事项的文案：资源 key {@code B2B_IMPORT_TODO.<code>}，按请求语言（后台中文）；没有资源时退回编码。 */
    String importTodoText(String code, List<String> args) {
        return messages.text("B2B_IMPORT_TODO." + code, args, code, ShopMessages.currentLocale());
    }

    /** 不能发布时，把错误里的原因 key 列表换成 [{key, text}]。 */
    <T> T localizingReasons(Supplier<T> call) {
        try {
            return call.get();
        } catch (BizException e) {
            if (B2bError.B2B_LISTING_NOT_PUBLISHABLE.code().equals(e.code())
                    && e.details().get("reasons") instanceof List<?> keys) {
                List<String> list = keys.stream().map(String::valueOf).toList();
                throw new BizException(
                        B2bError.B2B_LISTING_NOT_PUBLISHABLE,
                        B2bError.B2B_LISTING_NOT_PUBLISHABLE.defaultMessage(),
                        Map.of("reasons", reasons(list)));
            }
            throw e;
        }
    }
}
