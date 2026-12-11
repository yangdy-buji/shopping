package com.yuanyuan.user.application;

import static com.yuanyuan.user.api.StaffImportApi.FAILED;
import static com.yuanyuan.user.api.StaffImportApi.OK;
import static com.yuanyuan.user.application.StaffImportReports.list;
import static com.yuanyuan.user.application.StaffImportReports.prefix;
import static com.yuanyuan.user.application.StaffImportSource.readDecisions;

import com.yuanyuan.user.api.PassportApi;
import com.yuanyuan.user.api.PassportApi.Activation;
import com.yuanyuan.user.api.PassportApi.ImportReport;
import com.yuanyuan.user.api.PassportApi.PassportCallException;
import com.yuanyuan.user.application.StaffImportCommand.Options;
import com.yuanyuan.user.application.StaffImportSource.Snapshot;
import java.io.PrintStream;
import java.util.LinkedHashSet;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** --send-activations：给需要激活的员工逐个发激活邮件。 */
@Component
@Profile("staff-import")
class StaffImportActivations {

    private static final Logger log = LoggerFactory.getLogger(StaffImportActivations.class);

    private final StaffImportSource source;
    private final PassportApi passport;

    StaffImportActivations(StaffImportSource source, PassportApi passport) {
        this.source = source;
        this.passport = passport;
    }

    int sendActivations(Options opts, PrintStream out) {
        Snapshot s = source.snapshot();
        ImportReport report =
                passport.importStaff(source.request(s, readDecisions(opts.decisions()), true, false), true);
        Set<String> subs = new LinkedHashSet<>();
        int pending = 0;
        for (Activation a : list(report.needsActivation())) {
            if (a.sub() == null) {
                pending++;
            } else {
                subs.add(a.sub());
            }
        }
        int sent = 0;
        int notNeeded = 0;
        int failed = 0;
        for (String sub : subs) {
            try {
                passport.sendActivation(sub);
                sent++;
            } catch (PassportCallException e) {
                if (e.status() == 409 && "activation_not_needed".equals(e.error())) {
                    notNeeded++;
                } else {
                    failed++;
                    log.error(
                            "staff import activation failed: sub={} status={} error={}",
                            prefix(sub),
                            e.status(),
                            e.error());
                }
            }
        }
        out.println("activations: sent=" + sent + " notNeeded=" + notNeeded + " failed=" + failed + " notYetImported="
                + pending);
        log.info("staff import activations: sent={} notNeeded={} failed={}", sent, notNeeded, failed);
        return failed == 0 ? OK : FAILED;
    }
}
