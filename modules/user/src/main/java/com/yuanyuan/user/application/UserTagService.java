package com.yuanyuan.user.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.config.api.ExtDefinitionQueryApi;
import com.yuanyuan.config.api.ExtDefinitionView;
import com.yuanyuan.config.api.ExtValues;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.api.UserTagApi;
import com.yuanyuan.user.domain.BuyerStatus;
import com.yuanyuan.user.infrastructure.UserMapper;
import com.yuanyuan.user.infrastructure.UserRow;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** {@link UserTagApi} 实现。到期不靠定时任务：读取时按 expire_at 过滤，过期行留着给后台看，重新打标时覆盖。 */
@Service
class UserTagService implements UserTagApi {

    private static final String COLUMNS =
            "SELECT user_id, tag_code, value, source, source_ref, expire_at, created_by, updated_at FROM user_tag";

    private final JdbcClient jdbc;
    private final UserMapper users;
    private final ExtDefinitionQueryApi defs;
    private final IdGenerator ids;
    private final Clock clock;

    UserTagService(JdbcClient jdbc, UserMapper users, ExtDefinitionQueryApi defs, IdGenerator ids, Clock clock) {
        this.jdbc = jdbc;
        this.users = users;
        this.defs = defs;
        this.ids = ids;
        this.clock = clock;
    }

    @Override
    public Set<String> activeCodes(Long userId) {
        if (userId == null) {
            return Set.of();
        }
        return jdbc
                .sql("SELECT tag_code FROM user_tag WHERE user_id = :u AND (expire_at IS NULL OR expire_at > :now)")
                .param("u", userId)
                .param("now", now())
                .query(String.class)
                .list()
                .stream()
                .filter(c -> defs.find(c).filter(ExtDefinitionView::effective).isPresent())
                .collect(Collectors.toUnmodifiableSet());
    }

    @Override
    public List<UserTagView> list(long userId) {
        return jdbc.sql(COLUMNS + " WHERE user_id = :u ORDER BY tag_code")
                .param("u", userId)
                .query(UserTagService::view)
                .list();
    }

    @Override
    public PageResult<UserTagView> search(String code, PageQuery page) {
        String where = " WHERE (:c IS NULL OR tag_code = :c)";
        String c = code == null || code.isBlank() ? null : code;
        Long total = jdbc.sql("SELECT COUNT(*) FROM user_tag" + where)
                .param("c", c)
                .query(Long.class)
                .single();
        List<UserTagView> items = jdbc.sql(
                        COLUMNS + where + " ORDER BY updated_at DESC, id DESC LIMIT :size OFFSET :offset")
                .param("c", c)
                .param("size", page.size())
                .param("offset", page.offset())
                .query(UserTagService::view)
                .list();
        return PageResult.of(items, total, page);
    }

    @Override
    @Transactional
    public void tag(UserTagCommand cmd) {
        UserRow u = users.selectById(cmd.userId());
        if (u == null || BuyerStatus.CLOSED.name().equals(String.valueOf(u.status))) {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }
        ExtDefinitionView def = defs.find(cmd.code()).orElseThrow(() -> notAllowed("unknownCode"));
        if (!def.writable()) {
            throw notAllowed("unknownCode");
        }
        if (!def.appliesTo(ExtDefinitionView.USER)) {
            throw notAllowed("target");
        }
        if (!def.writableBy("OPS")) {
            throw notAllowed("writer");
        }
        String value = ExtValues.normalize(def, cmd.value());
        if (cmd.expireAt() != null && !cmd.expireAt().isAfter(clock.instant())) {
            throw notAllowed("expired");
        }
        List<String> existing = jdbc.sql("SELECT tag_code FROM user_tag WHERE user_id = :u")
                .param("u", cmd.userId())
                .query(String.class)
                .list();
        if (!existing.contains(cmd.code()) && existing.size() >= ExtValues.MAX_PER_ENTITY) {
            throw notAllowed("limit");
        }
        jdbc.sql("""
                        INSERT INTO user_tag (id, user_id, tag_code, value, source, source_ref, effective_from, expire_at,
                                              created_by, created_at, updated_at)
                        VALUES (:id, :u, :code, :value, 'OPS', '', :now, :expire, :by, :now, :now)
                        ON DUPLICATE KEY UPDATE value = VALUES(value), source = VALUES(source), source_ref = VALUES(source_ref),
                          expire_at = VALUES(expire_at), created_by = VALUES(created_by), updated_at = VALUES(updated_at)""")
                .param("id", ids.nextId())
                .param("u", cmd.userId())
                .param("code", cmd.code())
                .param("value", value)
                .param("now", now())
                .param(
                        "expire",
                        cmd.expireAt() == null ? null : LocalDateTime.ofInstant(cmd.expireAt(), ZoneOffset.UTC))
                .param("by", cmd.operatorId())
                .update();
    }

    @Override
    @Transactional
    public void untag(long userId, String code) {
        jdbc.sql("DELETE FROM user_tag WHERE user_id = :u AND tag_code = :c")
                .param("u", userId)
                .param("c", code)
                .update();
    }

    @Override
    public long countByCode(String code) {
        return jdbc.sql("SELECT COUNT(*) FROM user_tag WHERE tag_code = :c")
                .param("c", code)
                .query(Long.class)
                .single();
    }

    private static UserTagView view(ResultSet rs, int n) throws SQLException {
        return new UserTagView(
                rs.getLong("user_id"),
                rs.getString("tag_code"),
                rs.getString("value"),
                rs.getString("source"),
                rs.getString("source_ref"),
                instant(rs, "expire_at"),
                rs.getLong("created_by"),
                instant(rs, "updated_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        LocalDateTime t = rs.getObject(column, LocalDateTime.class);
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private static BizException notAllowed(String variant) {
        return new BizException(
                UserError.USER_TAG_NOT_ALLOWED, MessageText.variant(UserError.USER_TAG_NOT_ALLOWED, variant));
    }
}
