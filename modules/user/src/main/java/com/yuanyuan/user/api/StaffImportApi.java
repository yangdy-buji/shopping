package com.yuanyuan.user.api;

import java.io.BufferedReader;
import java.io.PrintStream;
import java.util.List;

/**
 * 员工迁移到 Passport 的一次性命令（变更 5-#785，计划 Task 10，规格 §8–§9）：以 Spring profile {@code staff-import} 启动，执行一个
 * 子命令后退出，退出码即返回值。用法与步骤见 {@code docs/runbook/passport-staff-login.md}。
 *
 * <p>子命令（恰好一个）：{@code --dry-run}、{@code --execute}、{@code --verify}、{@code --send-activations}、
 * {@code --clear-local-mfa}；附加参数 {@code --decisions=<文件>}（dry-run / execute / send-activations）、
 * {@code --confirm=CLEAR}、{@code --force-window}（clear-local-mfa）。
 */
public interface StaffImportApi {

    /** 成功（verify：零差异）。 */
    int OK = 0;
    /** 失败：Passport 拒绝或不可用、有未决名单、verify 有差异、idp_subject 冲突、清理被拒。 */
    int FAILED = 1;
    /** 参数错误。 */
    int USAGE = 2;

    /**
     * @param args 命令行参数；{@code --spring.*}、{@code --shop.*}、{@code --logging.*} 视为 Spring 属性，忽略
     * @param in 读取确认字样（clear-local-mfa 未给 {@code --confirm=CLEAR} 时）
     * @param out 终端摘要；不含密码哈希、TOTP 密钥与明文邮箱
     * @return 退出码
     */
    int run(List<String> args, BufferedReader in, PrintStream out);
}
