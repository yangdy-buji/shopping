package com.yuanyuan.user.api;

/**
 * 更换登录邮箱（用户“账号安全与找回”；一期收尾 A2，设计变更 iteration-4 #314、#315）。调用方：web-buyer（敏感操作：要求 15 分钟内
 * 登录过，接口层校验）。流程：
 * <ol>
 *   <li>{@link #start}：向当前邮箱发验证码（purpose EMAIL_CHANGE_OLD）；</li>
 *   <li>{@link #confirmCurrent}：校验当前邮箱验证码，登记新邮箱（不能与当前相同、不能已被占用），向新邮箱发验证码（EMAIL_CHANGE_NEW）；</li>
 *   <li>{@link #confirmNew}：校验新邮箱验证码后条件更新账号邮箱，其他设备全部登出（当前会话由接口层换新 id），
 *       给原邮箱发变更通知（7 天内一键撤销链接）、给新邮箱发确认；</li>
 *   <li>{@link #revert}：凭撤销令牌（7 天内、免登录）恢复原邮箱并登出全部设备。</li>
 * </ol>
 * 流程须在 30 分钟内完成；邮箱明文只以密文存于 email_change_request，日志与事件不含邮箱。
 */
public interface EmailChangeApi {

    StartResult start(long userId, String ip, String deviceId);

    /** 返回新邮箱验证码挑战 id。 */
    StepResult confirmCurrent(long userId, String changeNo, long challengeId, String code, String newEmail, String ip);

    /**
     * @param keepAuthSessionId 当前设备登录记录（保留，其他全部登出）
     */
    void confirmNew(long userId, String changeNo, long challengeId, String code, long keepAuthSessionId);

    /** 撤销（原邮箱邮件中的链接）；令牌无效或过期返回 false。 */
    boolean revert(String token);

    /** @param maskedEmail 当前邮箱（掩码，页面提示“验证码已发往 …”） */
    record StartResult(String changeNo, String challengeId, String maskedEmail, int cooldownSeconds) {}

    record StepResult(String changeNo, String challengeId, String maskedEmail) {}
}
