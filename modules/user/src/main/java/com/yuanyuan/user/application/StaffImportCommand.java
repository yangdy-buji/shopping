package com.yuanyuan.user.application;

import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.user.api.PassportApi.PassportCallException;
import com.yuanyuan.user.api.StaffAuthProperties;
import com.yuanyuan.user.api.StaffAuthProperties.StaffMode;
import com.yuanyuan.user.api.StaffImportApi;
import com.yuanyuan.user.application.StaffImportSource.BadDecisions;
import com.yuanyuan.user.domain.PresetRoles;
import java.io.BufferedReader;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * 员工迁移到 Passport 的一次性命令（变更 5-#785，计划 Task 10，规格 §8–§9；用法见 runbook {@code passport-staff-login.md}）。
 *
 * <ul>
 *   <li>导入请求：roles 为全部 admin_role（生产权限原值），presetIds 为 {@link PresetRoles} 的 id → 键；accounts 为全部
 *       {@code break_glass=0} 的账号，Passport 登录时建的影子账号（占位哈希 {@code !passport}）不是本地员工，不导入。
 *       passwordHash 原样传 Argon2 串（Passport 加 {@code {argon2}}），TOTP 密钥用 {@link SecretCipher} 在内存中解密后直接发送；
 *       两者不写日志、终端和报告文件；
 *   <li>--execute 成功后按返回的 externalId → sub 写 idp_subject：未写的写入，相同的跳过，不同的（或 sub 已属别的账号）报错、
 *       不覆盖。全部写成功时把本次时间记为切换时间（{@code staff_reconcile_state}，job {@value StaffImportState#CUTOVER_JOB}），回滚窗口从它算起；
 *       PASSPORT 模式（切换后）下须另加 {@code --allow-post-cutover}，否则拒绝（退出码 2）：重导以本地冻结快照为准，会覆盖切换后在
 *       Passport 做的角色与状态变更，并重置 30 天回滚窗口；
 *   <li>--verify：对每个已关联账号查 Passport 单成员，比较状态、邮箱、角色键与权限并集（见 {@link StaffImportVerify#verify}）；
 *   <li>--send-activations：试运行取 needsActivation，逐个发激活邮件；
 *   <li>--clear-local-mfa：PASSPORT 模式、切换满 30 天、确认字样 {@code CLEAR} 后清空 {@code break_glass=0} 账号的 mfa_secret_enc。
 * </ul>
 *
 * <p>终端与日志只出现掩码邮箱（容器 stdout 会进日志系统）；完整名单只在报告文件里，报告文件只含 Passport 返回的报告与本地计数。
 */
@Component
@Profile("staff-import")
class StaffImportCommand implements StaffImportApi {

    private static final Set<String> COMMANDS =
            Set.of("--dry-run", "--execute", "--verify", "--send-activations", "--clear-local-mfa");

    private static final Logger log = LoggerFactory.getLogger(StaffImportCommand.class);

    private final StaffAuthProperties auth;
    private final StaffImportLoad load;
    private final StaffImportVerify verify;
    private final StaffImportActivations activations;
    private final StaffImportMfaClear mfaClear;

    StaffImportCommand(
            StaffAuthProperties auth,
            StaffImportLoad load,
            StaffImportVerify verify,
            StaffImportActivations activations,
            StaffImportMfaClear mfaClear) {
        this.auth = auth;
        this.load = load;
        this.verify = verify;
        this.activations = activations;
        this.mfaClear = mfaClear;
    }

    record Options(String command, Path decisions, String confirm, boolean forceWindow, boolean allowPostCutover) {}

    @Override
    public int run(List<String> args, BufferedReader in, PrintStream out) {
        Options opts;
        try {
            opts = parse(args);
        } catch (IllegalArgumentException e) {
            out.println("usage error: " + e.getMessage());
            out.println("usage: --dry-run | --execute | --verify | --send-activations | --clear-local-mfa"
                    + " [--decisions=<file>] [--confirm=CLEAR] [--force-window] [--allow-post-cutover]");
            return USAGE;
        }
        if ("--execute".equals(opts.command()) && auth.staffMode() == StaffMode.PASSPORT && !opts.allowPostCutover()) {
            // 切换后再导入以本地冻结的快照为准：覆盖切换后在 Passport 做的角色与成员状态变更，并把切换时间刷新为现在（回滚窗口重新计 30 天）
            out.println("refused: shop.auth.staff-mode is PASSPORT (after cutover). --execute would overwrite role and"
                    + " status changes made in Passport since the cutover with the frozen local snapshot, and would"
                    + " reset the cutover time (the 30-day rollback window restarts). Export the Passport-side changes"
                    + " first; re-run with --allow-post-cutover only if that is intended.");
            return USAGE;
        }
        try {
            return switch (opts.command()) {
                case "--dry-run" -> load.dryRun(opts, out);
                case "--execute" -> load.execute(opts, out);
                case "--verify" -> verify.verify(out);
                case "--send-activations" -> activations.sendActivations(opts, out);
                default -> mfaClear.clearLocalMfa(opts, in, out);
            };
        } catch (BadDecisions e) {
            out.println("decisions file error: " + e.getMessage());
            return USAGE;
        } catch (PassportCallException e) {
            out.println("passport call failed: status=" + e.status() + " error=" + e.error());
            log.error("staff import: passport call failed status={} error={}", e.status(), e.error());
            return FAILED;
        }
    }

    private static Options parse(List<String> args) {
        String command = null;
        Path decisions = null;
        String confirm = null;
        boolean force = false;
        boolean allowPostCutover = false;
        for (String arg : args) {
            if (arg.startsWith("--spring.") || arg.startsWith("--shop.") || arg.startsWith("--logging.")) {
                continue;
            }
            if (COMMANDS.contains(arg)) {
                if (command != null) {
                    throw new IllegalArgumentException("only one command allowed");
                }
                command = arg;
            } else if (arg.startsWith("--decisions=")) {
                decisions = Path.of(arg.substring("--decisions=".length()));
            } else if (arg.startsWith("--confirm=")) {
                confirm = arg.substring("--confirm=".length());
            } else if (arg.equals("--force-window")) {
                force = true;
            } else if (arg.equals("--allow-post-cutover")) {
                allowPostCutover = true;
            } else {
                throw new IllegalArgumentException("unknown argument " + arg);
            }
        }
        if (command == null) {
            throw new IllegalArgumentException("no command");
        }
        return new Options(command, decisions, confirm, force, allowPostCutover);
    }
}
