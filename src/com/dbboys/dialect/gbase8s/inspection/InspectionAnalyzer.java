package com.dbboys.dialect.gbase8s.inspection;

import com.dbboys.dialect.gbase8s.inspection.InspectionReport.Conclusion;
import com.dbboys.dialect.gbase8s.inspection.InspectionReport.Section;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;


/**
 * 根据解析后的巡检数据（本次 + 可选的上次）按巡检报告模板生成报告模型。
 * 每个检查项包含：record（小节“检查记录”，多为原始输出）、summaryRecord（总体结论表
 * 使用的简短记录）、conclusionText（“检查结论”列显示文本，默认为 正常/关注/异常）。
 * 主要规则：CPU 空闲不低于 20%、内存按实例共享内存/物理内存计算、虚拟内存段 class=V
 * 不超过 3 个、未归档逻辑日志不超过 1 个、空间使用率超过 80% 需关注（blob/temp 空间除外）、
 * 热点表读写缓存命中率低于 50% 需关注、死锁超过 10 个/天需关注、统计信息差异超 10 倍需关注。
 */
public final class InspectionAnalyzer {

    private InspectionAnalyzer() {
    }

    public static InspectionReport analyze(InspectionData cur, InspectionData prev, String systemName) {
        return analyze(cur, prev, systemName, "");
    }

    public static InspectionReport analyze(InspectionData cur, InspectionData prev,
                                           String systemName, String engineer) {
        InspectionReport report = new InspectionReport();
        report.systemName = systemName == null ? "" : systemName.trim();
        report.engineer = engineer == null ? "" : engineer.trim();
        report.title = "GBase 8s数据库巡检报告";
        report.inspectTime = formatTime(cur.inspectTimeRaw);
        report.prevInspectTime = prev == null ? "" : formatTime(prev.inspectTimeRaw);
        buildEnvRows(report, cur);
        buildRecordRows(report);

        buildOsSections(report, cur);
        buildInstanceSections(report, cur, prev);
        buildSpaceIoSections(report, cur, prev);
        buildDbTableSections(report, cur, prev);
        buildOverall(report);
        return report;
    }

    private static String formatTime(String raw) {
        if (raw == null || raw.length() != 14) {
            return "";
        }
        return raw.substring(0, 4) + "-" + raw.substring(4, 6) + "-" + raw.substring(6, 8)
                + " " + raw.substring(8, 10) + ":" + raw.substring(10, 12) + ":" + raw.substring(12, 14);
    }

    // ---------- 1.1 环境说明 ----------
    private static void buildEnvRows(InspectionReport report, InspectionData cur) {
        List<String[]> rows = report.envRows;
        int seq = 1;
        rows.add(row(seq++, "服务器型号", "未知", ""));
        rows.add(row(seq++, "IP地址", cur.sqlhostsIp, ""));
        rows.add(row(seq++, "主机名", cur.hostName, ""));
        rows.add(row(seq++, "操作系统", join(cur.osName, cur.osRelease, cur.osArch), ""));
        rows.add(row(seq++, "CPU数", cur.cpuCount > 0 ? cur.cpuCount + " cores" : "", ""));
        rows.add(row(seq++, "物理内存", cur.memoryTotalMb > 0 ? cur.memoryTotalMb / 1024 + " GB" : "", ""));
        rows.add(row(seq++, "数据库版本", displayVersion(cur), ""));
        rows.add(row(seq++, "实例名", cur.instanceName, ""));
        StringBuilder dbs = new StringBuilder();
        for (String[] db : cur.databaseRows) {
            if (dbs.length() > 0) {
                dbs.append(", ");
            }
            dbs.append(db[0].trim());
        }
        rows.add(row(seq++, "数据库名称", dbs.toString(), ""));
        StringBuilder clusterEnv = new StringBuilder("PRI");
        for (String type : cur.clusterNodeTypes) {
            clusterEnv.append('+').append(type);
        }
        rows.add(row(seq++, "集群环境", cur.clusterPresent ? clusterEnv.toString() : "单实例", ""));
        rows.add(row(seq, "业务系统名称", report.systemName, ""));
    }

    /** 版本显示：GBase 开头的原样输出；否则将首个下划线前的版本段替换为 GBase8sV8 */
    private static String displayVersion(InspectionData cur) {
        String v = cur.serverFullVersion.isEmpty() ? cur.serverVersion : cur.serverFullVersion;
        if (!v.isEmpty() && !v.startsWith("GBase") && v.contains("_")) {
            v = "GBase8sV8" + v.substring(v.indexOf('_'));
        }
        return v;
    }

    // ---------- 1.2 巡检记录 ----------
    private static void buildRecordRows(InspectionReport report) {
        List<String[]> rows = report.recordRows;
        int seq = 1;
        rows.add(row(seq++, "上次巡检日期", report.prevInspectTime, ""));
        rows.add(row(seq++, "本次巡检日期", report.inspectTime, ""));
        rows.add(row(seq, "巡检工程师", report.engineer, ""));
    }

    private static String[] row(int seq, String item, String value, String remark) {
        return new String[]{String.valueOf(seq), item, value == null ? "" : value, remark};
    }

    private static String join(String... parts) {
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p != null && !p.isEmpty()) {
                if (sb.length() > 0) {
                    sb.append(' ');
                }
                sb.append(p);
            }
        }
        return sb.toString();
    }

    // ---------- 2.2 操作系统资源使用 ----------
    private static void buildOsSections(InspectionReport report, InspectionData cur) {
        Section cpu = new Section("2.2.1", "系统CPU使用率");
        if (cur.cpuIdleAvg < 0) {
            cpu.check = check("系统CPU资源使用", "", Conclusion.NORMAL, "");
        } else {
            double usage = 100 - cur.cpuIdleAvg;
            // 使用率超过60%关注，超过80%异常
            Conclusion level = usage > 80 ? Conclusion.ABNORMAL
                    : usage > 60 ? Conclusion.ATTENTION : Conclusion.NORMAL;
            InspectionReport.CheckItem c = check("系统CPU资源使用", cur.vmstatContent, level,
                    level == Conclusion.NORMAL ? "" : "CPU 使用率偏高，建议关注业务高峰期的 CPU 负载");
            c.summaryRecord = String.format("%.0f%%", usage);
            cpu.check = c;
        }
        cpu.note = "检查命令：vmstat 1 5；输出文件：vmstat.unl。id 列为空闲百分比，一般不低于 20%（即使用率 80%）正常。";
        report.sections.add(cpu);

        Section mem = new Section("2.2.2", "系统内存使用率");
        if (cur.memoryTotalMb <= 0 || cur.sharedMemoryKb < 0) {
            mem.check = check("系统内存资源使用", "", Conclusion.NORMAL, "");
        } else {
            double usedMb = cur.sharedMemoryKb / 1024.0;
            double usedPct = usedMb * 100.0 / cur.memoryTotalMb;
            // 超过60%关注，超过80%异常
            Conclusion level = usedPct > 80 ? Conclusion.ABNORMAL
                    : usedPct > 60 ? Conclusion.ATTENTION : Conclusion.NORMAL;
            InspectionReport.CheckItem c = check("系统内存资源使用", cur.osiContent, level,
                    level == Conclusion.NORMAL ? "" : "内存使用率偏高，建议关注内存增长趋势避免系统内存用满");
            c.summaryRecord = String.format("%.0f%%", usedPct);
            mem.check = c;
        }
        mem.note = "检查命令：onstat -g osi；输出文件：onstat_g_osi.unl。内存使用率按实例共享内存（onstat 头行 Kbytes）占物理内存比例计算。";
        report.sections.add(mem);
    }

    // ---------- 2.3 实例运行概况 ----------
    private static void buildInstanceSections(InspectionReport report, InspectionData cur, InspectionData prev) {
        Section status = new Section("2.3.1", "实例状态检查");
        boolean statusOk = cur.instanceStatus.contains("On-Line") || cur.instanceStatus.contains("Read-Only");
        status.check = check("数据库实例状态",
                cur.onstatPFirstLine.isEmpty() ? "无 onstat_p.unl 数据" : cur.onstatPFirstLine,
                cur.instanceStatus.isEmpty() ? Conclusion.NORMAL : statusOk ? Conclusion.NORMAL : Conclusion.ABNORMAL,
                statusOk || cur.instanceStatus.isEmpty() ? "" : "实例未处于 On-Line 状态，请立即检查");
        if (!cur.instanceStatus.isEmpty()) {
            status.check.summaryRecord = cur.instanceStatus;
        }
        status.note = "检查命令：onstat -；输出文件：onstat_p.unl。主节点显示 On-Line 正常，备节点显示 Read-Only 正常。";
        report.sections.add(status);

        Section cluster = new Section("2.3.2", "集群状态检查");
        if (!cur.clusterPresent) {
            cluster.check = check("数据库集群状态", "单实例", Conclusion.NORMAL, "");
        } else {
            // Connected,On 或 Connected,Active 正常，其他状态异常
            List<String> bad = new ArrayList<>();
            for (String[] node : cur.clusterNodes) {
                if (!node[1].contains("Connected,On") && !node[1].contains("Connected,Active")) {
                    bad.add(node[0] + "（" + node[1] + "）");
                }
            }
            if (!bad.isEmpty()) {
                cluster.check = check("数据库集群状态", cur.clusterContent, Conclusion.ABNORMAL,
                        "存在状态异常的集群节点，请立即检查集群网络与节点状态");
                cluster.check.summaryRecord = "异常节点：" + String.join("、", bad);
            } else {
                cluster.check = check("数据库集群状态", cur.clusterContent, Conclusion.NORMAL, "");
                cluster.check.summaryRecord = "Connected,Active";
            }
        }
        cluster.note = "检查命令：onstat -g cluster；输出文件：onstat_g_cluster.unl。备机实例状态显示 Connected,On 或 Connected,Active 正常。";
        report.sections.add(cluster);

        Section uptime = new Section("2.3.3", "运行时间检查");
        InspectionReport.CheckItem up = check("数据库实例运行时间", cur.instanceContent,
                Conclusion.NORMAL, "");
        up.summaryRecord = cur.upTimeText.isEmpty() ? "" : "已运行 " + cur.upTimeText;
        uptime.check = up;
        uptime.note = "检查命令：onstat -；输出文件：instance.unl。Up 后面显示的为数据库已运行时间。";
        report.sections.add(uptime);

        Section seg = new Section("2.3.4", "实例虚拟内存段检查");
        if (cur.virtualSegmentCount < 0) {
            seg.check = check("实例内存虚拟段", "", Conclusion.NORMAL, "");
        } else {
            boolean ok = cur.virtualSegmentCount <= 3;
            InspectionReport.CheckItem c = check("实例内存虚拟段", cur.segContent,
                    ok ? Conclusion.NORMAL : Conclusion.ATTENTION,
                    ok ? "" : "虚拟内存段个数超过 3 个，需关注是否持续增长，避免系统内存用满");
            c.summaryRecord = String.valueOf(cur.virtualSegmentCount);
            seg.check = c;
        }
        seg.note = "检查命令：onstat -g seg；输出文件：onstat_g_seg.unl。class 列为 V 的行数一般不超过 3 个。";
        report.sections.add(seg);

        Section params = new Section("2.3.5", "参数检查");
        // 与 online.log 日志检查一致，把含 modified 的匹配行列入检查记录
        String paramsRecord = !cur.onlineLogPresent ? ""
                : cur.paramsModified ? String.join("\n", cur.paramModifiedLines) : "未见参数变更";
        InspectionReport.CheckItem prm = check("实例参数变更", paramsRecord,
                cur.paramsModified ? Conclusion.ATTENTION : Conclusion.NORMAL,
                cur.paramsModified ? "参数发生过变更，请确认变更内容与影响" : "");
        if (cur.paramsModified) {
            prm.summaryRecord = "发现 " + cur.paramModifiedLines.size() + " 条参数变更记录";
        }
        params.check = prm;
        params.note = "检查命令：onstat -m；输出文件：online.log。online.log 中无 modified 关键字表示参数无变更，匹配行列于检查记录。";
        report.sections.add(params);

        Section counters = new Section("2.3.6", "运行状态统计检查");
        List<String> overflow = new ArrayList<>();
        if (cur.ovlock > 0) {
            overflow.add("ovlock=" + cur.ovlock + "，需要增加 locks");
        }
        if (cur.ovuserthread > 0) {
            overflow.add("ovuserthread=" + cur.ovuserthread + "，需要增加 users");
        }
        if (cur.ovbuff > 0) {
            overflow.add("ovbuff=" + cur.ovbuff + "，需要增加 Buffers");
        }
        boolean counterKnown = cur.ovlock >= 0 && cur.ovuserthread >= 0 && cur.ovbuff >= 0;
        // 模板说明未明确关注/异常阈值，溢出时仅提示建议，结论为正常
        InspectionReport.CheckItem cnt = check("实例运行状态计数器", cur.onstatPContent,
                Conclusion.NORMAL,
                overflow.isEmpty() ? "" : "存在资源溢出计数，请按建议调整 onconfig 参数");
        cnt.summaryRecord = !counterKnown ? "" : overflow.isEmpty()
                ? "ovlock=0，ovuserthread=0，ovbuff=0" : String.join("；", overflow);
        // 实例运行状态计数器不进入总体结论表
        cnt.inSummary = false;
        counters.check = cnt;
        counters.note = "检查命令：onstat -p；输出文件：onstat_p.unl。如 ovlock>0 需要增加 locks，ovbuff>0 需要增加 Buffers，ovuserthread>0 需要增加 Users。";
        report.sections.add(counters);

        Section llog = new Section("2.3.7", "逻辑日志使用检查");
        if (cur.logicalLogTotal < 0) {
            llog.check = check("逻辑日志使用", "", Conclusion.NORMAL, "");
        } else {
            // U- 状态（未归档）日志数量大于 1 个异常
            boolean ok = cur.logicalLogNotArchived <= 1;
            StringBuilder summary = new StringBuilder();
            if (cur.avgLogsPerDay >= 0) {
                summary.append(String.format("平均每天使用 %.0f 个逻辑日志，", cur.avgLogsPerDay));
            }
            summary.append(String.format("当前日志 %d 个，未归档 %d 个",
                    cur.logicalLogTotal, cur.logicalLogNotArchived));
            InspectionReport.CheckItem c = check("逻辑日志使用", cur.llogCFlagContext,
                    ok ? Conclusion.NORMAL : Conclusion.ABNORMAL,
                    ok ? "" : "未归档逻辑日志超过 1 个，存在日志未及时归档，需配置实时归档");
            c.summaryRecord = summary.toString();
            llog.check = c;
        }
        llog.note = "检查命令：onstat -l；输出文件：onstat_l.unl。flags 列日志状态为 U-B 表示正常归档，未归档日志超过 1 个为异常。";
        report.sections.add(llog);

        Section txn = new Section("2.3.8", "事务提交数检查");
        if (cur.commitCount < 0) {
            txn.check = check("事务提交数", "", Conclusion.NORMAL, "");
        } else {
            // rollbk 缺失时只显示 commit
            String txnRecord = cur.rollbkCount >= 0
                    ? String.format("commit：%d，rollbk：%d", cur.commitCount, cur.rollbkCount)
                    : String.format("commit：%d", cur.commitCount);
            InspectionReport.CheckItem c = check("事务提交数", txnRecord, Conclusion.NORMAL, "");
            if (prev != null && prev.commitCount >= 0 && prev.commitCount <= cur.commitCount) {
                double days = daysBetween(prev.inspectTimeRaw, cur.inspectTimeRaw);
                if (days > 0) {
                    c.conclusionText = String.format("自上次巡检以来提交 %d 个，平均每天提交 %.0f 个",
                            cur.commitCount - prev.commitCount, (cur.commitCount - prev.commitCount) / days);
                }
            } else if (cur.upDays > 0) {
                c.conclusionText = String.format("平均每天提交 %.0f 个", cur.commitCount / cur.upDays);
            }
            txn.check = c;
        }
        txn.note = "检查命令：onstat -p；输出文件：onstat_p.unl。统计事务提交数及平均每天提交数。";
        report.sections.add(txn);

        Section onlineLog = new Section("2.3.9", "online.log日志检查");
        boolean logOk = cur.onlineLogBadLines.isEmpty();
        // 无 assert/err/fail/full 关键字正常，有就异常
        onlineLog.check = check("检查online.log",
                !cur.onlineLogPresent ? "" : logOk ? "无明显异常"
                        : String.join("\n", cur.onlineLogBadLines),
                logOk ? Conclusion.NORMAL : Conclusion.ABNORMAL,
                logOk ? "" : "online.log 中存在异常关键字，请立即排查");
        if (!logOk) {
            onlineLog.check.summaryRecord = "发现 " + cur.onlineLogBadLines.size()
                    + " 行含 assert/err/fail/full 关键字";
        }
        onlineLog.note = "检查命令：onstat -m；输出文件：online.log。online.log 文件中无 assert、err、fail、full 关键字正常。";
        report.sections.add(onlineLog);

        Section backup = new Section("2.3.10", "备份检查");
        StringBuilder duration = new StringBuilder();
        if (cur.backupDurationSeconds >= 0) {
            duration.append("最后一次备份执行耗时：").append(formatDuration(cur.backupDurationSeconds));
        }
        if (prev != null && prev.backupDurationSeconds >= 0) {
            if (duration.length() > 0) {
                duration.append("，");
            }
            duration.append("上次巡检时备份耗时：").append(formatDuration(prev.backupDurationSeconds));
        }
        String suggestion = duration.length() > 0 ? duration.toString()
                : cur.lastBackupDate.isEmpty() ? "请确认是否有完善的备份策略" : "";
        // arc 输出存在但 date 列全空：从未备份，关注
        boolean neverBackedUp = cur.lastBackupDate.isEmpty() && !cur.arcContent.isEmpty();
        // 最后一次备份时间距巡检时间超过 24 小时，关注
        boolean backupStale = backupOlderThan24h(cur.lastBackupDate, cur.inspectTimeRaw);
        InspectionReport.CheckItem bak = check("数据库备份", cur.arcContent,
                neverBackedUp || backupStale ? Conclusion.ATTENTION : Conclusion.NORMAL,
                backupStale && suggestion.isEmpty() ? "最后一次备份时间距巡检时间超过 24 小时" : suggestion);
        bak.summaryRecord = neverBackedUp ? "从未备份"
                : cur.lastBackupDate.isEmpty() ? "" : "最后一次备份时间：" + cur.lastBackupDate;
        backup.check = bak;
        backup.note = "检查命令：onstat -g arc；输出文件：onstat_g_arc.unl。date 显示时间为最后一次备份时间，date 列为空表示从未备份（关注），备份耗时取 online.log 中 Archive started 与最后一个 Archive Completed 的时间差。";
        report.sections.add(backup);
    }

    // ---------- 2.4 空间与磁盘IO ----------
    private static void buildSpaceIoSections(InspectionReport report, InspectionData cur, InspectionData prev) {
        Section spaceStatus = new Section("2.4.1", "空间状态");
        if (cur.chunkTotal < 0) {
            spaceStatus.check = check("数据库空间状态", "", Conclusion.NORMAL, "");
        } else {
            boolean ok = cur.chunkDownCount == 0;
            InspectionReport.CheckItem c = check("数据库空间状态", cur.onstatDContent,
                    ok ? Conclusion.NORMAL : Conclusion.ABNORMAL,
                    ok ? "" : "存在 down 状态的 chunk，请立即检查磁盘与 chunk 状态");
            c.summaryRecord = String.format("共 %d 个 chunk，down 状态 %d 个", cur.chunkTotal, cur.chunkDownCount);
            spaceStatus.check = c;
        }
        spaceStatus.note = "检查命令：onstat -d；输出文件：onstat_d.unl。flags 未有 PD 状态 chunk 表示正常。";
        report.sections.add(spaceStatus);

        Section spaceUsage = new Section("2.4.2", "空间使用率");
        List<String[]> rows = new ArrayList<>();
        boolean hasPrev = prev != null;
        Map<String, InspectionData.DbspaceRow> prevMap = new HashMap<>();
        if (hasPrev) {
            for (InspectionData.DbspaceRow p : prev.dbspaces) {
                prevMap.put(p.name, p);
            }
        }
        // 对比列始终保留，无上次巡检数据时留空
        List<String> headers = new ArrayList<>(List.of(
                "DBS Num", "空间名", "空间类型", "空间总大小", "空间剩余大小", "空间使用率", "空间页大小", "空间chunk个数",
                "上次巡检剩余", "变化趋势"));
        List<String> attention = new ArrayList<>();
        List<String> abnormal = new ArrayList<>();
        for (InspectionData.DbspaceRow d : cur.dbspaces) {
            List<String> cols = new ArrayList<>(List.of(
                    d.num, d.name, d.type, d.totalSize, d.freeSize, d.usedPct, d.pageSize, d.nchunks));
            InspectionData.DbspaceRow p = hasPrev ? prevMap.get(d.name) : null;
            String prevFree = p == null ? "" : p.freeSize;
            String trend = "";
            if (p != null && p.freeGb >= 0 && d.freeGb >= 0 && p.totalGb >= 0 && d.totalGb >= 0) {
                // 按已用空间变化计算，与表空间大小变化箭头语义一致（增长为 ↑）
                double curUsed = d.totalGb - d.freeGb;
                double prevUsed = p.totalGb - p.freeGb;
                trend = trendArrow(curUsed - prevUsed, "GB");
            }
            cols.add(prevFree);
            cols.add(trend);
            rows.add(cols.toArray(new String[0]));
            double pct = parsePct(d.usedPct);
            if (!isLogSpace(d.name) && !isBlobOrTemp(d.type)) {
                if (pct > 90) {
                    abnormal.add(d.name + " 空间使用率 " + d.usedPct);
                } else if (pct > 80) {
                    attention.add(d.name + " 空间使用率 " + d.usedPct);
                }
            }
        }
        spaceUsage.tableHeaders = headers;
        spaceUsage.tableRows = rows;
        // 超过 80% 关注，超过 90% 异常
        Conclusion spaceLevel = !abnormal.isEmpty() ? Conclusion.ABNORMAL
                : !attention.isEmpty() ? Conclusion.ATTENTION : Conclusion.NORMAL;
        String spaceRecord = spaceLevel == Conclusion.NORMAL ? "各空间使用率正常"
                : String.join("；", abnormal.isEmpty() ? attention : abnormal);
        spaceUsage.check = check("数据库空间使用率", spaceRecord, spaceLevel,
                spaceLevel == Conclusion.NORMAL ? "" : "如持续增长需及时扩容");
        spaceUsage.note = "检查命令：dbaccess sysmaster 查询 syschktab/sysdbstab；输出文件：dbspace.unl。空间使用率超过 80% 需关注扩容，超过 90% 异常，blob 类型空间、tempdbspace 及 plogdbs、llogdbs 无需关注。";
        report.sections.add(spaceUsage);

        Section writeMode = new Section("2.4.3", "磁盘写入方式检查");
        if (cur.fgWrites < 0 || cur.lruWrites < 0) {
            writeMode.check = check("磁盘写入方式", "", Conclusion.NORMAL, "");
        } else {
            boolean ok = cur.fgWrites == 0 && cur.lruWrites == 0;
            InspectionReport.CheckItem c = check("磁盘写入方式", cur.onstatFContent,
                    ok ? Conclusion.NORMAL : Conclusion.ATTENTION,
                    ok ? "" : "存在前台写或 LRU 写，说明缓冲池压力较大，建议调整 LRU 参数");
            c.summaryRecord = String.format("Fg Writes=%d，LRU Writes=%d", cur.fgWrites, cur.lruWrites);
            writeMode.check = c;
        }
        writeMode.note = "检查命令：onstat -F；输出文件：onstat_F.unl。无 Fg Writes、LRU Writes 正常。";
        report.sections.add(writeMode);

        Section ckp = new Section("2.4.4", "检查点执行时间检查");
        if (cur.checkpointMaxSeconds < 0) {
            ckp.check = check("检查点执行时间", "", Conclusion.NORMAL, "");
        } else {
            boolean ok = cur.checkpointMaxSeconds <= 10;
            InspectionReport.CheckItem c = check("检查点执行时间", cur.ckpContent,
                    ok ? Conclusion.NORMAL : Conclusion.ATTENTION,
                    ok ? "" : "检查点时间较长，关注是否是批处理或 IO 性能慢导致");
            c.summaryRecord = String.format("最近检查点 Total Time 最大 %.1f 秒", cur.checkpointMaxSeconds);
            ckp.check = c;
        }
        ckp.note = "检查命令：onstat -g ckp；输出文件：onstat_g_ckp.unl。Total Time 一般不超过 10 秒。";
        report.sections.add(ckp);

        Section ioq = new Section("2.4.5", "IO队列检查");
        if (cur.ioqMaxLen < 0) {
            ioq.check = check("磁盘IO队列", "", Conclusion.NORMAL, "");
        } else {
            boolean ok = cur.ioqMaxLen <= 1024;
            InspectionReport.CheckItem c = check("磁盘IO队列", cur.ioqContent,
                    ok ? Conclusion.NORMAL : Conclusion.ATTENTION,
                    ok ? "" : "IO 队列较长，服务器磁盘性能较低，建议关注磁盘 IO 性能");
            c.summaryRecord = "AIO 队列 maxlen 最大值：" + cur.ioqMaxLen;
            ioq.check = c;
        }
        ioq.note = "检查命令：onstat -g ioq；输出文件：onstat_g_ioq.unl。maxlen 一般不超过 1024 正常。";
        report.sections.add(ioq);

        Section tabIo = new Section("2.4.6", "热点表");
        tabIo.tableHeaders = List.of("库名", "表名", "行数", "表大小", "磁盘读页数", "缓存读页数",
                "缓存写页数", "磁盘写页数", "磁盘读写页数", "读命中率", "写命中率");
        List<String[]> ioRows = new ArrayList<>();
        boolean lowHit = false;
        for (int i = 0; i < Math.min(10, cur.tabIoRows.size()); i++) {
            String[] c = cur.tabIoRows.get(i);
            ioRows.add(new String[]{c[0], c[1], stripDecimalZero(c[2]), c[3],
                    stripDecimalZero(c[6]), stripDecimalZero(c[7]), stripDecimalZero(c[8]),
                    stripDecimalZero(c[9]), stripDecimalZero(c[10]), c[11], c.length > 12 ? c[12] : ""});
            double rHit = InspectionDataParser.parseDouble(c.length > 11 ? c[11].trim() : "");
            double wHit = InspectionDataParser.parseDouble(c.length > 12 ? c[12].trim() : "");
            if ((rHit >= 0 && rHit < 50) || (wHit >= 0 && wHit < 50)) {
                lowHit = true;
            }
        }
        tabIo.tableRows = ioRows;
        InspectionReport.CheckItem io = check("热点表",
                ioRows.isEmpty() ? "" : "已列出磁盘读写页数前 " + ioRows.size() + " 的表",
                lowHit ? Conclusion.ATTENTION : Conclusion.NORMAL,
                lowHit ? "热点表读/写缓存命中率低于 50%，考虑增加数据库 BUFFERPOOL 大小" : "");
        io.summaryRecord = ioRows.isEmpty() ? "" : lowHit ? "存在读写缓存命中率低于 50% 的热点表" : "读写缓存命中率正常";
        tabIo.check = io;
        tabIo.note = "输出文件：tab_io.unl。关注前 10 个表的 IO 情况，这些表为业务热点表，读写缓存命中率低于 50% 需关注。";
        report.sections.add(tabIo);
    }

    // ---------- 2.5 库与表检查 ----------
    private static void buildDbTableSections(InspectionReport report, InspectionData cur, InspectionData prev) {
        Section logging = new Section("2.5.1", "数据库日志模式");
        List<String> notUnbuf = new ArrayList<>();
        for (String[] db : cur.databaseRows) {
            if (!db[4].trim().equalsIgnoreCase("Unbuffered logging")) {
                notUnbuf.add(db[0].trim() + "(" + db[4].trim() + ")");
            }
        }
        logging.check = check("数据库日志模式", cur.databaseContent,
                notUnbuf.isEmpty() ? Conclusion.NORMAL : Conclusion.ATTENTION,
                notUnbuf.isEmpty() ? "" : "生产环境数据库日志模式要求使用 Unbuffered logging");
        logging.check.summaryRecord = notUnbuf.isEmpty() ? "均为 Unbuffered logging" : String.join("；", notUnbuf);
        logging.note = "输出文件：database.unl。最后一列为数据库日志模式。";
        report.sections.add(logging);

        Section tabSpace = new Section("2.5.2", "表空间使用情况");
        boolean hasPrev = prev != null;
        Map<String, Double> prevTotal = new HashMap<>();
        if (hasPrev) {
            for (InspectionData.TabSpaceRow p : prev.tabSpaceRows) {
                if (p.cols.length > 1 && p.totalMb >= 0) {
                    prevTotal.put(p.cols[0].trim() + "|" + p.cols[1].trim(), p.totalMb);
                }
            }
        }
        // 按总数据页（第 8 列）倒序
        List<InspectionData.TabSpaceRow> sortedSpace = new ArrayList<>(cur.tabSpaceRows);
        sortedSpace.sort((a, b) -> {
            double va = InspectionDataParser.parseDouble(a.cols.length > 7 ? a.cols[7].trim() : "");
            double vb = InspectionDataParser.parseDouble(b.cols.length > 7 ? b.cols[7].trim() : "");
            return Double.compare(vb, va);
        });
        // 对比列始终保留，无上次巡检数据时留空
        List<String> headers = new ArrayList<>(List.of(
                "库名", "表名", "extents", "行数", "总数据页", "总大小", "已用页数", "已用大小", "上次总大小", "变化趋势"));
        List<String[]> rows = new ArrayList<>();
        List<String> nearLimit = new ArrayList<>();
        int limit = Math.min(10, sortedSpace.size());
        for (int i = 0; i < limit; i++) {
            InspectionData.TabSpaceRow ts = sortedSpace.get(i);
            String[] c = ts.cols;
            List<String> cols = new ArrayList<>(List.of(
                    stripDecimalZero(c[0]), c[1].trim(), stripDecimalZero(c[3]), stripDecimalZero(c[4]),
                    stripDecimalZero(c[7]), c[8].trim(), stripDecimalZero(c[9]), c[10].trim()));
            Double prevMb = hasPrev ? prevTotal.get(c[0].trim() + "|" + c[1].trim()) : null;
            cols.add(prevMb == null ? "" : formatMb(prevMb));
            String trend = "";
            if (prevMb != null && ts.totalMb >= 0) {
                trend = trendArrow(ts.totalMb - prevMb, "MB");
            }
            cols.add(trend);
            rows.add(cols.toArray(new String[0]));
        }
        List<String> limitAbnormal = new ArrayList<>();
        for (InspectionData.TabSpaceRow ts : sortedSpace) {
            double nptotal = InspectionDataParser.parseDouble(
                    ts.cols.length > 7 ? ts.cols[7].trim() : "");
            if (nptotal >= 16777215) {
                limitAbnormal.add(ts.cols[1].trim());
            } else if (nptotal > 12000000) {
                nearLimit.add(ts.cols[1].trim() + "（" + ts.cols[8].trim() + "）");
            }
        }
        tabSpace.tableHeaders = headers;
        tabSpace.tableRows = rows;
        // 总数据页超过 1200w 关注，大于等于 16777215（单表页数上限）异常
        Conclusion tabSpaceLevel = !limitAbnormal.isEmpty() ? Conclusion.ABNORMAL
                : !nearLimit.isEmpty() ? Conclusion.ATTENTION : Conclusion.NORMAL;
        tabSpace.check = check("大表空间使用情况",
                tabSpaceLevel == Conclusion.NORMAL ? "未见总数据页超过 1200w 的表"
                        : !limitAbnormal.isEmpty() ? "表总数据页达到或超过 16777215 上限：" + String.join("、", limitAbnormal)
                        : String.join("；", nearLimit),
                tabSpaceLevel,
                tabSpaceLevel == Conclusion.NORMAL ? "" : "大表总数据页接近或达到上限，建议拆分或重建大表");
        tabSpace.note = "输出文件：tab_space.unl。删除第13、12、7、6、3列，按总数据页倒序取前10行，总数据页超过1200w关注，大于等于16777215异常。";
        report.sections.add(tabSpace);

        Section lock = new Section("2.5.3", "表锁等待及死锁");
        lock.tableHeaders = List.of("库名", "表名/索引名", "锁请求个数", "锁等待次数", "死锁次数");
        // 按最后一列（死锁次数）倒序
        List<String[]> sortedLocks = new ArrayList<>(cur.tabLockRows);
        sortedLocks.sort((a, b) -> {
            long va = InspectionDataParser.parseLong(a.length > 4 ? a[4].trim() : "");
            long vb = InspectionDataParser.parseLong(b.length > 4 ? b[4].trim() : "");
            return Long.compare(vb, va);
        });
        List<String[]> lockRows = new ArrayList<>();
        List<String> deadlockTables = new ArrayList<>();
        for (int i = 0; i < Math.min(10, sortedLocks.size()); i++) {
            String[] c = sortedLocks.get(i);
            lockRows.add(new String[]{c[0].trim(), c[1].trim(), stripDecimalZero(c[2]),
                    stripDecimalZero(c[3]), stripDecimalZero(c[4])});
        }
        for (String[] c : sortedLocks) {
            double deadlocks = InspectionDataParser.parseDouble(c[4].trim());
            double perDay = cur.upDays > 0 ? deadlocks / cur.upDays : deadlocks;
            if (perDay > 10) {
                deadlockTables.add(c[1].trim());
            }
        }
        lock.tableRows = lockRows;
        lock.check = check("数据库锁使用情况",
                deadlockTables.isEmpty() ? "未见死锁较多的表" : "部分表死锁较多",
                deadlockTables.isEmpty() ? Conclusion.NORMAL : Conclusion.ATTENTION,
                deadlockTables.isEmpty() ? "" : "具体参考2.5.3章节");
        lock.note = "输出文件：tab_lock.unl。表死锁数量超过 10 个/天需关注，如影响业务需优化业务流程。";
        report.sections.add(lock);

        Section seqScan = new Section("2.5.4", "表顺序扫描");
        seqScan.tableHeaders = List.of("库名", "表名", "行数", "总大小", "已用大小", "扫描次数");
        // 行数超过 100 万的表按行数（第3列）降序列出
        List<String[]> bigTables = new ArrayList<>();
        for (String[] c : cur.tabIoRows) {
            if (InspectionDataParser.parseDouble(c[2].trim()) > 1000000) {
                bigTables.add(c);
            }
        }
        bigTables.sort((a, b) -> {
            double va = InspectionDataParser.parseDouble(a[2].trim());
            double vb = InspectionDataParser.parseDouble(b[2].trim());
            return Double.compare(vb, va);
        });
        List<String[]> scanRows = new ArrayList<>();
        int frequent = 0;
        for (String[] c : bigTables) {
            double seqscans = InspectionDataParser.parseDouble(c[5].trim());
            if (seqscans <= 0) {
                continue; // 扫描次数为 0 的不显示
            }
            scanRows.add(new String[]{c[0].trim(), c[1].trim(), stripDecimalZero(c[2]),
                    c[3].trim(), c[4].trim(), stripDecimalZero(c[5])});
            double perDay = cur.upDays > 0 ? seqscans / cur.upDays : seqscans;
            if (perDay > 10) {
                frequent++;
                seqScan.attentionRows.add(scanRows.size() - 1);
            }
        }
        seqScan.tableRows = scanRows;
        seqScan.check = check("数据库顺序扫描",
                frequent == 0 ? "未见大表频繁顺序扫描"
                        : "存在 " + frequent + " 个大表频繁顺序扫描",
                frequent == 0 ? Conclusion.NORMAL : Conclusion.ATTENTION,
                frequent == 0 ? "" : "存在大表的频繁顺序扫描，需考虑创建索引优化，参考2.5.4章节");
        seqScan.note = "输出文件：tab_io.unl。按行数取超过 100 万行的表降序排序，保留前 6 列，存在大表频繁顺序扫描（平均每天超过 10 次）需考虑创建索引优化。";
        report.sections.add(seqScan);

        Section lockLevel = new Section("2.5.5", "表锁粒度");
        lockLevel.tableHeaders = List.of("库名", "表名", "创建时间", "行数", "锁粒度");
        List<String[]> pageLockRows = new ArrayList<>();
        for (InspectionData.StatRow s : cur.statRows) {
            if ("P".equalsIgnoreCase(s.lockLevel)) {
                pageLockRows.add(new String[]{s.dbName, s.tabName, s.created,
                        stripDecimalZero(s.realRows), s.lockLevel});
            }
        }
        lockLevel.tableRows = pageLockRows;
        lockLevel.check = check("表锁粒度",
                pageLockRows.isEmpty() ? "未见锁模式为Page的表"
                        : "发现 " + pageLockRows.size() + " 个锁粒度为 page 的表",
                pageLockRows.isEmpty() ? Conclusion.NORMAL : Conclusion.ATTENTION,
                pageLockRows.isEmpty() ? "" : "锁粒度为 page 的表建议修改为 row 锁粒度");
        lockLevel.note = "输出文件：*_stat.unl（* 为库名）。列出锁粒度为 P 的表。";
        report.sections.add(lockLevel);

        Section stats = new Section("2.5.6", "表统计更新");
        stats.tableHeaders = List.of("库名", "表名", "系统表行数", "真实行数", "最后统计更新时间");
        // 列出真实数据量超过 100 万行的所有表，按真实行数倒序
        List<InspectionData.StatRow> bigStats = new ArrayList<>();
        for (InspectionData.StatRow s : cur.statRows) {
            if (s.realRowsNum > 1000000) {
                bigStats.add(s);
            }
        }
        bigStats.sort((a, b) -> Double.compare(b.realRowsNum, a.realRowsNum));
        List<String[]> statRowsOut = new ArrayList<>();
        List<String> diffTables = new ArrayList<>();
        for (InspectionData.StatRow s : bigStats) {
            statRowsOut.add(new String[]{s.dbName, s.tabName, stripDecimalZero(s.nrows),
                    stripDecimalZero(s.realRows), s.ustlowts});
            if (s.nrowsNum >= 0 && s.realRowsNum > 0) {
                double bigger = Math.max(s.realRowsNum, Math.max(s.nrowsNum, 0));
                double smaller = Math.max(Math.min(s.realRowsNum, Math.max(s.nrowsNum, 0)), 1);
                if (bigger / smaller > 10) {
                    diffTables.add(s.dbName + ":" + s.tabName);
                    stats.attentionRows.add(statRowsOut.size() - 1);
                }
            }
        }
        stats.tableRows = statRowsOut;
        stats.check = check("数据库统计更新",
                diffTables.isEmpty() ? "未见大表统计信息异常" : "部分表统计信息不准确",
                diffTables.isEmpty() ? Conclusion.NORMAL : Conclusion.ATTENTION,
                diffTables.isEmpty() ? "" : "参考2.5.6章节");
        stats.note = "输出文件：*_stat.unl（* 为库名）。列出真实数据量超过 100 万行的所有表，系统表行数与真实行数差异超过 10 倍的需及时做统计更新（update statistics）。";
        report.sections.add(stats);
    }

    // ---------- 2.1 巡检总体结论 ----------
    private static void buildOverall(InspectionReport report) {
        boolean hasAbnormal = false;
        boolean hasAttention = false;
        for (InspectionReport.CheckItem c : report.allChecks()) {
            if (c.conclusion == Conclusion.ABNORMAL) {
                hasAbnormal = true;
            } else if (c.conclusion == Conclusion.ATTENTION) {
                hasAttention = true;
            }
        }
        if (hasAbnormal) {
            report.overallLevel = Conclusion.ABNORMAL;
            report.overallConclusion = "数据库运行存在异常，需要及时处理。";
        } else {
            // 无异常（含仅有关注项）：总体运行良好
            report.overallLevel = hasAttention ? Conclusion.ATTENTION : Conclusion.NORMAL;
            report.overallConclusion = "数据库总体运行良好，未见明显异常。";
        }
    }

    private static boolean isLogSpace(String name) {
        String n = name == null ? "" : name.toLowerCase();
        return n.contains("plog") || n.contains("llog") || n.contains("temp");
    }

    private static boolean isBlobOrTemp(String type) {
        String t = type == null ? "" : type.toLowerCase();
        return t.contains("blob") || t.contains("temp");
    }

    /** 纯数字串末尾的 .0 去掉（如 15962825.0 → 15962825），非纯数字原样返回 */
    private static String stripDecimalZero(String s) {
        String t = s == null ? "" : s.trim();
        return t.matches("-?\\d+\\.0+") ? t.substring(0, t.indexOf('.')) : t;
    }

    private static double parsePct(String usedPct) {
        return InspectionDataParser.parseDouble(usedPct.replace("%", ""));
    }

    private static String formatMb(double mb) {
        return String.format("%.2f MB", mb);
    }

    private static String formatDuration(double seconds) {
        if (seconds >= 60) {
            return String.format("%.0f 分钟", seconds / 60.0);
        }
        return String.format("%.0f 秒", seconds);
    }

    /** 变化趋势箭头：持平 →，增加 ↑，减少 ↓ */
    private static String trendArrow(double diff, String unit) {
        if (Math.abs(diff) < 0.005) {
            return "→";
        }
        return diff > 0 ? String.format("↑ %.2f %s", diff, unit)
                : String.format("↓ %.2f %s", -diff, unit);
    }

    /** 最后一次备份时间（如 12/07/2026.05:00）距巡检时间是否超过 24 小时 */
    private static boolean backupOlderThan24h(String backupDate, String inspectTimeRaw) {
        if (backupDate == null || backupDate.isEmpty() || inspectTimeRaw == null || inspectTimeRaw.length() != 14) {
            return false;
        }
        try {
            java.time.format.DateTimeFormatter fmt = java.time.format.DateTimeFormatter.ofPattern("MM/dd/yyyy.HH:mm");
            java.time.LocalDateTime backup = java.time.LocalDateTime.parse(backupDate, fmt);
            java.time.LocalDateTime inspect = java.time.LocalDateTime.parse(inspectTimeRaw,
                    java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmss"));
            return java.time.Duration.between(backup, inspect).toHours() > 24;
        } catch (java.time.format.DateTimeParseException e) {
            return false;
        }
    }

    /** 两个巡检时间戳（yyyyMMddHHmmss）之间的天数差，解析失败返回 -1 */
    private static double daysBetween(String fromRaw, String toRaw) {
        if (fromRaw == null || toRaw == null || fromRaw.length() != 14 || toRaw.length() != 14) {
            return -1;
        }
        try {
            java.time.format.DateTimeFormatter fmt = java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
            java.time.LocalDateTime from = java.time.LocalDateTime.parse(fromRaw, fmt);
            java.time.LocalDateTime to = java.time.LocalDateTime.parse(toRaw, fmt);
            double seconds = java.time.Duration.between(from, to).getSeconds();
            return seconds > 0 ? seconds / 86400.0 : -1;
        } catch (java.time.format.DateTimeParseException e) {
            return -1;
        }
    }

    private static InspectionReport.CheckItem check(String name, String record, Conclusion conclusion, String suggestion) {
        return new InspectionReport.CheckItem(name, record, conclusion, suggestion);
    }
}
