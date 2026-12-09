package com.dbboys.dialect.gbase8s.inspection;

import com.dbboys.dialect.gbase8s.inspection.InspectionReport.Conclusion;
import com.dbboys.dialect.gbase8s.inspection.InspectionReport.Section;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 根据解析后的巡检数据（本次 + 可选的上次）按巡检报告模板生成报告模型。
 * 检查规则参考 T_XXX业务系统_GBase 8s数据库巡检报告 模板：
 * CPU 空闲不低于 20%、内存使用率不超过 80%、虚拟内存段 class=V 不超过 3 个、
 * 逻辑日志归档、事务回滚率低于 1%、空间使用率超过 80% 需关注（plogdbs/llogdbs 除外）、
 * 检查点 Total Time 不超过 10 秒、IO 队列 maxlen 不超过 1024 等。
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
        report.systemName = systemName == null || systemName.isBlank() ? "XXX" : systemName.trim();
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

    // ---------- 1. 概述：环境说明 ----------
    private static void buildEnvRows(InspectionReport report, InspectionData cur) {
        List<String[]> rows = report.envRows;
        int seq = 1;
        rows.add(row(seq++, "主机名", cur.hostName, ""));
        rows.add(row(seq++, "操作系统", join(cur.osName, cur.osRelease, cur.osArch), ""));
        rows.add(row(seq++, "CPU数", cur.cpuCount > 0 ? cur.cpuCount + " cores" : "", ""));
        rows.add(row(seq++, "物理内存", cur.memoryTotalMb > 0 ? cur.memoryTotalMb / 1024 + " GB" : "", ""));
        rows.add(row(seq++, "数据库版本", cur.serverFullVersion.isEmpty() ? cur.serverVersion : cur.serverFullVersion, ""));
        StringBuilder dbs = new StringBuilder();
        for (String[] db : cur.databaseRows) {
            if (dbs.length() > 0) {
                dbs.append(", ");
            }
            dbs.append(db[0].trim());
        }
        rows.add(row(seq++, "数据库名称", dbs.toString(), ""));
        rows.add(row(seq++, "实例名", cur.instanceName, ""));
        StringBuilder clusterEnv = new StringBuilder("PRI");
        for (String type : cur.clusterNodeTypes) {
            clusterEnv.append('+').append(type);
        }
        rows.add(row(seq++, "集群环境", cur.clusterPresent ? clusterEnv.toString() : "单实例", ""));
        rows.add(row(seq, "业务系统名称", report.systemName, ""));
    }

    // ---------- 1.2 巡检记录 ----------
    private static void buildRecordRows(InspectionReport report) {
        List<String[]> rows = report.recordRows;
        int seq = 1;
        rows.add(row(seq++, "上次巡检日期", report.prevInspectTime, ""));
        rows.add(row(seq++, "本次巡检日期", report.inspectTime, ""));
        rows.add(row(seq++, "巡检工程师", report.engineer, ""));
        rows.add(row(seq, "巡检脚本", "sh GBase8schk.sh", ""));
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
            cpu.check = check("系统CPU使用率", "无 vmstat.unl 数据", Conclusion.NORMAL, "");
        } else {
            double usage = 100 - cur.cpuIdleAvg;
            boolean ok = cur.cpuIdleAvg >= 20;
            cpu.check = check("系统CPU使用率",
                    String.format("平均空闲 %.1f%%（使用率 %.1f%%）", cur.cpuIdleAvg, usage),
                    ok ? Conclusion.NORMAL : Conclusion.ATTENTION,
                    ok ? "" : "CPU 使用率偏高，建议关注业务高峰期的 CPU 负载");
        }
        cpu.note = "检查命令：vmstat 1 5；输出文件：vmstat.unl。id 列为空闲百分比，一般不低于 20%（即使用率 80%）正常。";
        report.sections.add(cpu);

        Section mem = new Section("2.2.2", "系统内存使用率");
        if (cur.memoryTotalMb <= 0 || cur.memoryFreeMb < 0) {
            mem.check = check("系统内存使用率", "无 onstat_g_osi.unl 数据", Conclusion.NORMAL, "");
        } else {
            double usedPct = (cur.memoryTotalMb - cur.memoryFreeMb) * 100.0 / cur.memoryTotalMb;
            Conclusion level = usedPct <= 80 ? Conclusion.NORMAL
                    : usedPct <= 90 ? Conclusion.ATTENTION : Conclusion.ABNORMAL;
            mem.check = check("系统内存使用率",
                    String.format("总内存 %d MB，空闲 %d MB，使用率 %.1f%%",
                            cur.memoryTotalMb, cur.memoryFreeMb, usedPct),
                    level,
                    level == Conclusion.NORMAL ? "" : "内存使用率偏高，建议关注内存增长趋势避免系统内存用满");
        }
        mem.note = "检查命令：onstat -g osi；输出文件：onstat_g_osi.unl。System memory 为系统总内存，System free memory 为系统空余内存，按比例计算使用率。";
        report.sections.add(mem);
    }

    // ---------- 2.3 实例运行概况 ----------
    private static void buildInstanceSections(InspectionReport report, InspectionData cur, InspectionData prev) {
        Section status = new Section("2.3.1", "实例状态检查");
        boolean statusOk = cur.instanceStatus.contains("On-Line") || cur.instanceStatus.contains("Read-Only");
        status.check = check("数据库实例状态",
                cur.instanceStatus.isEmpty() ? "无 onstat_p.unl 数据" : cur.instanceStatus,
                cur.instanceStatus.isEmpty() ? Conclusion.NORMAL : statusOk ? Conclusion.NORMAL : Conclusion.ABNORMAL,
                statusOk || cur.instanceStatus.isEmpty() ? "" : "实例未处于 On-Line 状态，请立即检查");
        status.note = "检查命令：onstat -；输出文件：onstat_p.unl。主节点显示 On-Line 正常，备节点显示 Read-Only 正常。";
        report.sections.add(status);

        Section cluster = new Section("2.3.2", "集群状态检查");
        if (!cur.clusterPresent) {
            cluster.check = check("数据库集群状态", "单实例或无集群数据", Conclusion.NORMAL, "");
        } else {
            List<String> disconnected = new ArrayList<>();
            for (String[] node : cur.clusterNodes) {
                if (node[1].toLowerCase().contains("disconnected")) {
                    disconnected.add(node[0]);
                }
            }
            if (!disconnected.isEmpty()) {
                cluster.check = check("数据库集群状态",
                        "Disconnected实例：" + String.join("、", disconnected),
                        Conclusion.ABNORMAL,
                        "存在断开的集群节点，请立即检查集群网络与节点状态");
            } else {
                cluster.check = check("数据库集群状态", "Connected,Active", Conclusion.NORMAL, "");
            }
        }
        cluster.note = "检查命令：onstat -g cluster；输出文件：onstat_g_cluster.unl。备机实例状态显示 Connected,On 或 Connected,Active 正常。";
        report.sections.add(cluster);

        Section uptime = new Section("2.3.3", "运行时间检查");
        uptime.check = check("数据库实例运行时间",
                cur.upTimeText.isEmpty() ? "无数据" : "已运行 " + cur.upTimeText,
                Conclusion.NORMAL, "");
        uptime.note = "检查命令：onstat -；输出文件：onstat_p.unl。Up 后面显示的为数据库已运行时间。";
        report.sections.add(uptime);

        Section seg = new Section("2.3.4", "实例虚拟内存段检查");
        if (cur.virtualSegmentCount < 0) {
            seg.check = check("实例内存", "无 onstat_g_seg.unl 数据", Conclusion.NORMAL, "");
        } else {
            boolean ok = cur.virtualSegmentCount <= 3;
            seg.check = check("实例内存", "虚拟内存段（class=V）个数：" + cur.virtualSegmentCount,
                    ok ? Conclusion.NORMAL : Conclusion.ATTENTION,
                    ok ? "" : "虚拟内存段个数超过 3 个，需关注是否持续增长，避免系统内存用满");
        }
        seg.note = "检查命令：onstat -g seg；输出文件：onstat_g_seg.unl。class 列为 V 的行数一般不超过 3 个。";
        report.sections.add(seg);

        Section params = new Section("2.3.5", "参数检查");
        params.check = check("实例参数变更",
                cur.onlineLogPresent ? (cur.paramsModified ? "online.log 中存在 modified 关键字" : "未见参数变更")
                        : "无 online.log 数据",
                cur.paramsModified ? Conclusion.ATTENTION : Conclusion.NORMAL,
                cur.paramsModified ? "参数发生过变更，请确认变更内容与影响" : "");
        params.note = "检查命令：onstat -m；输出文件：online.log。online.log 中无 modified 关键字表示参数无变更。";
        report.sections.add(params);

        Section llog = new Section("2.3.6", "逻辑日志使用检查");
        if (cur.logicalLogTotal < 0) {
            llog.check = check("逻辑日志使用", "无 onstat_l.unl 数据", Conclusion.NORMAL, "");
        } else {
            boolean ok = cur.logicalLogNotArchived <= 1;
            StringBuilder record = new StringBuilder();
            if (cur.avgLogsPerDay >= 0) {
                record.append(String.format("平均每天使用 %.0f 个逻辑日志，", cur.avgLogsPerDay));
            }
            record.append(String.format("当前日志 %d 个，未归档 %d 个",
                    cur.logicalLogTotal, cur.logicalLogNotArchived));
            llog.check = check("逻辑日志使用", record.toString(),
                    ok ? Conclusion.NORMAL : Conclusion.ABNORMAL,
                    ok ? "" : "未归档逻辑日志超过 1 个，存在日志未及时归档，需配置实时归档");
        }
        llog.note = "检查命令：onstat -l；输出文件：onstat_l.unl。flags 列日志状态为 U-B 表示正常归档，未归档日志超过 1 个为异常。";
        report.sections.add(llog);

        Section txn = new Section("2.3.7", "事务提交数检查");
        if (cur.commitCount < 0) {
            txn.check = check("事务提交数", "无 onstat_p.unl 数据", Conclusion.NORMAL, "");
        } else {
            String record;
            if (prev != null && prev.commitCount >= 0 && prev.commitCount <= cur.commitCount) {
                double days = daysBetween(prev.inspectTimeRaw, cur.inspectTimeRaw);
                if (days > 0) {
                    record = String.format("共提交 %d 个事务，自上次巡检以来平均每天提交 %.0f 个",
                            cur.commitCount, (cur.commitCount - prev.commitCount) / days);
                } else {
                    record = String.format("共提交 %d 个事务", cur.commitCount);
                }
            } else if (cur.upDays > 0) {
                record = String.format("共提交 %d 个事务，平均每天提交 %.0f 个",
                        cur.commitCount, cur.commitCount / cur.upDays);
            } else {
                record = String.format("共提交 %d 个事务", cur.commitCount);
            }
            txn.check = check("事务提交数", record, Conclusion.NORMAL, "");
        }
        txn.note = "检查命令：onstat -p；输出文件：onstat_p.unl。统计事务提交数及平均每天提交数。";
        report.sections.add(txn);

        Section onlineLog = new Section("2.3.8", "online.log日志检查");
        boolean logOk = cur.onlineLogBadLines.isEmpty();
        onlineLog.check = check("检查online.log",
                !cur.onlineLogPresent ? "无 online.log 数据" : logOk ? "无明显异常"
                        : "发现 " + cur.onlineLogBadLines.size() + " 行含 assert/err/fail/full 关键字",
                logOk ? Conclusion.NORMAL : Conclusion.ATTENTION,
                logOk ? "" : "请人工确认 online.log 中的异常关键字行");
        onlineLog.note = "检查命令：onstat -m；输出文件：online.log。online.log 文件中无 assert、err、fail、full 关键字正常。";
        if (!logOk) {
            onlineLog.tableHeaders = List.of("行内容");
            List<String[]> rows = new ArrayList<>();
            for (String line : cur.onlineLogBadLines) {
                rows.add(new String[]{line});
            }
            onlineLog.tableRows = rows;
        }
        report.sections.add(onlineLog);

        Section backup = new Section("2.3.9", "备份检查");
        backup.check = check("数据库备份",
                cur.lastBackupDate.isEmpty() ? "未获取到备份时间" : "最后一次备份时间：" + cur.lastBackupDate,
                cur.lastBackupDate.isEmpty() ? Conclusion.ATTENTION : Conclusion.NORMAL,
                cur.lastBackupDate.isEmpty() ? "请确认是否有完善的备份策略" : "");
        backup.note = "检查命令：onstat -g arc；输出文件：onstat_g_arc.unl。date 显示时间为最后一次备份时间。";
        report.sections.add(backup);
    }

    // ---------- 2.4 空间与磁盘IO ----------
    private static void buildSpaceIoSections(InspectionReport report, InspectionData cur, InspectionData prev) {
        Section spaceStatus = new Section("2.4.1", "空间状态");
        if (cur.chunkTotal < 0) {
            spaceStatus.check = check("数据库空间状态", "无 onstat_d.unl 数据", Conclusion.NORMAL, "");
        } else {
            boolean ok = cur.chunkDownCount == 0;
            spaceStatus.check = check("数据库空间状态",
                    String.format("共 %d 个 chunk，down 状态 %d 个", cur.chunkTotal, cur.chunkDownCount),
                    ok ? Conclusion.NORMAL : Conclusion.ABNORMAL,
                    ok ? "" : "存在 down 状态的 chunk，请立即检查磁盘与 chunk 状态");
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
        List<String> headers = new ArrayList<>(List.of(
                "DBS Num", "空间名", "空间类型", "空间总大小", "空间剩余大小", "空间使用率", "空间页大小", "空间chunk个数"));
        if (hasPrev) {
            headers.add("上次巡检剩余");
            headers.add("变化趋势");
        }
        List<String> attention = new ArrayList<>();
        for (InspectionData.DbspaceRow d : cur.dbspaces) {
            List<String> cols = new ArrayList<>(List.of(
                    d.num, d.name, d.type, d.totalSize, d.freeSize, d.usedPct, d.pageSize, d.nchunks));
            if (hasPrev) {
                InspectionData.DbspaceRow p = prevMap.get(d.name);
                String prevFree = p == null ? "-" : p.freeSize;
                String trend = "-";
                if (p != null && p.freeGb >= 0 && d.freeGb >= 0) {
                    trend = trendArrow(d.freeGb - p.freeGb, "GB");
                }
                cols.add(prevFree);
                cols.add(trend);
            }
            rows.add(cols.toArray(new String[0]));
            double pct = parsePct(d.usedPct);
            if (pct > 80 && !isLogSpace(d.name)) {
                attention.add(d.name + " 空间使用率 " + d.usedPct);
            }
        }
        spaceUsage.tableHeaders = headers;
        spaceUsage.tableRows = rows;
        spaceUsage.check = check("数据库空间使用率",
                attention.isEmpty() ? "各空间使用率正常" : String.join("；", attention),
                attention.isEmpty() ? Conclusion.NORMAL : Conclusion.ATTENTION,
                attention.isEmpty() ? "" : "如持续增长需及时扩容");
        spaceUsage.note = "检查命令：dbaccess sysmaster 查询 syschktab/sysdbstab；输出文件：dbspace.unl。空间使用率超过 80% 需关注扩容，plogdbs、llogdbs 无需关注。";
        report.sections.add(spaceUsage);

        Section writeMode = new Section("2.4.3", "磁盘写入方式检查");
        if (cur.fgWrites < 0 || cur.lruWrites < 0) {
            writeMode.check = check("磁盘写入方式", "无 onstat_F.unl 数据", Conclusion.NORMAL, "");
        } else {
            boolean ok = cur.fgWrites == 0 && cur.lruWrites == 0;
            writeMode.check = check("磁盘写入方式",
                    String.format("Fg Writes=%d，LRU Writes=%d", cur.fgWrites, cur.lruWrites),
                    ok ? Conclusion.NORMAL : Conclusion.ATTENTION,
                    ok ? "" : "存在前台写或 LRU 写，说明缓冲池压力较大，建议调整 LRU 参数");
        }
        writeMode.note = "检查命令：onstat -F；输出文件：onstat_F.unl。无 Fg Writes、LRU Writes 正常。";
        report.sections.add(writeMode);

        Section ckp = new Section("2.4.4", "检查点执行时间检查");
        if (cur.checkpointMaxSeconds < 0) {
            ckp.check = check("检查点执行时间", "无 onstat_g_ckp.unl 数据", Conclusion.NORMAL, "");
        } else {
            boolean ok = cur.checkpointMaxSeconds <= 10;
            ckp.check = check("检查点执行时间",
                    String.format("最近检查点 Total Time 最大 %.1f 秒", cur.checkpointMaxSeconds),
                    ok ? Conclusion.NORMAL : Conclusion.ATTENTION,
                    ok ? "" : "检查点时间较长，关注是否是批处理或 IO 性能慢导致");
        }
        ckp.note = "检查命令：onstat -g ckp；输出文件：onstat_g_ckp.unl。Total Time 一般不超过 10 秒。";
        report.sections.add(ckp);

        Section ioq = new Section("2.4.5", "IO队列检查");
        if (cur.ioqMaxLen < 0) {
            ioq.check = check("磁盘IO队列", "无 onstat_g_ioq.unl 数据", Conclusion.NORMAL, "");
        } else {
            boolean ok = cur.ioqMaxLen <= 1024;
            ioq.check = check("磁盘IO队列", "AIO 队列 maxlen 最大值：" + cur.ioqMaxLen,
                    ok ? Conclusion.NORMAL : Conclusion.ATTENTION,
                    ok ? "" : "IO 队列较长，服务器磁盘性能较低，建议关注磁盘 IO 性能");
        }
        ioq.note = "检查命令：onstat -g ioq；输出文件：onstat_g_ioq.unl。maxlen 一般不超过 1024 正常。";
        report.sections.add(ioq);

        Section tabIo = new Section("2.4.6", "热点表");
        tabIo.tableHeaders = List.of("库名", "表名", "行数", "表大小", "磁盘读页数", "缓存读页数",
                "缓存写页数", "磁盘写页数", "磁盘读写页数", "读命中率", "写命中率");
        List<String[]> ioRows = new ArrayList<>();
        for (int i = 0; i < Math.min(10, cur.tabIoRows.size()); i++) {
            String[] c = cur.tabIoRows.get(i);
            ioRows.add(new String[]{c[0], c[1], c[2], c[3], c[6], c[7], c[8], c[9], c[10], c[11], c.length > 12 ? c[12] : ""});
        }
        tabIo.tableRows = ioRows;
        tabIo.check = check("热点表",
                ioRows.isEmpty() ? "无 tab_io.unl 数据" : "已列出磁盘读写页数前 " + ioRows.size() + " 的表",
                Conclusion.NORMAL, "如热点表的读命中率和写命中率都很低，考虑增加数据库 BUFFERPOOL 大小");
        tabIo.note = "输出文件：tab_io.unl。关注前 10 个表的 IO 情况，这些表为业务热点表。";
        report.sections.add(tabIo);
    }

    // ---------- 2.5 库与表检查 ----------
    private static void buildDbTableSections(InspectionReport report, InspectionData cur, InspectionData prev) {
        Section logging = new Section("2.5.1", "数据库日志模式");
        List<String> notUnbuf = new ArrayList<>();
        logging.tableHeaders = List.of("库名", "属主", "创建时间", "所在空间", "日志模式");
        List<String[]> dbRows = new ArrayList<>();
        for (String[] db : cur.databaseRows) {
            dbRows.add(new String[]{db[0].trim(), db[1].trim(), db[2].trim(), db[3].trim(), db[4].trim()});
            if (!db[4].trim().equalsIgnoreCase("Unbuffered logging")) {
                notUnbuf.add(db[0].trim() + "(" + db[4].trim() + ")");
            }
        }
        logging.tableRows = dbRows;
        logging.check = check("数据库日志模式",
                notUnbuf.isEmpty() ? "均为 Unbuffered logging" : String.join("；", notUnbuf),
                notUnbuf.isEmpty() ? Conclusion.NORMAL : Conclusion.ATTENTION,
                notUnbuf.isEmpty() ? "" : "生产环境数据库日志模式要求使用 Unbuffered logging");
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
        List<String> headers = new ArrayList<>(List.of(
                "库名", "表名", "extents", "行数", "总数据页", "总大小", "已用页数", "已用大小"));
        if (hasPrev) {
            headers.add("上次总大小");
            headers.add("变化趋势");
        }
        List<String[]> rows = new ArrayList<>();
        List<String> nearLimit = new ArrayList<>();
        int limit = Math.min(10, sortedSpace.size());
        for (int i = 0; i < limit; i++) {
            InspectionData.TabSpaceRow ts = sortedSpace.get(i);
            String[] c = ts.cols;
            List<String> cols = new ArrayList<>(List.of(
                    c[0].trim(), c[1].trim(), c[3].trim(), c[4].trim(), c[7].trim(), c[8].trim(), c[9].trim(), c[10].trim()));
            if (hasPrev) {
                Double prevMb = prevTotal.get(c[0].trim() + "|" + c[1].trim());
                cols.add(prevMb == null ? "-" : formatMb(prevMb));
                String trend = "-";
                if (prevMb != null && ts.totalMb >= 0) {
                    trend = trendArrow(ts.totalMb - prevMb, "MB");
                }
                cols.add(trend);
            }
            rows.add(cols.toArray(new String[0]));
        }
        for (InspectionData.TabSpaceRow ts : sortedSpace) {
            double nptotal = InspectionDataParser.parseDouble(
                    ts.cols.length > 7 ? ts.cols[7].trim() : "");
            if (nptotal > 16777216 * 0.9) {
                nearLimit.add(ts.cols[1].trim() + "（" + ts.cols[8].trim() + "）");
            }
        }
        tabSpace.tableHeaders = headers;
        tabSpace.tableRows = rows;
        tabSpace.check = check("大表空间使用情况",
                nearLimit.isEmpty() ? "未见接近 1600w page 上限表" : String.join("；", nearLimit),
                nearLimit.isEmpty() ? Conclusion.NORMAL : Conclusion.ATTENTION,
                nearLimit.isEmpty() ? "" : "表总页数接近单表 1600w page 上限，建议拆分或重建大表");
        tabSpace.note = "输出文件：tab_space.unl。关注大表的空间占用情况。";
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
            lockRows.add(new String[]{c[0].trim(), c[1].trim(), c[2].trim(), c[3].trim(), c[4].trim()});
        }
        for (String[] c : sortedLocks) {
            long deadlocks = InspectionDataParser.parseLong(c[4].trim());
            if (deadlocks > 0) {
                deadlockTables.add(c[1].trim() + "（" + c[4].trim() + "）");
            }
        }
        lock.tableRows = lockRows;
        lock.check = check("数据库锁使用情况",
                deadlockTables.isEmpty() ? "未见死锁" : String.join("；", deadlockTables),
                deadlockTables.isEmpty() ? Conclusion.NORMAL : Conclusion.ATTENTION,
                deadlockTables.isEmpty() ? "" : "关注死锁较多的表是否持续增长，如影响业务需优化业务流程");
        lock.note = "输出文件：tab_lock.unl。关注死锁较多的表。";
        report.sections.add(lock);

        Section seqScan = new Section("2.5.4", "表顺序扫描");
        seqScan.tableHeaders = List.of("库名", "表名", "行数", "总大小", "已用大小", "扫描次数");
        List<String[]> scanRows = new ArrayList<>();
        for (String[] c : cur.tabIoRows) {
            double nrows = InspectionDataParser.parseDouble(c[2].trim());
            double seqscans = InspectionDataParser.parseDouble(c[5].trim());
            if (nrows >= 10000000 && seqscans > 1000) {
                scanRows.add(new String[]{c[0].trim(), c[1].trim(), c[2].trim(), c[3].trim(), c[4].trim(), c[5].trim()});
                if (scanRows.size() >= 10) {
                    break;
                }
            }
        }
        seqScan.tableRows = scanRows;
        seqScan.check = check("数据库顺序扫描",
                scanRows.isEmpty() ? "未见大表频繁顺序扫描" : "发现 " + scanRows.size() + " 个大表频繁顺序扫描",
                scanRows.isEmpty() ? Conclusion.NORMAL : Conclusion.ATTENTION,
                scanRows.isEmpty() ? "" : "存在大表的频繁顺序扫描，需考虑创建索引优化");
        seqScan.note = "输出文件：tab_io.unl。关注 1000 万行以上且扫描次数超过 1000 次的大表。";
        report.sections.add(seqScan);

        Section lockLevel = new Section("2.5.5", "表锁粒度");
        lockLevel.tableHeaders = List.of("库名", "表名", "创建时间", "行数", "锁粒度");
        List<String[]> pageLockRows = new ArrayList<>();
        for (InspectionData.StatRow s : cur.statRows) {
            if ("P".equalsIgnoreCase(s.lockLevel) || "B".equalsIgnoreCase(s.lockLevel)) {
                pageLockRows.add(new String[]{s.dbName, s.tabName, s.created, s.realRows, s.lockLevel});
            }
        }
        lockLevel.tableRows = pageLockRows;
        lockLevel.check = check("表锁粒度",
                cur.statRows.isEmpty() ? "无 *_stat.unl 数据" : pageLockRows.isEmpty() ? "无锁粒度为 page 的表"
                        : "发现 " + pageLockRows.size() + " 个锁粒度为 page 的表",
                pageLockRows.isEmpty() ? Conclusion.NORMAL : Conclusion.ATTENTION,
                pageLockRows.isEmpty() ? "" : "锁粒度为 page 的表建议修改为 row 锁粒度");
        lockLevel.note = "输出文件：*_stat.unl（* 为库名）。";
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
            statRowsOut.add(new String[]{s.dbName, s.tabName, s.nrows, s.realRows, s.ustlowts});
            if (s.nrowsNum >= 0 && s.realRowsNum > 0) {
                double bigger = Math.max(s.realRowsNum, Math.max(s.nrowsNum, 0));
                double smaller = Math.max(Math.min(s.realRowsNum, Math.max(s.nrowsNum, 0)), 1);
                if (bigger / smaller > 10) {
                    diffTables.add(s.dbName + ":" + s.tabName);
                }
            }
        }
        stats.tableRows = statRowsOut;
        stats.check = check("数据库统计更新",
                cur.statRows.isEmpty() ? "无 *_stat.unl 数据" : diffTables.isEmpty()
                        ? "超 100 万行的 " + statRowsOut.size() + " 个表统计信息无明显差异"
                        : "以下表统计信息差异超过 10 倍：" + String.join("、", diffTables),
                diffTables.isEmpty() ? Conclusion.NORMAL : Conclusion.ATTENTION,
                diffTables.isEmpty() ? "" : "系统表行数与真实行数差异超过 10 倍，需及时做统计更新（update statistics）");
        stats.note = "输出文件：*_stat.unl（* 为库名）。列出真实数据量超过 100 万行的所有表，差异超过 10 倍的需关注。";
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
            report.overallConclusion = "数据库存在异常检查项，需尽快处理，详见各小节。";
        } else if (hasAttention) {
            report.overallLevel = Conclusion.ATTENTION;
            report.overallConclusion = "数据库总体运行良好，存在需要关注的检查项，详见各小节。";
        } else {
            report.overallLevel = Conclusion.NORMAL;
            report.overallConclusion = "数据库总体运行良好，未见明显异常。";
        }
    }

    private static boolean isLogSpace(String name) {
        String n = name == null ? "" : name.toLowerCase();
        return n.contains("plog") || n.contains("llog") || n.contains("temp");
    }

    private static double parsePct(String usedPct) {
        return InspectionDataParser.parseDouble(usedPct.replace("%", ""));
    }

    private static String formatMb(double mb) {
        return String.format("%.2f MB", mb);
    }

    /** 变化趋势箭头：持平 →，增加 ↑，减少 ↓ */
    private static String trendArrow(double diff, String unit) {
        if (Math.abs(diff) < 0.005) {
            return "→";
        }
        return diff > 0 ? String.format("↑ %.2f %s", diff, unit)
                : String.format("↓ %.2f %s", -diff, unit);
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
