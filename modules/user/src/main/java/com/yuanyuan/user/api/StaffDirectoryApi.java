package com.yuanyuan.user.api;

import com.yuanyuan.user.api.PassportApi.PassportMember;
import java.util.List;
import java.util.Optional;

/**
 * 影子账号目录（变更 5-#785，规格 §7.3）：{@code admin_account} 作为 Passport 成员在本地的影子，按 {@code idp_subject}（Passport
 * {@code sub}，唯一索引）查找。本地员工 ID 不变，业务表引用不受影响。
 *
 * <p>建影子账号或按邮箱关联后，异步回写 Passport 的外部 ID（本地员工 ID）；回写失败只记 WARN，不影响解析。
 */
public interface StaffDirectoryApi {

    /**
     * 登录回调时解析本地员工：
     *
     * <ol>
     *   <li>按 {@code idp_subject} 找到即返回；
     *   <li>找不到时，同邮箱的本地账号 {@code idp_subject} 为空（迁移前的账号）则关联它；
     *   <li>同邮箱账号已有别的 {@code idp_subject}：抛 {@link UserError#USER_STAFF_SUBJECT_CONFLICT}（409）并记 ERROR，
     *       不覆盖原账号（Review Focus 5）；
     *   <li>都没有则新建影子账号：占位密码哈希 {@code !passport}（永远匹配不上）、ACTIVE、不要求改密、无 TOTP。
     * </ol>
     *
     * 解析出账号后，邮箱、姓名与传入值不同则刷新这两列（不改 status；新邮箱已被别的账号占用时只记 WARN、不改邮箱、不拒绝）。
     *
     * <p>同一 sub 并发首次登录只会建一个影子账号（唯一索引冲突后重读）。返回的 status 是库里的当前值（每次重新读库，不走缓存），
     * 调用方须据此判定能否登录（Review Focus 2）。
     */
    Staff resolveForLogin(String sub, String email, String name);

    /**
     * 按 Passport 成员同步影子账号（对账、事件、反查）：没有影子账号时按 {@link #resolveForLogin} 的规则关联或新建；
     * 更新 {@code login_email}、{@code name}；{@code accountEnabled && status == ACTIVE} 时为 ACTIVE，否则 DISABLED。
     * 状态变化时写审计 {@code system:account:sync}。新邮箱已被别的账号占用时抛 {@link UserError#USER_STAFF_SUBJECT_CONFLICT}。
     *
     * <p>同时按 {@link #accessChanged} 的规则比较角色指纹，结果放在 {@link Change#accessChanged()}；指纹变化时<b>不</b>在这里记下新指纹，
     * 调用方删会话成功后再 {@link #acknowledgeAccess}（删会话失败时下一轮还能再看到变化）。
     */
    Change applyMember(PassportMember member);

    /**
     * 该成员的“角色键（排序去重）+ 映射后的状态”指纹与上次记下的是否不同（变更 5-#785，规格 §12 第 4 条：事件关闭时对账也要让角色变更生效）。
     * 只是 updatedAt 变化（如外部 ID 回写）不算变化。还没有基线（指纹为空）时记下基线并返回 false；成员不带角色（{@code roles} 为
     * null）或本地没有该 sub 的影子账号时返回 false。
     */
    boolean accessChanged(PassportMember member);

    /** 删会话之后记下该成员的新指纹（{@link #accessChanged} 为 true 之后调用）；成员不带角色时什么都不做。 */
    void acknowledgeAccess(PassportMember member);

    /**
     * 登录时按 ID Token 的 {@code authz.roles} 记下指纹基线（状态按 ACTIVE：能登录即 ACTIVE）。已有基线时不覆盖：
     * 已有基线与令牌不同，说明 Passport 侧角色已变，留给对账发现并删会话（包括这次的）。{@code roles} 为 null 时什么都不做。
     */
    void baselineAccess(String sub, List<String> roles);

    /**
     * 登录时记下 ID Token 的 {@code authz.permissions} 作为权限快照（变更 5-#788）：PASSPORT 模式下按权限找员工的地方
     * （{@link AdminAccountApi#listAccounts} 返回的角色）读它。{@code permissions} 为 null 时什么都不做。
     */
    void recordPermissions(String sub, List<String> permissions);

    /**
     * 只同步影子账号的状态（安全事件处理中：Passport 已不是成员时，或取回的成员邮箱冲突、无效、{@link #applyMember} 被拒时），只写
     * {@code status}（规则同 {@link #applyMember}：{@code accountEnabled && memberStatus == ACTIVE} 时为 ACTIVE，否则 DISABLED），
     * 邮箱与姓名不动。状态变化时写审计
     * {@code system:account:sync}；{@code externalId} 与本地 ID 不同时提交后回写（为空不清除任何东西）。
     *
     * <p>本地没有该 sub 的影子账号时返回空，不建账号（由对账处理）。在本方法自己的事务里执行，返回时已提交（调用方已在事务中时加入调用方
     * 事务）；不删会话，调用方在提交后删。
     */
    Optional<Change> applyStatus(String sub, boolean accountEnabled, String memberStatus, String externalId);

    Optional<Staff> findBySubject(String sub);

    /** @param status ACTIVE / DISABLED */
    record Staff(long accountId, String status, String name) {}

    /**
     * @param accessChanged 角色指纹变化（见 {@link #accessChanged}），调用方须删会话后 {@link #acknowledgeAccess}
     */
    record Change(long accountId, boolean statusChanged, String newStatus, boolean accessChanged) {
        public Change(long accountId, boolean statusChanged, String newStatus) {
            this(accountId, statusChanged, newStatus, false);
        }
    }
}
