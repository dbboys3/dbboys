package com.dbboys.dialect.gbase8s.inspection;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;

/**
 * 巡检数据解析与报告分析测试：在临时目录构造最小化的 GBase8schk 巡检数据，
 * 验证 {@link InspectionDataParser} 的解析结果和 {@link InspectionAnalyzer} 的检查结论。
 */
public class InspectionDataParserTest {

    private Path dir;

    public void setUp() throws IOException {
        dir = Files.createTempDirectory("inspection_test")
                .resolve("GBase8schk_testdb_20261207153002");
        Files.createDirectories(dir);

        write("onstat_p.unl", """
                GBase Database Server Version 12.10.FC4G1AEE -- On-Line -- Up 87 days 01:04:12 -- 193658752 Kbytes

                Profile
                dskreads   pagreads   bufreads   %cached dskwrits   pagwrits   bufwrits   %cached
                1173930880 27875414463 539159060229 99.78   1029184292 7068359634 18187432296 94.35

                isamtot    open       start      read       write      rewrite    delete     commit     rollbk
                934676254534 119186208818 81121425362 174600097473 7823924894 496891017  187315462  504971102  13396760

                ovlock     ovuserthread ovbuff     usercpu  syscpu   numckpts   flushes
                0          0            0          4734787.65 428314.94 26485      349190
                """);

        write("vmstat.unl", """
                procs -----------memory---------- ---swap-- -----io---- -system-- ------cpu-----
                 r  b   swpd   free   buff  cache   si   so    bi    bo   in   cs us sy id wa st
                 0  0      0 187422400 430784 307665344    0    0   58    18    0    0  1  1 99  0  0
                 2  0      0 187417664 430784 307668480    0    0  260   468 15892 18058  1  0 90  0  0
                """);

        write("machine.unl",
                "Linux|4.19.90-89.43.v2401|host1|#1 SMP|aarch64|128|128|65536|1099511627776|549755813888|32768|\n");

        write("onstat_g_seg.unl", """
                GBase Database Server Version 12.10.FC4G1AEE -- On-Line -- Up 87 days 01:04:11 -- 193658752 Kbytes

                Segment Summary:
                id         key        addr             size             ovhd     class blkused  blkfree
                1142816768 52564801   44000000         1432485888       17220440 R     349721   7
                1142849537 52564802   99620000         20971520000      245761992 V     1863271  3256729
                Total:     -          -                198306562048     -        -     45157952 3256736
                """);

        write("onstat_l.unl", """
                GBase Database Server Version 12.10.FC4G1AEE -- On-Line -- Up 87 days 01:04:12 -- 193658752 Kbytes

                address          number   flags    uniqid   begin                size     used    %used
                ac64bfa0         7        U-B----  52159    3:53               250000   250000   100.00
                ac832fa0         8        U------  52160    4:53               250000   219200    87.68
                """);

        write("dbspace.unl", """
                1|rootdbs|Dbspace|9.54GB|9.45GB|0.92%|2KB|1|
                2|plogdbs|Dbspace|39.06GB|0.92GB|97.65%|2KB|1|
                3|datadbs|Dbspace|500.00GB|20.00GB|96.00%|16KB|40|
                """);

        write("tab_lock.unl", """
                beebhxdb|pe50_idx02|4046269821.0|0.0|0.0|
                beebhxdb|rapfx0|4001509726.0|100.0|5.0|
                """);

        write("database.unl", "beebhxdb|gbasedbt|2026-09-11 T|datadbs|Unbuffered logging|\n");

        write("testdb_stat.unl", """
                japf70|2026-09-11|64105010.0|64924310.0|R|2026-09-13 00:55:24|ja70_idx01|ja70acid|32440843.0|
                bigtable|2026-09-11|1000000.0|2000000.0|P|2026-09-13 00:55:24|big_idx01|col1|100.0|
                smalltable|2026-09-11|500000.0|500000.0|R|2026-09-13 00:55:24|sm_idx01|col1|10.0|
                """);

        write("tab_io.unl", """
                beebhxdb|abpf40|15962825.0|11000.00MB|10847.41MB|5.0|42517557.0|704417191.0|18781595.0|1084578.0|43602135.0|94.3|94.54|
                beebhxdb|bigscan|20000000.0|5000.00MB|4000.00MB|5000.0|100.0|200.0|10.0|5.0|105.0|90.0|80.0|
                """);
    }

    public void tearDown() throws IOException {
        Path tempRoot = dir.getParent();
        if (tempRoot != null && Files.exists(tempRoot)) {
            Files.walk(tempRoot)
                    .sorted(Comparator.reverseOrder())
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException ignored) {
                        }
                    });
        }
    }

    @Test
    public void parsesDirectoryNameAndHeader() {
        InspectionData data = InspectionDataParser.parse(dir);
        Assert.assertEquals("testdb", data.instanceName, "instance name");
        Assert.assertEquals("20261207153002", data.inspectTimeRaw, "inspect time");
        Assert.assertEquals("On-Line", data.instanceStatus, "instance status");
        Assert.assertEquals("12.10.FC4G1AEE", data.serverVersion, "server version");
        Assert.assertEquals(87.0, data.upDays, "up days");
    }

    @Test
    public void parsesLegacyInformixStyleHeader() throws IOException {
        // 旧版（8s V8.8 / Informix 风格）头行：实例名: On-Line -- Up ... -- ... Kbytes，无版本号段；
        // isamtot 表头比新版多 begin 列（10 列），数据行只有 9 个值（rollbk 缺失），按表头列号取对应列的值
        write("onstat_p.unl", """
                gbase01: On-Line -- Up 1 days 21:44:33 -- 2164648 Kbytes

                Profile
                isamtot    open       start      read       write      rewrite    delete     begin      commit     rollbk
                170114     6529       45877      84300      507        10         0          3683       33
                """);
        // 旧版 onstat -V 直接输出版本串
        write("onstat_V.unl", "GBase8sV8.8_3.6.5_2L1_13\n");
        InspectionData data = InspectionDataParser.parse(dir);
        Assert.assertEquals("On-Line", data.instanceStatus, "legacy header status");
        Assert.assertEquals("1 days 21:44:33", data.upTimeText, "legacy header uptime");
        Assert.assertEquals(2164648L, data.sharedMemoryKb, "legacy header shared memory kb");
        Assert.assertEquals(1.0, data.upDays, "legacy header up days");
        // 按表头列号取对应列：commit=33、rollbk 缺失
        Assert.assertEquals(33L, data.commitCount, "legacy header commit count");
        Assert.assertEquals(-1L, data.rollbkCount, "legacy header rollbk missing");
        Assert.assertEquals("GBase8sV8.8_3.6.5_2L1_13", data.serverFullVersion, "legacy onstat -V version");
    }

    @Test
    public void parsesLongFormatLogFlags() throws IOException {
        // 部分版本 flags 为 12 位（如 U-B---------、U---C-L---R-），A 开头为新增空闲日志不算未归档
        write("onstat_l.unl", """
                gbase01: On-Line -- Up 2 days 00:21:33 -- 2164648 Kbytes

                address          number   flags        uniqid   begin                size     used    %used
                b572afb0         7        U-B--------- 13       3:53                51200        1     0.00
                bff9af90         8        U-B--------- 14       3:51253             51200    51200   100.00
                c0119f90         9        U-B--------- 15       3:102453            51200     6657    13.00
                c0298f90         10       U---C-L---R- 16       3:153653            51200      113     0.22
                c0416f90         11       A----------- 0        3:204853            51200        0     0.00
                 5 active, 5 total
                """);
        InspectionData data = InspectionDataParser.parse(dir);
        Assert.assertEquals(5, data.logicalLogTotal, "long flags logical log total");
        Assert.assertEquals(1, data.logicalLogNotArchived, "long flags not archived (U---C)");
    }

    @Test
    public void parsesBackupDurationWithUnrecordedCompletion() throws IOException {
        // SDS 节点 online.log：完成行为小写 "completed without being recorded."，
        // ABORTED 的备份会话不应参与耗时计算
        write("online.log", """
                15:51:07  Level 0 Archive started on rootdbs, plogdbs
                16:09:33  Archive on rootdbs, plogdbs ABORTED.
                16:13:30  Level 0 Archive started on rootdbs, plogdbs
                16:13:31  Archive on rootdbs, plogdbs Completed.
                11:01:44  Level 0 Archive started on rootdbs, plogdbs
                11:17:21  Archive on rootdbs, plogdbs completed without being recorded.
                """);
        InspectionData data = InspectionDataParser.parse(dir);
        // 最后一次备份 11:01:44 → 11:17:21 = 937 秒
        Assert.assertEquals(937.0, data.backupDurationSeconds, "backup duration seconds");
    }

    @Test
    public void analyzerFlagsNeverBackedUp() throws IOException {
        // onstat -g arc 各 dbspace 的 level/date 列全空表示从未备份：结论关注，总结写"从未备份"
        write("onstat_g_arc.unl", """
                gbase01: On-Line -- Up 00:38:50 -- 2113448 Kbytes

                num   DBSpace            Q Size Q Len  Buffer partnum    size     scanner

                Dbspaces - Archive Status
                name               number level date             log        log-position
                rootdbs            1
                plogdbs            2
                llogdbs            3
                """);
        InspectionData data = InspectionDataParser.parse(dir);
        Assert.assertEquals("", data.lastBackupDate, "no backup date");
        InspectionReport report = InspectionAnalyzer.analyze(data, null, "测试系统");
        for (InspectionReport.Section s : report.sections) {
            if (s.number.equals("2.3.10")) {
                Assert.assertEquals(InspectionReport.Conclusion.ATTENTION, s.check.conclusion,
                        "never backed up should be attention");
                Assert.assertEquals("从未备份", s.check.summaryRecord, "never backed up summary");
                return;
            }
        }
        Assert.fail("section 2.3.10 not found");
    }

    @Test
    public void parsesAvgLogsWithDatePrefixedOnlineLog() throws IOException {
        // 部分版本 online.log 行首带日期：12/10/26 01:09:02  Thu Dec 10 - loguniq 1, ...
        write("online.log", """
                12/10/26 01:09:02  Thu Dec 10 - loguniq 1, logpos 0x424, timestamp: 0xaf Interval: 2
                12/10/26 01:09:06  Thu Dec 10 - loguniq 3, logpos 0x466018, timestamp: 0x2d0bb Interval: 3
                12/10/26 01:09:09  Logical Log 1 Complete, Current 5.
                12/10/26 01:10:09  Logical Log 3 Complete, Current 7.
                """);
        InspectionData data = InspectionDataParser.parse(dir);
        // 同一天按 1 天计：日志 1~3 共 3 个
        Assert.assertEquals(3.0, data.avgLogsPerDay, "avg logs per day");
    }

    @Test
    public void parsesAvgLogsFromLoguniqAndCollectsModifiedLines() throws IOException {
        // 无 Logical Log Complete 行时用检查点行 loguniq 差值估算（SDS 节点）；
        // 含 modified 关键字的行要收集到参数检查记录
        write("online.log", """
                15:07:37  Thu Jan  8 - loguniq 11, logpos 0x8d57018, timestamp: 0x7e6ffb2 Interval: 834
                12/10/26 01:08:34  onconfig file /home/gbasedbt/etc/onconfig.gbase01 modified
                15:20:29  Tue Jan 13 - loguniq 13, logpos 0x19472018, timestamp: 0x10ee947c Interval: 1828
                """);
        InspectionData data = InspectionDataParser.parse(dir);
        // Jan 8 → Jan 13 共 5 天，loguniq 11 → 13 用了 2 个，日均 0.4
        Assert.assertEquals(0.4, data.avgLogsPerDay, "avg logs per day via loguniq");
        Assert.assertTrue(data.paramsModified, "params modified");
        Assert.assertEquals(1, data.paramModifiedLines.size(), "modified lines collected");
        InspectionReport report = InspectionAnalyzer.analyze(data, null, "测试");
        for (InspectionReport.Section s : report.sections) {
            if (s.number.equals("2.3.5")) {
                Assert.assertContains(s.check.record, "modified", "params record lists matched line");
                Assert.assertEquals("发现 1 条参数变更记录", s.check.summaryRecord, "params summary");
            }
        }
    }

    @Test
    public void parsesCountersAndVmstat() {
        InspectionData data = InspectionDataParser.parse(dir);
        Assert.assertEquals(504971102L, data.commitCount, "commit count");
        Assert.assertEquals(13396760L, data.rollbkCount, "rollbk count");
        Assert.assertEquals(0L, data.ovlock, "ovlock");
        Assert.assertEquals(0L, data.ovuserthread, "ovuserthread");
        Assert.assertEquals(0L, data.ovbuff, "ovbuff");
        Assert.assertEquals(94.5, data.cpuIdleAvg, "cpu idle average");
    }

    @Test
    public void parsesMachineAndDbspace() {
        InspectionData data = InspectionDataParser.parse(dir);
        Assert.assertEquals("Linux", data.osName, "os name");
        Assert.assertEquals("host1", data.hostName, "host name");
        Assert.assertEquals(128, data.cpuCount, "cpu count");
        Assert.assertEquals(1048576L, data.memoryTotalMb, "memory total mb");

        Assert.assertEquals(3, data.dbspaces.size(), "dbspace count");
        InspectionData.DbspaceRow datadbs = data.dbspaces.get(2);
        Assert.assertEquals("datadbs", datadbs.name, "datadbs name");
        Assert.assertEquals(500.0, datadbs.totalGb, "datadbs total gb");
        Assert.assertEquals(20.0, datadbs.freeGb, "datadbs free gb");
    }

    @Test
    public void parsesSegmentsLogicalLogsLocksAndStats() {
        InspectionData data = InspectionDataParser.parse(dir);
        Assert.assertEquals(1, data.virtualSegmentCount, "virtual segment count");
        Assert.assertEquals(2, data.logicalLogTotal, "logical log total");
        Assert.assertEquals(1, data.logicalLogNotArchived, "logical log not archived");
        Assert.assertEquals(5L, data.deadlockTotal, "deadlock total");
        Assert.assertEquals(3, data.statRows.size(), "stat rows");
        Assert.assertEquals(2, data.tabIoRows.size(), "tab io rows");
    }

    @Test
    public void analyzerFlagsAttentionItems() {
        InspectionData data = InspectionDataParser.parse(dir);
        InspectionReport report = InspectionAnalyzer.analyze(data, null, "测试系统");

        Assert.assertEquals("测试系统", report.systemName, "system name");
        // datadbs 使用率 96% > 90%，总体为异常
        Assert.assertEquals(InspectionReport.Conclusion.ABNORMAL, report.overallLevel,
                "overall should be abnormal (datadbs 96% > 90%)");
        Assert.assertEquals("数据库运行存在异常，需要及时处理。", report.overallConclusion,
                "abnormal overall text");

        assertSectionConclusion(report, "2.3.1", InspectionReport.Conclusion.NORMAL);
        // 未归档日志为 1 个，规则为不超过 1 个正常
        assertSectionConclusion(report, "2.3.7", InspectionReport.Conclusion.NORMAL);
        // datadbs 96% 超过 90% 为异常
        assertSectionConclusion(report, "2.4.2", InspectionReport.Conclusion.ABNORMAL);
        // 死锁 5 个/87 天 < 10 个/天，锁使用为正常
        assertSectionConclusion(report, "2.5.3", InspectionReport.Conclusion.NORMAL);
        assertSectionConclusion(report, "2.5.5", InspectionReport.Conclusion.ATTENTION);
        // 测试数据行数差异未超过 10 倍，统计更新为正常
        assertSectionConclusion(report, "2.5.6", InspectionReport.Conclusion.NORMAL);
        assertSectionConclusion(report, "2.5.4", InspectionReport.Conclusion.ATTENTION);
        // 2.5.4 列出行数超 100 万的所有表（2 个），按扫描次数倒序
        for (InspectionReport.Section s : report.sections) {
            if (s.number.equals("2.5.4")) {
                Assert.assertEquals(2, s.tableRows.size(), "seq scan rows over 1M");
                Assert.assertEquals("bigscan", s.tableRows.get(0)[1], "sorted by seqscans desc");
            }
        }
        // 2.5.6 只列出真实行数超 100 万的表（smalltable 50 万行被过滤）
        for (InspectionReport.Section s : report.sections) {
            if (s.number.equals("2.5.6")) {
                Assert.assertEquals(2, s.tableRows.size(), "stat rows over 1M");
                Assert.assertEquals("未见大表统计信息异常", s.check.record, "stats normal record text");
            }
        }
    }

    @Test
    public void analyzerAddsPrevComparisonColumns() {
        InspectionData current = InspectionDataParser.parse(dir);
        InspectionData previous = InspectionDataParser.parse(dir);
        InspectionReport report = InspectionAnalyzer.analyze(current, previous, "测试系统");

        for (InspectionReport.Section s : report.sections) {
            if (s.number.equals("2.4.2")) {
                Assert.assertTrue(s.tableHeaders.contains("上次巡检剩余"), "dbspace prev column");
                Assert.assertTrue(s.tableHeaders.contains("变化趋势"), "dbspace trend column");
                // 与上次完全一致时变化趋势应为持平箭头
                String[] row = s.tableRows.get(0);
                Assert.assertEquals("→", row[row.length - 1], "zero diff trend");
            }
            if (s.number.equals("2.5.2")) {
                Assert.assertTrue(s.tableHeaders.contains("上次总大小"), "tab space prev column");
            }
        }
    }

    @Test
    public void htmlReportContainsKeyContent() throws IOException {
        InspectionData data = InspectionDataParser.parse(dir);
        InspectionReport report = InspectionAnalyzer.analyze(data, null, "测试系统");
        Path output = dir.resolve("report.html");
        InspectionHtmlReport.generate(report, output);
        String html = Files.readString(output, StandardCharsets.UTF_8);
        Assert.assertContains(html, "巡检总体结论", "html overall section");
        Assert.assertContains(html, "测试系统", "html system name");
        Assert.assertContains(html, "空间使用率", "html space usage");
        Assert.assertContains(html, "datadbs", "html datadbs row");
    }

    @Test
    public void reportWritesConclusionOutputAndSectionRefs() throws IOException {
        InspectionData data = InspectionDataParser.parse(dir);
        InspectionReport report = InspectionAnalyzer.analyze(data, null, "测试系统");
        Path output = dir.resolve("report.html");
        InspectionHtmlReport.generate(report, output);
        String html = Files.readString(output, StandardCharsets.UTF_8);
        // 小节检查结论 = 结论内容 + 结论
        Assert.assertContains(html, "未见大表统计信息异常 正常", "section conclusion content + label");
        // 总结表补充说明列：关注行含参考章节且不重复追加，正常行不含参考章节
        Assert.assertContains(html, "参考2.5.4章节", "attention row keeps ref");
        Assert.assertNotContains(html, "参考2.5.4章节，参考", "no duplicate ref appended");
        Assert.assertNotContains(html, "参考2.5.6章节", "normal row has no ref");
    }

    private void assertSectionConclusion(InspectionReport report, String number,
                                         InspectionReport.Conclusion expected) {
        for (InspectionReport.Section s : report.sections) {
            if (s.number.equals(number)) {
                Assert.assertEquals(expected, s.check.conclusion, "section " + number + " conclusion");
                return;
            }
        }
        Assert.fail("section " + number + " not found");
    }

    private void write(String name, String content) throws IOException {
        Files.writeString(dir.resolve(name), content, StandardCharsets.UTF_8);
    }
}
