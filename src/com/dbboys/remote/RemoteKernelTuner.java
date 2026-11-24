package com.dbboys.remote;

import com.dbboys.infra.i18n.I18n;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.List;

/**
 * Shared kernel-parameter tuning used by every remote install workflow.
 * Runs as its own wizard step right after the database OS user is created:
 * stops/disables the firewall (firewalld, iptables fallback), rewrites the
 * given sysctl keys in /etc/sysctl.conf (then {@code sysctl -p}) and replaces
 * the given resource limits for the database OS user in
 * /etc/security/limits.conf.
 */
public final class RemoteKernelTuner {
    private static final Logger log = LogManager.getLogger(RemoteKernelTuner.class);

    private RemoteKernelTuner() {
    }

    /**
     * @param ctx         install execution context
     * @param osUser      limits.conf domain — the database OS user ("*" applies to all users)
     * @param sysctlLines sysctl entries in "key=value" form; existing keys in
     *                    /etc/sysctl.conf are replaced (null/empty skips sysctl entirely)
     * @param limitLines  limits.conf entries without the domain column,
     *                    e.g. "soft nofile 65536" (null/empty skips limits entirely)
     */
    public static void apply(RemoteInstallExecutionContext ctx, String osUser,
                             List<String> sysctlLines, List<String> limitLines) throws Exception {
        String domain = osUser.replace("*", "\\*");
        StringBuilder script = new StringBuilder("set -e;");
        // Best effort: the remote DB port must be reachable after install;
        // a host without firewalld/iptables must not fail the step.
        script.append("systemctl stop firewalld.service 2>/dev/null || service iptables stop 2>/dev/null || true;");
        script.append("systemctl disable firewalld.service 2>/dev/null || chkconfig iptables off 2>/dev/null || true;");
        if (sysctlLines != null && !sysctlLines.isEmpty()) {
            for (String line : sysctlLines) {
                String key = line.split("=", 2)[0].trim();
                script.append("sed -i \"/^").append(key).append(".*/d\" /etc/sysctl.conf;");
            }
            script.append("cat >> /etc/sysctl.conf <<'SYSCTL_EOF'\n");
            for (String line : sysctlLines) {
                script.append(line).append('\n');
            }
            script.append("SYSCTL_EOF\n");
        }
        if (limitLines != null && !limitLines.isEmpty()) {
            // Drop previous entries for this domain so re-runs stay idempotent;
            // also clean the distro default nproc override when present.
            script.append("sed -i '/^[[:space:]]*").append(domain)
                    .append("[[:space:]]\\+\\(soft\\|hard\\)[[:space:]]/d' /etc/security/limits.conf;");
            script.append("[ ! -f /etc/security/limits.d/20-nproc.conf ] || sed -i '/^[[:space:]]*")
                    .append(domain)
                    .append("[[:space:]]\\+\\(soft\\|hard\\)[[:space:]]/d' /etc/security/limits.d/20-nproc.conf;");
            script.append("cat >> /etc/security/limits.conf <<'LIMITS_EOF'\n");
            for (String line : limitLines) {
                script.append(osUser).append(' ').append(line).append('\n');
            }
            script.append("LIMITS_EOF\n");
        }
        String command = script.toString();
        log.info("[kernel-tuning] user={} script:\n{}", osUser, command);
        if (ctx.executeCommandWithExitStatus(command) != 0) {
            throw new Exception(I18n.t("remote.install.error.kernel_tuning_failed",
                    "Failed to tune kernel parameters (sysctl.conf/limits.conf)."));
        }
        if (sysctlLines != null && !sysctlLines.isEmpty()) {
            // sysctl -p fails in containers on read-only keys; the persisted
            // entries still apply on next boot, so do not fail the step.
            ctx.executeCommandWithExitStatus("sysctl -p 2>/dev/null || true");
        }
    }
}
