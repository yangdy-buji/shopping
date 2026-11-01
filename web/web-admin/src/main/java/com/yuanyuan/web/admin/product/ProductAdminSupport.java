package com.yuanyuan.web.admin.product;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.user.api.AuditApi;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 商品管理后台接口的公共部分：操作与审计在同一事务内提交（AuditApi 要求与业务同事务），id 的字符串转换。
 * 商家视角固定 sellerId = MerchantApi.SELF_SELLER_ID（设计变更 iteration-1 #3）。
 */
@Component
class ProductAdminSupport {

    static final long SELLER = MerchantApi.SELF_SELLER_ID;

    private final AuditApi audit;
    private final TransactionTemplate tx;

    ProductAdminSupport(AuditApi audit, TransactionTemplate tx) {
        this.audit = audit;
        this.tx = tx;
    }

    long operator(HttpServletRequest http) {
        return Auth.admin(http).accountId();
    }

    /** 执行写操作并记审计；targetId 可由结果推导（新建时）。 */
    <T> T audited(
            HttpServletRequest http,
            String action,
            String targetType,
            Function<T, Object> targetId,
            Map<String, Object> detail,
            Supplier<T> work) {
        long operator = operator(http);
        return tx.execute(status -> {
            T result = work.get();
            audit.record(new AuditApi.AuditRecordCommand(
                    null,
                    "ADMIN",
                    operator,
                    SELLER,
                    action,
                    targetType,
                    String.valueOf(targetId.apply(result)),
                    detail,
                    null,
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

    static long id(String id) {
        try {
            return Long.parseLong(id);
        } catch (NumberFormatException | NullPointerException e) {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }
    }

    static Long optId(String id) {
        return id == null || id.isBlank() ? null : id(id);
    }

    static String str(Long id) {
        return id == null ? null : String.valueOf(id);
    }

    static List<Long> ids(Collection<String> ids) {
        return ids == null
                ? List.of()
                : ids.stream().map(ProductAdminSupport::id).toList();
    }

    static List<String> strs(Collection<Long> ids) {
        return ids == null ? List.of() : ids.stream().map(String::valueOf).toList();
    }

    static <A, B> PageResult<B> page(PageResult<A> r, Function<A, B> f) {
        return r.map(f);
    }

    /** 批量结果：failed 的 key 也转为字符串。 */
    record BatchResponse(List<String> succeeded, Map<String, String> failed) {
        static BatchResponse of(com.yuanyuan.product.api.BatchResult r) {
            Map<String, String> failed = new java.util.LinkedHashMap<>();
            r.failed().forEach((k, v) -> failed.put(String.valueOf(k), v));
            return new BatchResponse(strs(r.succeeded()), failed);
        }
    }

    record IdResponse(String id) {}

    record OfferIdsRequest(List<String> offerIds, String reason) {}
}
