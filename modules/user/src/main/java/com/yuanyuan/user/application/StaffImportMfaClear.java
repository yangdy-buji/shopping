package com.yuanyuan.user.application;

import static com.yuanyuan.user.api.StaffImportApi.FAILED;
import static com.yuanyuan.user.api.StaffImportApi.OK;
import static com.yuanyuan.user.application.StaffImportState.MFA_CLEAR_ACTION;
import static com.yuanyuan.user.application.StaffImportState.ROLLBACK_WINDOW;

import com.yuanyuan.user.api.StaffAuthProperties;
import com.yuanyuan.user.api.StaffAuthProperties.StaffMode;
import com.yuanyuan.user.application.StaffImportCommand.Options;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** --clear-local-mfa：切换满 30 天后清空本地 TOTP。 */
@Component
@Profile("staff-import")
class StaffImportMfaClear {

    static final String CONFIRM_WORD = "CLEAR";

    private static final Logger log = LoggerFactory.getLogger(StaffImportMfaClear.class);

    private final StaffImportState state;
    private final JdbcClient jdbc;
    private final StaffAuthProperties auth;
    private final Clock clock;
    private final TransactionTemplate tx;

    StaffImportMfaClear(
            StaffImportState state,
            JdbcClient jdbc,
            StaffAuthProperties auth,
            Clock clock,
            PlatformTransactionManager transactions) {
        this.state = state;
        this.jdbc = jdbc;
        this.auth = auth;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactions);
    }

    int clearLocalMfa(Options opts, BufferedReader in, PrintStream out) {
        if (auth.staffMode() != StaffMode.PASSPORT) {
            // LOCAL 模式下清空 TOTP 等于让持有密码的人重新绑定验证器
            out.println("refused: shop.auth.staff-mode is not PASSPORT");
            return FAILED;
        }
        Instant cutover = state.cutoverTime();
        Instant now = clock.instant();
        if (!opts.forceWindow()) {
            if (cutover == null) {
                out.println("refused: no cutover time recorded (run --execute first, or pass --force-window)");
                return FAILED;
            }
            Instant opens = cutover.plus(ROLLBACK_WINDOW);
            if (now.isBefore(opens)) {
                out.println("refused: rollback window open until " + opens + " (cutover " + cutover + ")");
                return FAILED;
            }
        }
        String confirm = opts.confirm();
        if (confirm == null) {
            out.println("Recorded cutover time: " + (cutover == null ? "none" : cutover.toString())
                    + (opts.forceWindow() ? " (window check forced off)" : ""));
            out.println("This clears the local TOTP secret of every non-break-glass account; rollback to LOCAL"
                    + " login is no longer possible. Type " + CONFIRM_WORD + " to continue:");
            out.flush();
            try {
                confirm = in.readLine();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        if (!CONFIRM_WORD.equals(confirm == null ? null : confirm.strip())) {
            out.println("refused: confirmation does not match");
            return FAILED;
        }
        Integer cleared = tx.execute(t -> {
            int n = jdbc.sql("""
                            UPDATE admin_account
                            SET mfa_secret_enc = NULL, updated_at = UTC_TIMESTAMP(3), version = version + 1
                            WHERE break_glass = 0 AND mfa_secret_enc IS NOT NULL""").update();
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("count", n);
            detail.put("forceWindow", opts.forceWindow());
            detail.put("cutoverAt", cutover == null ? null : cutover.toString());
            state.audit(MFA_CLEAR_ACTION, detail);
            return n;
        });
        out.println("cleared local MFA secrets: " + cleared + (opts.forceWindow() ? " (window forced)" : ""));
        log.warn("staff import cleared local mfa secrets: count={} forceWindow={}", cleared, opts.forceWindow());
        return OK;
    }
}
