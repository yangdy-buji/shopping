package com.yuanyuan.user.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.pii.PiiMasker;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.BuyerAdminApi;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.domain.BuyerStatus;
import com.yuanyuan.user.infrastructure.UserMapper;
import com.yuanyuan.user.infrastructure.UserRow;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 买家账号管理（管理后台 #13；变更 iteration-5 #700–#709）。封禁与审计同一事务，事务提交后再吊销全部会话：
 * 提交前吊销，并发的验证码登录仍可能读到 NORMAL 并建立新会话；提交后吊销 + web-buyer 的节流复核兜底。
 */
@Service
class BuyerAdminService implements BuyerAdminApi {

    static final String ACTION_BAN = "user:buyer:ban";
    static final String ACTION_UNBAN = "user:buyer:unban";
    static final int REASON_MAX = 255;
    private static final int HISTORY_SIZE = 20;

    private final UserMapper users;
    private final AuditApi audit;
    private final LoginSessions sessions;
    private final Clock clock;

    BuyerAdminService(UserMapper users, AuditApi audit, LoginSessions sessions, Clock clock) {
        this.users = users;
        this.audit = audit;
        this.sessions = sessions;
        this.clock = clock;
    }

    @Override
    public PageResult<BuyerAdminView> search(BuyerSearchQuery q, PageQuery page) {
        String email = q == null || q.email() == null ? null : q.email().strip();
        String status = q == null || q.status() == null || q.status().isBlank() ? null : q.status();
        if (status != null && BuyerStatus.of(status) == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        QueryWrapper<UserRow> w = new QueryWrapper<UserRow>()
                .eq(q != null && q.userId() != null, "id", q == null ? null : q.userId())
                .eq(email != null && !email.isEmpty(), "email_hash", email == null ? null : Hashes.emailHash(email))
                .eq(status != null, "status", status);
        long total = users.selectCount(w);
        List<BuyerAdminView> items = total == 0
                ? List.of()
                : users
                        .selectList(w.orderByDesc("created_at")
                                .orderByDesc("id")
                                .last("LIMIT " + page.size() + " OFFSET " + page.offset()))
                        .stream()
                        .map(BuyerAdminService::view)
                        .toList();
        return PageResult.of(items, total, page);
    }

    @Override
    public BuyerAdminDetail get(long userId) {
        UserRow u = require(userId);
        List<BuyerAuditEntry> history = audit
                .query(
                        new AuditApi.AuditQuery("ADMIN", null, null, "USER", String.valueOf(userId), null, null),
                        new PageQuery(1, HISTORY_SIZE))
                .items()
                .stream()
                .map(a -> new BuyerAuditEntry(a.action(), a.reason(), a.accountId(), a.createdAt()))
                .toList();
        return new BuyerAdminDetail(view(u), history);
    }

    @Override
    public Map<Long, BuyerBrief> briefs(Collection<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Map.of();
        }
        return users
                .selectList(new QueryWrapper<UserRow>()
                        .select("id", "nickname", "avatar_url")
                        .in("id", userIds))
                .stream()
                .collect(Collectors.toMap(
                        u -> u.id,
                        u -> new BuyerBrief(PiiMasker.scrub(blankToNull(u.nickname)), blankToNull(u.avatarUrl))));
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    @Override
    @Transactional
    public BuyerAdminView ban(BuyerStatusCommand cmd) {
        String reason = validate(cmd);
        UserRow u = require(cmd.userId());
        BuyerStatus current = BuyerStatus.of(u.status);
        if (current == BuyerStatus.BANNED) {
            return view(u);
        }
        if (current == null || !current.canBeBanned()) {
            throw new BizException(UserError.USER_BUYER_STATUS_CONFLICT);
        }
        UserRow after = transition(u, cmd, BuyerStatus.BANNED);
        record(cmd, ACTION_BAN, current, BuyerStatus.BANNED, reason);
        long userId = u.id;
        afterCommit(() -> sessions.revokeAll("BUYER", userId));
        return view(after);
    }

    @Override
    @Transactional
    public BuyerAdminView unban(BuyerStatusCommand cmd) {
        String reason = validate(cmd);
        UserRow u = require(cmd.userId());
        BuyerStatus current = BuyerStatus.of(u.status);
        if (current == BuyerStatus.NORMAL || current == BuyerStatus.FROZEN) {
            return view(u);
        }
        if (current == null || !current.canBeUnbanned()) {
            throw new BizException(UserError.USER_BUYER_STATUS_CONFLICT);
        }
        UserRow after = transition(u, cmd, BuyerStatus.NORMAL);
        record(cmd, ACTION_UNBAN, current, BuyerStatus.NORMAL, reason);
        return view(after);
    }

    /**
     * 条件更新：WHERE 当前状态 + version（运营传入的版本，未传用读到的版本），影响 0 行即冲突。
     * 版本冲突（运营看到的是旧数据，或并发修改）抛 COMMON_CONFLICT“数据已更新，请刷新后重试”，与状态不允许（USER_BUYER_STATUS_CONFLICT）
     * 分开提示（UAT E31，变更 iteration-5 #750）。
     */
    private UserRow transition(UserRow u, BuyerStatusCommand cmd, BuyerStatus target) {
        if (cmd.version() != null && !cmd.version().equals(u.version)) {
            throw new BizException(CommonError.COMMON_CONFLICT);
        }
        int expected = u.version;
        int updated = users.update(
                null,
                new UpdateWrapper<UserRow>()
                        .eq("id", u.id)
                        .eq("status", u.status)
                        .eq("version", expected)
                        .set("status", target.name())
                        .set("version", expected + 1)
                        .set("updated_at", now()));
        if (updated == 0) {
            throw new BizException(CommonError.COMMON_CONFLICT);
        }
        u.status = target.name();
        u.version = expected + 1;
        return u;
    }

    private void record(BuyerStatusCommand cmd, String action, BuyerStatus from, BuyerStatus to, String reason) {
        audit.record(new AuditApi.AuditRecordCommand(
                cmd.requestId() == null ? null : action + ":" + cmd.requestId(),
                "ADMIN",
                cmd.operatorId(),
                null,
                action,
                "USER",
                String.valueOf(cmd.userId()),
                Map.of("from", from.name(), "to", to.name()),
                reason,
                null));
    }

    private static String validate(BuyerStatusCommand cmd) {
        if (cmd == null || cmd.operatorId() == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        String reason = cmd.reason() == null ? "" : cmd.reason().strip();
        if (reason.isEmpty() || reason.length() > REASON_MAX) {
            throw new BizException(UserError.USER_BAN_REASON_REQUIRED);
        }
        return reason;
    }

    private UserRow require(long userId) {
        UserRow u = users.selectById(userId);
        if (u == null) {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }
        return u;
    }

    static void afterCommit(Runnable task) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    task.run();
                }
            });
        } else {
            task.run();
        }
    }

    static BuyerAdminView view(UserRow u) {
        return new BuyerAdminView(
                u.id,
                u.email == null ? null : PiiMasker.maskEmail(u.email),
                u.nickname,
                u.status,
                u.accountStatus,
                u.registerSource,
                instant(u.createdAt),
                instant(u.lastLoginAt),
                u.version == null ? 0 : u.version);
    }

    private static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
