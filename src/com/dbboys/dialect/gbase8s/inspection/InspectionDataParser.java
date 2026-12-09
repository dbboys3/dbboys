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

/**
 * 解析 GBase 8s 巡检数据目录（GBase8schk.sh 生成的 GBase8schk_<实例>_<时间戳> 目录）
 * 中的 .unl / onstat 输出文件，生成 {@link InspectionData}。
 * 所有解析均做容错处理：文件缺失或格式不符时保留默认值，不抛出异常。
 */
public final class InspectionDataParser {

    private InspectionDataParser() {
    }

    /** online.log 中关注的异常关键字（整词匹配，忽略大小写） */
    private static final Pattern BAD_KEYWORD =
            Pattern.compile(".*\\b(assert|err|error|fail|failed|failure|full)\\b.*",
                    Pattern.CASE_INSENSITIVE);
    /** 逻辑日志 flags 形态，例如 U-B----、U---C---、F------ */
    private static final Pattern LOG_FLAGS = Pattern.compile("[UFC][-A-Z]{5,7}");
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
            return null;
        }
    }

    /** onstat -V：GBase Database Server Version 12.10.FC4G1AEE_2.2.0_1X6_2 Software Serial Number AAA#B000000 */
    private static void parseOnstatV(InspectionData data, Path file) {
        List<String> lines = readLines(file);
        if (lines == null || lines.isEmpty()) {
            return;
        }
        Matcher m = Pattern.compile("GBase Database Server Version (.+?)(?:\\s+Software Serial Number.*)?$")
                .matcher(lines.get(0).trim());
        if (m.find()) {
            data.serverFullVersion = m.group(1).trim();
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

    /** onstat 头行：GBase Database Server Version 12.10.FC4G1AEE -- On-Line -- Up 87 days 01:04:12 -- 193658752 Kbytes */
    private static void parseHeader(InspectionData data, String line) {
        Matcher m = Pattern.compile(
                "GBase Database Server Version (.+?) -- (.+?) -- Up (.+?) --\\s*(\\d+) Kbytes").matcher(line);
        if (m.find()) {
            data.serverVersion = m.group(1).trim();
            data.instanceStatus = m.group(2).trim();
            data.upTimeText = m.group(3).trim();
            data.sharedMemoryKb = Long.parseLong(m.group(4));
            Matcher d = Pattern.compile("(\\d+)\\s+days?").matcher(data.upTimeText);
            if (d.find()) {
                data.upDays = Double.parseDouble(d.group(1));
            } else {
                // Up HH:MM:SS 不足一天
                data.upDays = 0;
            }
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
        for (String line : lines) {
            if (line.contains("GBase Database Server Version")) {
                parseHeader(data, line);
            }
            String t = line.trim();
            if (prevHeader != null && !t.isEmpty()) {
                String[] tokens = t.split("\\s+");
                if ("ovlock".equals(prevHeader)) {
                    data.ovlock = parseLong(tokenAt(tokens, 0));
                    data.ovuserthread = parseLong(tokenAt(tokens, 1));
                    data.ovbuff = parseLong(tokenAt(tokens, 2));
                } else if ("isamtot".equals(prevHeader)) {
                    // isamtot open start read write rewrite delete commit rollbk
                    data.commitCount = parseLong(tokenAt(tokens, 7));
                    data.rollbkCount = parseLong(tokenAt(tokens, 8));
                }
                prevHeader = null;
            }
            if (t.startsWith("ovlock")) {
                prevHeader = "ovlock";
            } else if (t.startsWith("isamtot")) {
                prevHeader = "isamtot";
            }
        }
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
        // 备份耗时：Level x Archive started 为开始，最后一个 Archive on ... Completed. 为结束
        Pattern started = Pattern.compile(".*?(\\d{2}:\\d{2}:\\d{2})\\s+Level \\d+ Archive started.*");
        Pattern completed = Pattern.compile(".*?(\\d{2}:\\d{2}:\\d{2})\\s+Archive on .+ Completed\\..*");
        String sessionStart = null;
        String sessionEnd = null;
        boolean lastWasCompleted = false;
        for (String line : lines) {
            String lower = line.toLowerCase();
            if (lower.contains("modified")) {
                data.paramsModified = true;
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
                if (!tokens[2].contains("B")) {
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
        Integer firstLog = null;
        int firstSeconds = 0;
        Integer lastLog = null;
        int lastSeconds = 0;
        for (String line : lines) {
            String t = line.trim();
            String[] tokens = t.split("\\s+");
            // Interval Time Trigger LSN Total ... → Total Time 为第 5 列
            if (tokens.length >= 5 && tokens[0].matches("\\d+") && tokens[1].matches("\\d{2}:\\d{2}:\\d{2}")
                    && isNumber(tokens[4])) {
                max = Math.max(max, Double.parseDouble(tokens[4]));
                Matcher lsn = Pattern.compile("(\\d+):0x[0-9a-f]+", Pattern.CASE_INSENSITIVE)
                        .matcher(tokens[3]);
                if (lsn.matches()) {
                    String[] hms = tokens[1].split(":");
                    int seconds = Integer.parseInt(hms[0]) * 3600
                            + Integer.parseInt(hms[1]) * 60 + Integer.parseInt(hms[2]);
                    if (firstLog == null) {
                        firstLog = Integer.parseInt(lsn.group(1));
                        firstSeconds = seconds;
                    }
                    lastLog = Integer.parseInt(lsn.group(1));
                    lastSeconds = seconds;
                }
            }
        }
        data.checkpointMaxSeconds = max;
        // 依据最近检查点覆盖的日志区间与时间跨度估算平均每天使用日志数量
        if (firstLog != null && lastLog != null && lastLog >= firstLog) {
            int spanSeconds = lastSeconds - firstSeconds;
            if (spanSeconds < 0) {
                spanSeconds += 24 * 3600; // 跨午夜
            }
            if (spanSeconds >= 60) {
                data.avgLogsPerDay = (lastLog - firstLog + 1) * 24.0 * 3600.0 / spanSeconds;
            }
        }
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
        return idx < tokens.length ? tokens[idx] : "";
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
