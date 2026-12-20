package com.dbboys.dialect.gbase8s.inspection;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


/**
 * 解析 GBase 8s 巡检数据目录（GBase8schk.sh 生成的 GBase8schk_<实例>_<时间戳> 目录）
 * 中的 .unl / onstat 输出文件，生成 {@link InspectionData}。
 * 所有解析均做容错处理：文件缺失或格式不符时保留默认值，不抛出异常。
 */
public final class InspectionDataParser {
    private static final Logger log = LogManager.getLogger(InspectionDataParser.class);

    private InspectionDataParser() {
    }

    /** online.log 中关注的异常关键字（整词匹配，忽略大小写） */
    private static final Pattern BAD_KEYWORD =
            Pattern.compile(".*\\b(assert|err|error|fail|failed|failure|full)\\b.*",
                    Pattern.CASE_INSENSITIVE);
    /** 逻辑日志 flags 形态，长度随版本不同，例如 U-B----、U------、U-B---------、U---C-L---R-、A----------- */
    private static final Pattern LOG_FLAGS = Pattern.compile("[UFCA][-A-Z]{2,}");
    private static final Pattern SIZE_PATTERN = Pattern.compile("([0-9.]+)([KMGT]?)B?");

    public static InspectionData parse(Path dir) {
        InspectionData data = new InspectionData();
        data.dirName = dir.getFileName() == null ? "" : dir.getFileName().toString();
        parseDirName(data);
        parseSqlhosts(data, dir.resolve("sqlhosts.unl"));
        parseOnstatV(data, dir.resolve("onstat_V.unl"));
        parseOnstatP(data, dir.resolve("onstat_p.unl"));
        parseVmstat(data, dir.resolve("vmstat.unl"));
        parseOsi(data, dir.resolve("onstat_g_osi.unl"));
        parseMachine(data, dir.resolve("machine.unl"));
        data.instanceContent = contentOf(dir.resolve("instance.unl"));
        parseCluster(data, dir.resolve("onstat_g_cluster.unl"));
        parseSeg(data, dir.resolve("onstat_g_seg.unl"));
        parseOnlineLog(data, dir.resolve("online.log"));
        parseOnstatL(data, dir.resolve("onstat_l.unl"));
        // 逻辑日志总数按 logicallog.unl 的总行数算
        List<String> ll = readLines(dir.resolve("logicallog.unl"));
        if (ll != null) {
            int rows = 0;
            for (String line : ll) {
                if (line.contains("|")) {
                    rows++;
                }
            }
            if (rows > 0) {
                data.logicalLogTotal = rows;
            }
        }
        parseArc(data, dir.resolve("onstat_g_arc.unl"));
        parseOnstatD(data, dir.resolve("onstat_d.unl"));
        parseDbspace(data, dir.resolve("dbspace.unl"));
        parseOnstatF(data, dir.resolve("onstat_F.unl"));
        parseCkp(data, dir.resolve("onstat_g_ckp.unl"));
        parseIoq(data, dir.resolve("onstat_g_ioq.unl"));
        parseTabIo(data, dir.resolve("tab_io.unl"));
        parseTabSpace(data, dir.resolve("tab_space.unl"));
        parseTabLock(data, dir.resolve("tab_lock.unl"));
        parseDatabase(data, dir.resolve("database.unl"));
        parseStats(data, dir);
        return data;
    }

    /** GBase8schk_<实例名>_<yyyyMMddHHmmss> */
    private static void parseDirName(InspectionData data) {
        Matcher m = Pattern.compile("^GBase8schk_(.+?)_(\\d{14})$").matcher(data.dirName);
        if (m.matches()) {
            data.instanceName = m.group(1);
            data.inspectTimeRaw = m.group(2);
        }
    }

    /** 在同级目录中寻找同实例、时间早于本次的最新一个 GBase8schk_<实例>_<时间戳> 目录，无则返回空串 */
    public static String findPreviousDir(Path currentDir) {
        if (currentDir == null || !Files.isDirectory(currentDir)) {
            return "";
        }
        Path namePath = currentDir.getFileName();
        if (namePath == null) {
            return "";
        }
        Matcher m = Pattern.compile("^GBase8schk_(.+?)_(\\d{14})$")
                .matcher(namePath.toString());
        if (!m.matches()) {
            return "";
        }
        String instance = m.group(1);
        String timestamp = m.group(2);
        Path parent = currentDir.getParent();
        if (parent == null) {
            return "";
        }
        java.io.File[] siblings = parent.toFile()
                .listFiles((d, n) -> n.startsWith("GBase8schk_" + instance + "_"));
        if (siblings == null) {
            return "";
        }
        List<java.io.File> candidates = new ArrayList<>();
        for (java.io.File sibling : siblings) {
            if (!sibling.isDirectory() || sibling.equals(currentDir.toFile())) {
                continue;
            }
            Matcher sm = Pattern.compile("^GBase8schk_.+?_(\\d{14})$")
                    .matcher(sibling.getName());
            if (sm.matches() && sm.group(1).compareTo(timestamp) < 0) {
                candidates.add(sibling);
            }
        }
        return candidates.stream()
                .max(java.util.Comparator.comparing(java.io.File::getName))
                .map(java.io.File::getAbsolutePath)
                .orElse("");
    }

    /** 读取文件全部行，文件不存在返回 null；依次尝试 UTF-8 / GBK 解码 */
    private static List<String> readLines(Path file) {
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            byte[] bytes = Files.readAllBytes(file);
            String utf8 = new String(bytes, StandardCharsets.UTF_8);
            if (utf8.indexOf('\uFFFD') < 0) {
                return utf8.lines().toList();
            }
            return new String(bytes, Charset.forName("GBK")).lines().toList();
        } catch (IOException e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return null;
        }
    }

    /** onstat -V：GBase Database Server Version 12.10.FC4G1AEE_2.2.0_1X6_2 Software Serial Number AAA#B000000 */
    private static void parseOnstatV(InspectionData data, Path file) {
        List<String> lines = readLines(file);
        if (lines == null || lines.isEmpty()) {
            return;
        }
        String first = lines.get(0).trim();
        Matcher m = Pattern.compile("GBase Database Server Version (.+?)(?:\\s+Software Serial Number.*)?$")
                .matcher(first);
        if (m.find()) {
            data.serverFullVersion = m.group(1).trim();
        } else if (!first.isEmpty()) {
            // 旧版 onstat -V 直接输出版本串，如 GBase8sV8.8_3.6.5_2L1_13
            data.serverFullVersion = first;
        }
    }

    /** sqlhosts.unl：取第一列与实例名精确匹配行的第三列（IP/主机名） */
    private static void parseSqlhosts(InspectionData data, Path file) {
        List<String> lines = readLines(file);
        if (lines == null || data.instanceName.isEmpty()) {
            return;
        }
        for (String line : lines) {
            String[] cols = line.trim().split("\\|", -1);
            if (cols.length >= 3 && cols[0].trim().equals(data.instanceName)) {
                data.sqlhostsIp = cols[2].trim();
                return;
            }
        }
    }

    /** 新版头行：GBase Database Server Version 12.10.FC4G1AEE -- On-Line -- Up 87 days 01:04:12 -- 193658752 Kbytes */
    private static final Pattern HEADER_VERSION = Pattern.compile(
            "Database Server Version (.+?) -- (.+?) -- Up (.+?) --\\s*(\\d+) Kbytes");
    /** 旧版头行（Informix 风格，如 8s V8.8）：gbase01: On-Line -- Up 1 days 21:44:33 -- 2164648 Kbytes */
    private static final Pattern HEADER_PLAIN = Pattern.compile(
            "^\\s*\\S+:\\s*(.+?) -- Up (.+?) --\\s*(\\d+) Kbytes");

    /** onstat 头行解析：兼容新版带版本号和旧版“实例名:”两种格式 */
    private static void parseHeader(InspectionData data, String line) {
        Matcher m = HEADER_VERSION.matcher(line);
        if (m.find()) {
            data.serverVersion = m.group(1).trim();
            applyHeader(data, m.group(2), m.group(3), m.group(4));
            return;
        }
        m = HEADER_PLAIN.matcher(line);
        if (m.find()) {
            applyHeader(data, m.group(1), m.group(2), m.group(3));
        }
    }

    private static void applyHeader(InspectionData data, String status, String upText, String kbytes) {
        data.instanceStatus = status.trim();
        data.upTimeText = upText.trim();
        data.sharedMemoryKb = Long.parseLong(kbytes.trim());
        Matcher d = Pattern.compile("(\\d+)\\s+days?").matcher(data.upTimeText);
        if (d.find()) {
            data.upDays = Double.parseDouble(d.group(1));
        } else {
            // Up HH:MM:SS 不足一天
            data.upDays = 0;
        }
    }

    /** 读取文件内容并连接为多行文本（去掉末尾空行），文件不存在返回空串 */
    private static String contentOf(Path file) {
        List<String> lines = readLines(file);
        if (lines == null) {
            return "";
        }
        int end = lines.size();
        while (end > 0 && lines.get(end - 1).isBlank()) {
            end--;
        }
        return String.join("\n", lines.subList(0, end));
    }

    private static void parseOnstatP(InspectionData data, Path file) {
        List<String> lines = readLines(file);
        if (lines == null) {
            return;
        }
        data.onstatPContent = contentOf(file);
        for (String line : lines) {
            if (!line.isBlank()) {
                data.onstatPFirstLine = line.trim();
                break;
            }
        }
        String prevHeader = null;
        String[] isamtotCols = null;
        for (String line : lines) {
            parseHeader(data, line);
            String t = line.trim();
            if (prevHeader != null && !t.isEmpty()) {
                String[] tokens = t.split("\\s+");
                if ("ovlock".equals(prevHeader)) {
                    data.ovlock = parseLong(tokenAt(tokens, 0));
                    data.ovuserthread = parseLong(tokenAt(tokens, 1));
                    data.ovbuff = parseLong(tokenAt(tokens, 2));
                } else if ("isamtot".equals(prevHeader)) {
                    // 按表头列名定位列号，取数据行同列号的值：
                    // 新版无 begin 列（9 列），旧版（8s V8.8）表头含 begin 且 rollbk 值可能缺失
                    data.commitCount = parseLong(tokenAt(tokens, columnIndex(isamtotCols, "commit")));
                    data.rollbkCount = parseLong(tokenAt(tokens, columnIndex(isamtotCols, "rollbk")));
                }
                prevHeader = null;
            }
            if (t.startsWith("ovlock")) {
                prevHeader = "ovlock";
            } else if (t.startsWith("isamtot")) {
                prevHeader = "isamtot";
                isamtotCols = t.split("\\s+");
            }
        }
    }

    /** 表头列名下标，未找到返回 -1 */
    private static int columnIndex(String[] cols, String name) {
        if (cols != null) {
            for (int i = 0; i < cols.length; i++) {
                if (name.equals(cols[i])) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static void parseVmstat(InspectionData data, Path file) {
        List<String> lines = readLines(file);
        if (lines == null) {
            return;
        }
        data.vmstatContent = contentOf(file);
        double sum = 0;
        int n = 0;
        for (String line : lines) {
            String t = line.trim();
            if (t.isEmpty() || t.startsWith("procs") || t.startsWith("r")) {
                continue;
            }
            String[] tokens = t.split("\\s+");
            if (tokens.length >= 17 && isNumber(tokens[14])) {
                // us sy id wa st → id 为第 15 列（0 基 14）
                sum += Double.parseDouble(tokens[14]);
                n++;
            }
        }
        if (n > 0) {
            data.cpuIdleAvg = sum / n;
        }
    }

    private static void parseOsi(InspectionData data, Path file) {
        List<String> lines = readLines(file);
        if (lines == null) {
            return;
        }
        data.osiContent = contentOf(file);
        for (String line : lines) {
            String t = line.trim();
            if (t.startsWith("System memory") && !t.contains("page")) {
                data.memoryTotalMb = firstLong(t);
            } else if (t.startsWith("System free memory")) {
                data.memoryFreeMb = firstLong(t);
            } else if (t.startsWith("OS Name")) {
                data.osName = valueAfterLabel(t);
            } else if (t.startsWith("OS Release")) {
                data.osRelease = valueAfterLabel(t);
            } else if (t.startsWith("OS Node Name")) {
                data.hostName = valueAfterLabel(t);
            } else if (t.startsWith("OS Machine")) {
                data.osArch = valueAfterLabel(t);
            } else if (t.startsWith("Number of processors")) {
                data.cpuCount = (int) firstLong(t);
            }
        }
    }

    /** machine.unl 单行：os|release|node|version|arch|cpus|online_cpus|pagesize|membytes|freemembytes|... */
    private static void parseMachine(InspectionData data, Path file) {
        List<String> lines = readLines(file);
        if (lines == null || lines.isEmpty()) {
            return;
        }
        for (String line : lines) {
            String[] cols = line.trim().split("\\|", -1);
            if (cols.length < 10) {
                continue;
            }
            if (data.osName.isEmpty()) {
                data.osName = cols[0].trim();
            }
            if (data.osRelease.isEmpty()) {
                data.osRelease = cols[1].trim();
            }
            if (data.hostName.isEmpty()) {
                data.hostName = cols[2].trim();
            }
            if (data.osArch.isEmpty()) {
                data.osArch = cols[4].trim();
            }
            if (data.cpuCount < 0) {
                data.cpuCount = (int) parseLong(cols[5].trim());
            }
            if (data.memoryTotalMb < 0) {
                data.memoryTotalMb = parseLong(cols[8].trim()) / 1024 / 1024;
            }
            if (data.memoryFreeMb < 0) {
                data.memoryFreeMb = parseLong(cols[9].trim()) / 1024 / 1024;
            }
            return;
        }
    }

    private static void parseCluster(InspectionData data, Path file) {
        List<String> lines = readLines(file);
        if (lines == null) {
            return;
        }
        data.clusterContent = contentOf(file);
        boolean inServers = false;
        for (String line : lines) {
            String t = line.trim();
            if (t.startsWith("Server") && t.contains("Status")) {
                inServers = true;
                continue;
            }
            if (inServers && !t.isEmpty() && !t.startsWith("(")) {
                String[] tokens = t.split("\\s+");
                if (tokens.length >= 3 && t.contains(",")) {
                    String status = tokens[tokens.length - 1];
                    data.clusterPresent = true;
                    data.clusterNodes.add(new String[]{tokens[0], status});
                    String upper = status.toUpperCase();
                    if (upper.contains("SDS")) {
                        data.clusterNodeTypes.add("SDS");
                    } else if (upper.contains("RSS")) {
                        data.clusterNodeTypes.add("RSS");
                    } else {
                        data.clusterNodeTypes.add("HDR");
                    }
                }
            }
        }
    }

    private static void parseSeg(InspectionData data, Path file) {
        List<String> lines = readLines(file);
        if (lines == null) {
            return;
        }
        data.segContent = contentOf(file);
        boolean header = false;
        int count = 0;
        for (String line : lines) {
            String t = line.trim();
            if (t.startsWith("id") && t.contains("class")) {
                header = true;
                continue;
            }
            if (!header || t.isEmpty() || t.startsWith("Total") || t.startsWith("(*")) {
                continue;
            }
            String[] tokens = t.split("\\s+");
            if (tokens.length >= 6 && tokens[5].equals("V")) {
                count++;
            }
        }
        data.virtualSegmentCount = count;
    }

    private static void parseOnlineLog(InspectionData data, Path file) {
        List<String> lines = readLines(file);
        if (lines == null) {
            return;
        }
        data.onlineLogPresent = true;
        // 备份耗时：Level x Archive started 为开始，最后一个 Archive on ... Completed 为结束
        Pattern started = Pattern.compile(".*?(\\d{2}:\\d{2}:\\d{2})\\s+Level \\d+ Archive started.*");
        // 完成行除 "Completed." 外还有 SDS/RSS 节点的 "completed without being recorded."，忽略大小写
        Pattern completed = Pattern.compile(".*?(\\d{2}:\\d{2}:\\d{2})\\s+Archive on .+? completed\\b.*",
                Pattern.CASE_INSENSITIVE);
        // 备份中断（ABORTED.）不计入耗时，丢弃未完成的开始时间
        Pattern aborted = Pattern.compile(".*?\\d{2}:\\d{2}:\\d{2}\\s+Archive on .+ ABORTED\\..*");
        // 检查点行：HH:MM:SS  Sun Nov 15 - loguniq 50589, ...（提供日期与 loguniq 对应关系）
        // 部分版本 online.log 行首还带日期，如 12/10/26 01:09:02  Thu Dec 10 - loguniq 1, ...
        Pattern ckpLine = Pattern.compile("^(?:\\d{2}/\\d{2}/\\d{2}\\s+)?\\d{2}:\\d{2}:\\d{2}\\s+\\w{3}\\s+(\\w{3})\\s+(\\d{1,2})\\s+-\\s+loguniq\\s+(\\d+)");
        // 逻辑日志切换行：HH:MM:SS  Logical Log 50589 Complete, ...
        Pattern logComplete = Pattern.compile("Logical Log (\\d+) Complete");
        String sessionStart = null;
        String sessionEnd = null;
        boolean lastWasCompleted = false;
        String firstCkpDate = null;
        String lastCkpDate = null;
        long firstLog = -1;
        long lastLog = -1;
        long firstLogUniq = -1;
        long lastLogUniq = -1;
        for (String line : lines) {
            String lower = line.toLowerCase();
            if (lower.contains("modified")) {
                data.paramsModified = true;
                if (data.paramModifiedLines.size() < 20) {
                    data.paramModifiedLines.add(line.trim());
                }
            }
            if (data.onlineLogBadLines.size() < 20 && BAD_KEYWORD.matcher(line.trim()).matches()) {
                // 排除误报：时间戳开头的正常检查点/统计行含 full 的情况较少，原样保留供人工判断
                data.onlineLogBadLines.add(line.trim());
            }
            Matcher s = started.matcher(line);
            if (s.matches()) {
                if (sessionStart == null || lastWasCompleted) {
                    sessionStart = s.group(1);
                }
                lastWasCompleted = false;
                continue;
            }
            Matcher c = completed.matcher(line);
            if (c.matches()) {
                sessionEnd = c.group(1);
                lastWasCompleted = true;
                continue;
            }
            if (aborted.matcher(line).matches()) {
                sessionStart = null;
                lastWasCompleted = false;
                continue;
            }
            Matcher ck = ckpLine.matcher(line);
            if (ck.find()) {
                String date = ck.group(1) + " " + ck.group(2);
                if (firstCkpDate == null) {
                    firstCkpDate = date;
                }
                lastCkpDate = date;
                long uniq = Long.parseLong(ck.group(3));
                if (firstLogUniq < 0) {
                    firstLogUniq = uniq;
                }
                lastLogUniq = uniq;
            }
            Matcher lc = logComplete.matcher(line);
            if (lc.find()) {
                long n = Long.parseLong(lc.group(1));
                if (firstLog < 0) {
                    firstLog = n;
                }
                lastLog = n;
            }
        }
        if (sessionStart != null && sessionEnd != null) {
            int startSec = secondsOfDay(sessionStart);
            int endSec = secondsOfDay(sessionEnd);
            if (endSec < startSec) {
                endSec += 24 * 3600; // 跨午夜
            }
            data.backupDurationSeconds = endSec - startSec;
        }
        // 平均每天使用日志数：online.log 覆盖的整天数期间使用的逻辑日志数求平均
        computeAvgLogsPerDay(data, firstCkpDate, lastCkpDate, firstLog, lastLog, firstLogUniq, lastLogUniq);
    }

    /** 按 online.log 日期跨度（整天数，如 1 号到 10 号算 9 天）与 Logical Log Complete 数量求日均；
     *  无 Logical Log Complete 行时（如 SDS 节点）用检查点行的 loguniq 差值估算 */
    private static void computeAvgLogsPerDay(InspectionData data, String firstDate, String lastDate,
                                             long firstLog, long lastLog, long firstLogUniq, long lastLogUniq) {
        long logsUsed;
        if (firstLog >= 0 && lastLog >= firstLog) {
            logsUsed = lastLog - firstLog + 1;
        } else if (firstLogUniq >= 0 && lastLogUniq >= firstLogUniq) {
            logsUsed = lastLogUniq - firstLogUniq;
        } else {
            return;
        }
        if (firstDate == null || lastDate == null) {
            return;
        }
        java.util.Map<String, Integer> months = java.util.Map.ofEntries(
                Map.entry("Jan", 1), Map.entry("Feb", 2), Map.entry("Mar", 3), Map.entry("Apr", 4),
                Map.entry("May", 5), Map.entry("Jun", 6), Map.entry("Jul", 7), Map.entry("Aug", 8),
                Map.entry("Sep", 9), Map.entry("Oct", 10), Map.entry("Nov", 11), Map.entry("Dec", 12));
        Integer m1 = months.get(firstDate.split(" ")[0]);
        Integer m2 = months.get(lastDate.split(" ")[0]);
        if (m1 == null || m2 == null) {
            return;
        }
        int d1 = Integer.parseInt(firstDate.split(" ")[1]);
        int d2 = Integer.parseInt(lastDate.split(" ")[1]);
        int year = data.inspectTimeRaw.length() >= 4
                ? Integer.parseInt(data.inspectTimeRaw.substring(0, 4)) : java.time.LocalDate.now().getYear();
        java.time.LocalDate start = java.time.LocalDate.of(year, m1, d1);
        java.time.LocalDate inspectDate = data.inspectTimeRaw.length() == 14
                ? java.time.LocalDate.of(year, Integer.parseInt(data.inspectTimeRaw.substring(4, 6)),
                        Integer.parseInt(data.inspectTimeRaw.substring(6, 8)))
                : java.time.LocalDate.now();
        if (start.isAfter(inspectDate)) {
            start = start.minusYears(1); // online.log 起始日期晚于巡检日期，说明是上一年
        }
        java.time.LocalDate end = java.time.LocalDate.of(start.getYear(), m2, d2);
        if (end.isBefore(start)) {
            end = end.plusYears(1); // 跨年
        }
        long days = java.time.temporal.ChronoUnit.DAYS.between(start, end);
        if (days < 1) {
            days = 1;
        }
        data.avgLogsPerDay = logsUsed * 1.0 / days;
    }

    private static int secondsOfDay(String hms) {
        String[] parts = hms.split(":");
        return Integer.parseInt(parts[0]) * 3600 + Integer.parseInt(parts[1]) * 60 + Integer.parseInt(parts[2]);
    }

    private static void parseOnstatL(InspectionData data, Path file) {
        List<String> lines = readLines(file);
        if (lines == null) {
            return;
        }
        boolean inLogs = false;
        int total = 0;
        int notArchived = 0;
        List<Integer> cFlagLines = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            String t = lines.get(i).trim();
            if (t.startsWith("address") && t.contains("uniqid")) {
                inLogs = true;
                continue;
            }
            if (!inLogs || t.isEmpty()) {
                continue;
            }
            String[] tokens = t.split("\\s+");
            if (tokens.length >= 3 && LOG_FLAGS.matcher(tokens[2]).matches()) {
                total++;
                // U 开头且不含 B 标记（形如 U--…）为未归档；A（新增空闲）、F（空闲）不算
                if (tokens[2].startsWith("U") && !tokens[2].contains("B")) {
                    notArchived++;
                }
                if (tokens[2].contains("C")) {
                    cFlagLines.add(i);
                }
            }
        }
        data.logicalLogTotal = total;
        data.logicalLogNotArchived = notArchived;
        // flags 含 C 标记的行及其前后各 10 行
        if (!cFlagLines.isEmpty()) {
            java.util.Set<Integer> keep = new java.util.TreeSet<>();
            for (int idx : cFlagLines) {
                for (int j = Math.max(0, idx - 10); j <= Math.min(lines.size() - 1, idx + 10); j++) {
                    keep.add(j);
                }
            }
            StringBuilder sb = new StringBuilder();
            for (int j : keep) {
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(lines.get(j));
            }
            data.llogCFlagContext = sb.toString();
        } else {
            data.llogCFlagContext = contentOf(file);
        }
    }

    private static void parseArc(InspectionData data, Path file) {
        List<String> lines = readLines(file);
        if (lines == null) {
            return;
        }
        data.arcContent = contentOf(file);
        boolean inRows = false;
        Pattern datePat = Pattern.compile("\\d{2}/\\d{2}/\\d{4}\\.\\d{2}:\\d{2}");
        for (String line : lines) {
            String t = line.trim();
            if (t.startsWith("name") && t.contains("date")) {
                inRows = true;
                continue;
            }
            if (!inRows || t.isEmpty()) {
                continue;
            }
            String[] tokens = t.split("\\s+");
            if (tokens.length >= 4 && datePat.matcher(tokens[3]).matches()) {
                // 记录最后出现的备份时间（dbspace 通常同一时间备份）
                data.lastBackupDate = tokens[3];
            }
        }
    }

    private static void parseOnstatD(InspectionData data, Path file) {
        List<String> lines = readLines(file);
        if (lines == null) {
            return;
        }
        data.onstatDContent = contentOf(file);
        boolean inChunks = false;
        int total = 0;
        int down = 0;
        for (String line : lines) {
            String t = line.trim();
            if (t.equals("Chunks")) {
                inChunks = true;
                continue;
            }
            if (!inChunks || t.isEmpty()) {
                continue;
            }
            String[] tokens = t.split("\\s+");
            // address chunk/dbs offset size free [bpages] flags pathname
            if (tokens.length >= 7 && tokens[0].matches("[0-9a-f]+") && tokens[tokens.length - 2].matches("[A-Z-]{4,6}")) {
                String flags = tokens[tokens.length - 2];
                total++;
                if (flags.contains("D")) {
                    down++;
                }
            }
        }
        data.chunkTotal = total;
        data.chunkDownCount = down;
    }

    private static void parseDbspace(InspectionData data, Path file) {
        List<String> lines = readLines(file);
        if (lines == null) {
            return;
        }
        for (String line : lines) {
            String[] cols = line.trim().split("\\|", -1);
            if (cols.length < 7 || cols[0].trim().isEmpty()) {
                continue;
            }
            InspectionData.DbspaceRow row = new InspectionData.DbspaceRow();
            row.num = cols[0].trim();
            row.name = col(cols, 1);
            row.type = col(cols, 2);
            row.totalSize = col(cols, 3);
            row.freeSize = col(cols, 4);
            row.usedPct = col(cols, 5);
            row.pageSize = col(cols, 6);
            row.nchunks = col(cols, 7);
            row.totalGb = sizeToGb(row.totalSize);
            row.freeGb = sizeToGb(row.freeSize);
            data.dbspaces.add(row);
        }
    }

    private static void parseOnstatF(InspectionData data, Path file) {
        List<String> lines = readLines(file);
        if (lines == null) {
            return;
        }
        data.onstatFContent = contentOf(file);
        boolean header = false;
        for (String line : lines) {
            String t = line.trim();
            if (t.startsWith("Fg Writes")) {
                header = true;
                continue;
            }
            if (header && !t.isEmpty()) {
                String[] tokens = t.split("\\s+");
                if (tokens.length >= 3 && isNumber(tokens[0])) {
                    data.fgWrites = parseLong(tokens[0]);
                    data.lruWrites = parseLong(tokens[1]);
                    return;
                }
                header = false;
            }
        }
    }

    private static void parseCkp(InspectionData data, Path file) {
        List<String> lines = readLines(file);
        if (lines == null) {
            return;
        }
        data.ckpContent = contentOf(file);
        double max = -1;
        for (String line : lines) {
            String t = line.trim();
            String[] tokens = t.split("\\s+");
            // Interval Time Trigger LSN Total ... → Total Time 为第 5 列
            if (tokens.length >= 5 && tokens[0].matches("\\d+") && tokens[1].matches("\\d{2}:\\d{2}:\\d{2}")
                    && isNumber(tokens[4])) {
                max = Math.max(max, Double.parseDouble(tokens[4]));
            }
        }
        data.checkpointMaxSeconds = max;
    }

    private static void parseIoq(InspectionData data, Path file) {
        List<String> lines = readLines(file);
        if (lines == null) {
            return;
        }
        data.ioqContent = contentOf(file);
        boolean inQueues = false;
        long max = -1;
        for (String line : lines) {
            String t = line.trim();
            if (t.startsWith("q name/id")) {
                inQueues = true;
                continue;
            }
            if (!inQueues || t.isEmpty()) {
                continue;
            }
            String[] tokens = t.split("\\s+");
            if (tokens.length >= 4 && tokens[1].matches("\\d+") && tokens[3].matches("\\d+")) {
                max = Math.max(max, Long.parseLong(tokens[3]));
            }
        }
        data.ioqMaxLen = max;
    }

    private static void parseTabIo(InspectionData data, Path file) {
        List<String> lines = readLines(file);
        if (lines == null) {
            return;
        }
        for (String line : lines) {
            String[] cols = line.trim().split("\\|", -1);
            if (cols.length >= 12 && !cols[0].trim().isEmpty()) {
                data.tabIoRows.add(cols);
            }
        }
    }

    private static void parseTabSpace(InspectionData data, Path file) {
        List<String> lines = readLines(file);
        if (lines == null) {
            return;
        }
        for (String line : lines) {
            String[] cols = line.trim().split("\\|", -1);
            if (cols.length >= 12 && !cols[0].trim().isEmpty()) {
                InspectionData.TabSpaceRow row = new InspectionData.TabSpaceRow();
                row.cols = cols;
                row.totalMb = sizeToMb(col(cols, 8));
                data.tabSpaceRows.add(row);
            }
        }
    }

    private static void parseTabLock(InspectionData data, Path file) {
        List<String> lines = readLines(file);
        if (lines == null) {
            return;
        }
        for (String line : lines) {
            String[] cols = line.trim().split("\\|", -1);
            if (cols.length >= 5 && !cols[0].trim().isEmpty()) {
                data.tabLockRows.add(cols);
                data.deadlockTotal += parseLong(col(cols, 4));
            }
        }
    }

    private static void parseDatabase(InspectionData data, Path file) {
        List<String> lines = readLines(file);
        if (lines == null) {
            return;
        }
        data.databaseContent = contentOf(file);
        for (String line : lines) {
            String[] cols = line.trim().split("\\|", -1);
            if (cols.length >= 5 && !cols[0].trim().isEmpty()) {
                data.databaseRows.add(cols);
            }
        }
    }

    /** *_stat.unl：tabname|created|nrows|realrows|locklevel|ustlowts|idxname|index_cols|nunique，按表名去重 */
    private static void parseStats(InspectionData data, Path dir) {
        try (var stream = Files.list(dir)) {
            stream.filter(p -> p.getFileName().toString().endsWith("_stat.unl"))
                    .sorted()
                    .forEach(p -> parseOneStat(data, p));
        } catch (IOException e) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", e);
            // 目录不可读时忽略统计文件
        }
    }

    private static void parseOneStat(InspectionData data, Path file) {
        List<String> lines = readLines(file);
        if (lines == null) {
            return;
        }
        String dbName = file.getFileName().toString().replaceFirst("_stat\\.unl$", "");
        Map<String, Boolean> seen = new LinkedHashMap<>();
        for (String line : lines) {
            String[] cols = line.trim().split("\\|", -1);
            if (cols.length < 6 || cols[0].trim().isEmpty() || seen.containsKey(cols[0].trim())) {
                continue;
            }
            seen.put(cols[0].trim(), Boolean.TRUE);
            InspectionData.StatRow row = new InspectionData.StatRow();
            row.dbName = dbName;
            row.tabName = cols[0].trim();
            row.created = col(cols, 1);
            row.nrows = col(cols, 2);
            row.realRows = col(cols, 3);
            row.lockLevel = col(cols, 4);
            row.ustlowts = col(cols, 5);
            row.nrowsNum = parseDouble(row.nrows);
            row.realRowsNum = parseDouble(row.realRows);
            data.statRows.add(row);
        }
    }

    /** "9.54GB"/"98.11MB"/"512KB" 等换算为 GB，失败返回 -1 */
    private static double sizeToGb(String text) {
        double mb = sizeToMb(text);
        return mb < 0 ? -1 : mb / 1024.0;
    }

    /** "9.54GB"/"98.11MB"/"512KB" 等换算为 MB，失败返回 -1 */
    private static double sizeToMb(String text) {
        Matcher m = SIZE_PATTERN.matcher(text.trim());
        if (!m.matches()) {
            return -1;
        }
        double v = Double.parseDouble(m.group(1));
        String unit = m.group(2);
        return switch (unit) {
            case "K" -> v / 1024.0;
            case "M" -> v;
            case "G" -> v * 1024.0;
            case "T" -> v * 1024.0 * 1024.0;
            default -> v / (1024.0 * 1024.0); // 无单位按字节处理
        };
    }

    /** 形如 "OS Name\t\t\tLinux" 的行，取标签后的值 */
    private static String valueAfterLabel(String line) {
        int idx = line.indexOf('\t');
        if (idx < 0) {
            // 无制表符时退化为连续空白分隔
            String[] parts = line.split("\\s{2,}");
            return parts.length > 1 ? parts[parts.length - 1].trim() : "";
        }
        String value = line.substring(idx).trim();
        return value;
    }

    /** 取行中第一个数字 */
    private static long firstLong(String line) {
        Matcher m = Pattern.compile("(\\d+)").matcher(line);
        return m.find() ? Long.parseLong(m.group(1)) : -1;
    }

    private static String tokenAt(String[] tokens, int idx) {
        return idx >= 0 && idx < tokens.length ? tokens[idx] : "";
    }

    private static String col(String[] cols, int idx) {
        return idx < cols.length ? cols[idx].trim() : "";
    }

    static boolean isNumber(String s) {
        return s != null && s.matches("-?\\d+(\\.\\d+)?");
    }

    static long parseLong(String s) {
        try {
            return s == null || s.isEmpty() ? -1 : (long) Double.parseDouble(s);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    static double parseDouble(String s) {
        try {
            return s == null || s.isEmpty() ? -1 : Double.parseDouble(s);
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
