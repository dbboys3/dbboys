package com.dbboys.infra.ai;

import com.dbboys.infra.db.LocalDbRepository;
import com.dbboys.infra.ssh.SshUtil;
import com.dbboys.model.SshConnect;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.sshd.client.channel.ChannelExec;
import org.apache.sshd.client.channel.ClientChannelEvent;
import org.apache.sshd.client.session.ClientSession;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * 面向已保存 SSH 连接（t_ssh）的只读远程命令工具。
 * 密码/私钥口令仅在本地认证时使用，从不写入工具返回或进度信息；
 * 每次调用建立独立短会话，带命令只读校验、超时、取消与输出上限。
 */
public final class SshReadOnlyTools {
    private static final Logger log = LogManager.getLogger(SshReadOnlyTools.class);
    private static final int DEFAULT_TIMEOUT_SECONDS = 20;
    private static final int MAX_TIMEOUT_SECONDS = 60;
    private static final long OPEN_CHANNEL_TIMEOUT_MS = 10_000L;
    private static final int MAX_STDOUT_BYTES = 256 * 1024;
    private static final int MAX_STDERR_BYTES = 64 * 1024;
    private static final int MAX_OUTPUT_CHARS = 15_000;
    private static final int MAX_LIST_ITEMS = 200;

    private record Rule(String label, Pattern pattern) {
    }

    private static Rule rule(String label, String regex) {
        return new Rule(label, Pattern.compile(regex, Pattern.CASE_INSENSITIVE));
    }

    /** 命令段起始位置（支持管道/分号/子shell/花括号开头，以及 sudo/env/nohup 等前缀），避免把 grep 的参数当成命令名拦截。 */
    private static final String CMD_START =
            "(?:^|[|;&\\n({]\\s*)(?:(?:sudo\\s+(?:-\\S+\\s+)*|command|builtin|nohup|env(?:\\s+\\S+=\\S+)?)\\s+)*";

    private static final List<Rule> FORBIDDEN_RULES = List.of(
            rule("禁止通过 sh/bash -c 或 eval/source/exec 间接执行命令",
                    CMD_START + "(sh|bash|dash|zsh|ksh|ash|csh|fish)\\b[^|;&\\n]*\\s-[a-zA-Z]*c\\b"),
            rule("禁止 eval/source/exec/xargs 间接执行命令",
                    CMD_START + "(eval|source|exec|xargs)\\b"),
            rule("禁止点号 source 脚本", "(?:^|[|;&\\n]\\s*)\\.\\s+\\S"),
            rule("禁止运行 python/perl/node 等解释器脚本（请直接用系统只读命令）",
                    CMD_START + "(python\\d*(\\.\\d+)?|perl|ruby|php|lua|node)\\b"),
            rule("禁止文件删除、移动、复制、创建、权限或磁盘分区等修改操作",
                    CMD_START + "(rm|rmdir|unlink|mv|cp|install|mkdir|touch|ln|chmod|chown|chgrp|chattr|tee"
                            + "|dd|mkfs|mkswap|fdisk|parted|partprobe|mount|umount|losetup|swapon|swapoff|truncate|fallocate)\\b"),
            rule("禁止 sed -i 原地修改文件",
                    CMD_START + "sed\\b[^|;&\\n]*\\s-[a-zA-Z]*i\\b"),
            rule("禁止交互式编辑器",
                    CMD_START + "(vi|vim|nvim|nano|emacs|pico|ed)\\b"),
            rule("禁止 find 删除、执行外部命令或写入结果文件",
                    "\\bfind\\b[^|;&\\n]*\\s-(delete|exec|execdir|ok|fls|fprint|fprint0|fprintf)\\b"),
            rule("禁止压缩/打包文件写入（只读查看可用 zcat/zgrep 或 tar -tf）",
                    CMD_START + "(gzip|gunzip|bzip2|bunzip2|xz|unxz|zip|unzip)\\b"),
            rule("tar 仅允许查看参数（如 tar -tf），禁止解包或打包写入",
                    CMD_START + "tar\\b[^|;&\\n]*(\\s-[a-zA-Z]*[xcrum]|\\s--(extract|create|append|update)\\b)"),
            rule("禁止结束进程（kill/pkill/killall）",
                    CMD_START + "(kill|pkill|killall)\\b"),
            rule("禁止关机或重启",
                    CMD_START + "(shutdown|reboot|poweroff|halt)\\b"),
            rule("禁止切换运行级别",
                    CMD_START + "(init|telinit)\\s+[0-6Ss]\\b"),
            rule("禁止启停或变更系统服务（仅允许 systemctl status / list-* 查看）",
                    CMD_START + "systemctl\\s+(?:-{1,2}[a-zA-Z][a-zA-Z-]*\\s+)*(start|stop|restart|reload"
                            + "|enable|disable|mask|unmask|kill|edit|set-property|isolate|halt|poweroff|reboot|daemon-reload)\\b"),
            rule("禁止启停系统服务",
                    CMD_START + "service\\s+\\S+\\s+(start|stop|restart|reload)\\b"),
            rule("禁止修改用户或密码",
                    CMD_START + "(useradd|userdel|usermod|adduser|deluser|groupadd|groupdel|groupmod|passwd|chpasswd|visudo)\\b"),
            rule("禁止定时调度任务变更（at/batch；crontab 仅允许 -l 查看）",
                    CMD_START + "(at|batch)\\b"),
            rule("禁止修改 crontab（仅允许 crontab -l 查看）",
                    CMD_START + "crontab\\b[^|;&\\n]*(\\s-[re]\\b|\\s/\\S+)"),
            rule("禁止安装、卸载或更新软件包",
                    CMD_START + "(yum|dnf|apt|apt-get|aptitude)\\b[^|;&\\n]*\\b(install|remove|purge|erase"
                            + "|upgrade|update|dist-upgrade|autoremove|downgrade|clean|makecache)\\b"),
            rule("禁止 rpm 安装/卸载/升级包（rpm -qa 等查询允许）",
                    CMD_START + "rpm\\s+(-[a-zA-Z]*[ieUF]|--(install|erase|upgrade|freshen)\\b)"),
            rule("禁止 dpkg 安装/卸载包（dpkg -l 查询允许）",
                    CMD_START + "dpkg\\b[^|;&\\n]*\\s-[a-zA-Z]*[iPrp][a-zA-Z]*\\b"),
            rule("禁止修改防火墙规则",
                    CMD_START + "iptables\\b[^|;&\\n]*\\s-(?-i:[ADFPXZR])\\b|" + CMD_START + "nft\\s+(add|delete|flush|create|destroy)\\b"),
            rule("禁止修改网络接口或路由配置",
                    CMD_START + "ip\\s+(link|addr|route|neigh|netns)\\s+(add|del|delete|change|replace|set|flush|up|down)\\b"),
            rule("禁止修改网络接口参数",
                    CMD_START + "ifconfig\\s+\\S+\\s+\\S"),
            rule("禁止 watch 循环监控命令（请直接执行一次性命令）",
                    CMD_START + "watch\\b"),
            rule("不支持 tail -f 持续跟踪（请改用 tail -n 200 一次性查看）",
                    CMD_START + "tail\\b[^|;&\\n]*(-f\\b|--follow)"),
            rule("HTTP 请求仅允许只读 GET/HEAD，禁止非查询方法、提交数据或下载写文件",
                    CMD_START + "curl\\b[^|;&\\n]*(\\s-X\\s*(POST|PUT|DELETE|PATCH)\\b"
                            + "|\\s--request\\s+(POST|PUT|DELETE|PATCH)\\b"
                            + "|\\s(-d|--data|--data-raw|--data-binary|-F|--form|-T|--upload-file)\\b"
                            + "|\\s(-o|--output)\\b)"),
            rule("禁止 wget 下载文件到磁盘（只读HTTP检查请用 curl）",
                    CMD_START + "wget\\b"),
            rule("禁止数据库实例级管理操作（数据库 SQL 查询请使用 querySql 工具）",
                    CMD_START + "(onmode|oninit|onspaces|onparams|onbar|pg_ctl|db2start|db2stop)\\b"),
            rule("禁止在 SSH 命令里直接跑数据库/SQL 客户端（避免绕过只读限制，请用数据库工具 querySql）",
                    CMD_START + "(mysql|mariadb|psql|sqlplus|isql|dbaccess|redis-cli|mongo|mongosh)\\b")
    );

    private final Consumer<String> progressListener;
    private final BooleanSupplier cancelledSupplier;
    private final List<String> toolDigest = Collections.synchronizedList(new ArrayList<>());

    public SshReadOnlyTools(Consumer<String> progressListener, BooleanSupplier cancelledSupplier) {
        this.progressListener = progressListener;
        this.cancelledSupplier = cancelledSupplier != null ? cancelledSupplier : () -> false;
    }

    @Tool("列出软件中已保存的SSH终端连接基本信息（返回连接id、名称、主机、端口、用户名、认证方式，不包含密码和密钥内容）。用户提到远程服务器/主机排查看日志时先调用此工具找到对应SSH连接。")
    public String listSshConnections() {
        return recordToolDigest("listSshConnections", doListSshConnections());
    }

    private String doListSshConnections() {
        try {
            List<SshConnect> saved = LocalDbRepository.getAllSsh();
            JSONArray array = new JSONArray();
            int count = 0;
            for (SshConnect sc : saved) {
                if (sc == null || count >= MAX_LIST_ITEMS) {
                    continue;
                }
                JSONObject item = new JSONObject();
                item.put("id", sc.getId());
                item.put("name", sc.getName() == null ? "" : sc.getName());
                item.put("host", sc.getHost() == null ? "" : sc.getHost());
                item.put("port", sc.getPort() == null ? "" : sc.getPort());
                item.put("username", sc.getUsername() == null ? "" : sc.getUsername());
                item.put("authType", sc.getAuthType() == null ? "password" : sc.getAuthType());
                array.put(item);
                count++;
            }
            return new JSONObject().put("success", true).put("count", count).put("connections", array).toString();
        } catch (Exception e) {
            return errorJson("获取已保存SSH连接失败: " + rootMessage(e));
        }
    }

    @Tool("在指定已保存SSH连接上执行一条只读系统排查命令（仅用于查看进程、CPU/内存/磁盘、端口网络状态、系统或应用日志等；严禁任何写操作、删改文件、杀进程、重启服务、交互式命令或 tail -f）。超时默认20秒（1~60秒），输出有长度截断。")
    public String executeSshCommand(
            @P(name = "connection", value = "已保存SSH连接的名称或id（先调用 listSshConnections 获取）") String connection,
            @P(name = "command", value = "单条只读shell命令，可用管道 | 或 && 串联只读查看命令，如 df -h、ps -ef | grep java、tail -n 200 /var/log/syslog") String command,
            @P(name = "timeoutSeconds", value = "超时秒数，默认20，范围1~60", required = false) Integer timeoutSeconds) {
        return recordToolDigest("executeSshCommand", doExecuteSshCommand(connection, command, timeoutSeconds));
    }

    private String doExecuteSshCommand(String connection, String command, Integer timeoutSeconds) {
        SshConnect sc = findSavedSshConnection(connection);
        if (sc == null) {
            return errorJson("未找到匹配的已保存SSH连接: " + safeText(connection)
                    + "（可先调用 listSshConnections 查看可用连接）");
        }
        String rejectReason = rejectReason(command);
        if (rejectReason != null) {
            return errorJson("已拒绝执行该SSH命令（" + rejectReason + "）。本工具仅支持只读查看命令。");
        }
        if (cancelledSupplier.getAsBoolean()) {
            return errorJson("SSH命令已取消");
        }

        int timeoutSec = timeoutSeconds == null || timeoutSeconds <= 0
                ? DEFAULT_TIMEOUT_SECONDS : Math.min(timeoutSeconds, MAX_TIMEOUT_SECONDS);
        String shortCmd = abbreviate(command.replaceAll("\\s+", " ").trim(), 100);
        notifyProgress("正在通过SSH在「" + safeText(sc.getName()) + "」(" + safeText(sc.getHost()) + ") 执行只读命令：" + shortCmd);

        long start = System.currentTimeMillis();
        ClientSession session = null;
        ChannelExec exec = null;
        BoundedOutputStream out = new BoundedOutputStream(MAX_STDOUT_BYTES);
        BoundedOutputStream err = new BoundedOutputStream(MAX_STDERR_BYTES);
        try {
            session = SshUtil.getSshSession(sc, Math.min(20_000L, timeoutSec * 1000L));
            exec = session.createExecChannel(command);
            exec.setOut(out);
            exec.setErr(err);
            exec.open().verify(OPEN_CHANNEL_TIMEOUT_MS);

            long deadline = start + timeoutSec * 1000L;
            boolean closed = false;
            while (!cancelledSupplier.getAsBoolean()) {
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) {
                    break;
                }
                Set<ClientChannelEvent> events = exec.waitFor(
                        EnumSet.of(ClientChannelEvent.CLOSED), Math.min(500L, remaining));
                if (events != null && events.contains(ClientChannelEvent.CLOSED)) {
                    closed = true;
                    break;
                }
            }

            long elapsed = System.currentTimeMillis() - start;
            String outText = decode(out.toBytes(), sc.getCharset()).trim();
            String errText = decode(err.toBytes(), sc.getCharset()).trim();
            StringBuilder combined = new StringBuilder();
            if (!outText.isEmpty()) {
                combined.append(outText);
            }
            if (!errText.isEmpty()) {
                if (combined.length() > 0) {
                    combined.append("\n");
                }
                combined.append("[stderr] ").append(errText);
            }

            if (cancelledSupplier.getAsBoolean()) {
                try {
                    exec.close(true);
                } catch (Exception ignored) {
                }
                return new JSONObject()
                        .put("success", false)
                        .put("cancelled", true)
                        .put("error", "SSH命令已取消")
                        .put("partialOutput", abbreviate(combined.toString(), MAX_OUTPUT_CHARS))
                        .put("elapsedMs", elapsed)
                        .toString();
            }

            if (!closed) {
                try {
                    exec.close(true);
                } catch (Exception ignored) {
                }
                return new JSONObject()
                        .put("success", false)
                        .put("timedOut", true)
                        .put("error", "命令超过 " + timeoutSec + " 秒未结束，已终止。若是持续跟踪/交互命令请改用一次性输出（如 tail -n 200 或加统计次数）")
                        .put("partialOutput", abbreviate(combined.toString(), MAX_OUTPUT_CHARS))
                        .put("elapsedMs", elapsed)
                        .toString();
            }

            Integer exitStatus = exec.getExitStatus();
            String output = combined.toString();
            boolean charTruncated = output.length() > MAX_OUTPUT_CHARS;
            return new JSONObject()
                    .put("success", true)
                    .put("host", sc.getHost() == null ? "" : sc.getHost())
                    .put("exitCode", exitStatus == null ? -1 : exitStatus)
                    .put("output", charTruncated ? output.substring(0, MAX_OUTPUT_CHARS) + "…" : output)
                    .put("truncated", out.isTruncated() || err.isTruncated() || charTruncated)
                    .put("elapsedMs", elapsed)
                    .toString();
        } catch (Exception e) {
            if (cancelledSupplier.getAsBoolean()) {
                return errorJson("SSH命令已取消");
            }
            log.warn("SSH read-only command failed on host {}: {}", sc.getHost(), e.toString());
            return errorJson("SSH连接或命令执行失败: " + rootMessage(e));
        } finally {
            if (exec != null) {
                try {
                    exec.close(false);
                } catch (Exception ignored) {
                }
            }
            if (session != null) {
                SshUtil.disConnect(session);
            }
        }
    }

    static String rejectReason(String command) {
        if (command == null || command.isBlank()) {
            return "命令不能为空";
        }
        if (command.indexOf('\0') >= 0 || command.contains("`") || command.contains("$(")) {
            return "不支持命令替换（反引号或 $()）或特殊控制字符";
        }
        String withoutRedirMerge = command.replace("2>&1", " ").replace("1>&2", " ");
        String unquoted = stripQuotedText(withoutRedirMerge);
        if (unquoted.contains(">") || unquoted.contains("<>")) {
            return "禁止输出重定向（> 或 <>）写入文件";
        }
        for (Rule rule : FORBIDDEN_RULES) {
            if (rule.pattern().matcher(unquoted).find()) {
                return rule.label();
            }
        }
        boolean hasAwk = Pattern.compile("\\bawk\\b", Pattern.CASE_INSENSITIVE).matcher(unquoted).find();
        if (hasAwk && (command.contains(">") || Pattern.compile("system\\s*\\(", Pattern.CASE_INSENSITIVE).matcher(command).find())) {
            return "awk 内禁止输出重定向或调用 system()";
        }
        return null;
    }

    private static String stripQuotedText(String text) {
        StringBuilder sb = new StringBuilder(text.length());
        int i = 0;
        int n = text.length();
        while (i < n) {
            char c = text.charAt(i);
            if (c == '\'' || c == '"') {
                i++;
                while (i < n) {
                    char ch = text.charAt(i);
                    if (ch == '\\' && c == '"' && i + 1 < n) {
                        i += 2;
                        continue;
                    }
                    if (ch == c) {
                        i++;
                        break;
                    }
                    i++;
                }
                sb.append(' ');
            } else if (c == '\\' && i + 1 < n) {
                sb.append(text.charAt(i + 1));
                i += 2;
            } else {
                sb.append(c);
                i++;
            }
        }
        return sb.toString();
    }

    private static Charset resolveCharset(String charsetName) {
        if (charsetName == null || charsetName.isBlank()) {
            return StandardCharsets.UTF_8;
        }
        try {
            return Charset.forName(charsetName.trim());
        } catch (Exception e) {
            return StandardCharsets.UTF_8;
        }
    }

    private static String decode(byte[] bytes, String charsetName) {
        return new String(bytes, resolveCharset(charsetName));
    }

    private static SshConnect findSavedSshConnection(String ref) {
        if (ref == null || ref.isBlank()) {
            return null;
        }
        List<SshConnect> all;
        try {
            all = LocalDbRepository.getAllSsh();
        } catch (Exception e) {
            return null;
        }
        return findInList(all, ref);
    }

    static SshConnect findInList(List<SshConnect> all, String ref) {
        if (ref == null || ref.isBlank() || all == null) {
            return null;
        }
        String key = ref.trim();
        Integer numericId = null;
        try {
            numericId = Integer.parseInt(key);
        } catch (NumberFormatException ignored) {
        }
        for (SshConnect sc : all) {
            if (sc == null) {
                continue;
            }
            if (numericId != null && sc.getId() == numericId) {
                return sc;
            }
            if (sc.getName() != null && sc.getName().equalsIgnoreCase(key)) {
                return sc;
            }
        }
        SshConnect uniquePartial = null;
        int partialCount = 0;
        String lower = key.toLowerCase(Locale.ROOT);
        for (SshConnect sc : all) {
            if (sc != null && sc.getName() != null
                    && sc.getName().toLowerCase(Locale.ROOT).contains(lower)) {
                uniquePartial = sc;
                partialCount++;
            }
        }
        return partialCount == 1 ? uniquePartial : null;
    }

    private static final class BoundedOutputStream extends OutputStream {
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        private final int maxBytes;
        private boolean truncated;

        BoundedOutputStream(int maxBytes) {
            this.maxBytes = maxBytes;
        }

        @Override
        public synchronized void write(int b) {
            if (buffer.size() < maxBytes) {
                buffer.write(b);
            } else {
                truncated = true;
            }
        }

        @Override
        public synchronized void write(byte[] b, int off, int len) {
            if (b == null) {
                return;
            }
            int allowed = Math.min(len, maxBytes - buffer.size());
            if (allowed > 0) {
                buffer.write(b, off, allowed);
            }
            if (allowed < len) {
                truncated = true;
            }
        }

        synchronized byte[] toBytes() {
            return buffer.toByteArray();
        }

        synchronized boolean isTruncated() {
            return truncated;
        }
    }

    String recordToolDigest(String toolName, String resultJson) {
        String compact = resultJson == null ? "" : resultJson.replaceAll("\\s+", " ").trim();
        String entry = toolName + " => " + abbreviate(compact, 1500);
        synchronized (toolDigest) {
            toolDigest.add(entry);
            while (toolDigest.size() > 16) {
                toolDigest.remove(0);
            }
        }
        return resultJson;
    }

    String toolDigestText() {
        StringBuilder sb = new StringBuilder();
        synchronized (toolDigest) {
            for (int i = 0; i < toolDigest.size(); i++) {
                sb.append(i + 1).append(". ").append(toolDigest.get(i)).append("\n");
            }
        }
        return sb.toString();
    }

    private void notifyProgress(String message) {
        if (progressListener != null && !cancelledSupplier.getAsBoolean()) {
            try {
                progressListener.accept(message);
            } catch (Exception ignored) {
            }
        }
    }

    private static String errorJson(String message) {
        return new JSONObject().put("success", false).put("error", abbreviate(message, 600)).toString();
    }

    private static String rootMessage(Throwable t) {
        String msg = null;
        for (Throwable cur = t; cur != null; cur = cur.getCause()) {
            if (cur.getMessage() != null && !cur.getMessage().isBlank()) {
                msg = cur.getMessage();
            }
        }
        return msg != null ? msg.replaceAll("\\s+", " ").trim() : String.valueOf(t);
    }

    private static String abbreviate(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static String safeText(String s) {
        return s == null ? "" : abbreviate(s, 100);
    }
}
