package com.yuanyuan.user.api;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.time.Instant;
import java.util.List;
import java.util.Set;

/**
 * 会员标（专题“模型扩展与打标”，变更 iteration-5 #1056）。定义在配置模块（适用对象含 USER），先定义后使用。
 * 调用方：web-admin（打标、撤标，审计由调用方同一事务记录）、web-buyer 与 trade（{@link #activeCodes}，配合 ExtAudience 判定能否看、能否买）。
 */
public interface UserTagApi {

    /** 该用户当前有效的会员标。每次读库、不缓存：撤标后立即不能再买。userId 为空（未登录）返回空集。 */
    Set<String> activeCodes(Long userId);

    List<UserTagView> list(long userId);

    /** 按标签分页查会员；code 为空时查全部。 */
    PageResult<UserTagView> search(String code, PageQuery page);

    /** 后写覆盖前写。用户不存在或已注销抛 COMMON_NOT_FOUND；定义不可用抛 USER_TAG_NOT_ALLOWED。 */
    void tag(UserTagCommand cmd);

    /** 没有该标签时不报错。 */
    void untag(long userId, String code);

    long countByCode(String code);

    /** @param expireAt 到期自动失效，空为长期 */
    record UserTagCommand(long userId, String code, String value, Instant expireAt, long operatorId) {}

    record UserTagView(
            long userId,
            String code,
            String value,
            String source,
            String sourceRef,
            Instant expireAt,
            long createdBy,
            Instant updatedAt) {}
}
