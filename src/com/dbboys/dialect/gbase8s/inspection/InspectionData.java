package com.dbboys.dialect.gbase8s.inspection;

import java.util.ArrayList;
import java.util.List;

/**
 * 一次巡检数据目录（GBase8schk_<实例名>_<时间戳>）解析后的结构化结果。
 * 所有字段允许为空/默认值，缺失文件时保持默认，由分析器决定如何降级。
 */
public class InspectionData {

    /** 目录名，例如 GBase8schk_jsghx_sds1_20261207153002 */
    public String dirName = "";
    /** 从目录名解析出的实例名（GBase8schk_<实例名>_<时间戳>） */
    public String instanceName = "";
    /** 从目录名解析出的巡检时间（yyyyMMddHHmmss 原始串） */
    public String inspectTimeRaw = "";

    // ---- 主机信息（machine.unl / onstat_g_osi.unl / sqlhosts.unl） ----
    public String osName = "";
    public String osRelease = "";
    public String hostName = "";
    public String osArch = "";
    public int cpuCount = -1;
    /** 物理内存（MB），-1 表示未知 */
    public long memoryTotalMb = -1;
    public long memoryFreeMb = -1;
    /** sqlhosts.unl 中对应实例名行的第三列（IP/主机名） */
    public String sqlhostsIp = "";
    /** onstat 头行末尾的实例共享内存（KB），用于内存使用率计算 */
    public long sharedMemoryKb = -1;

    // ---- 实例信息（onstat_p.unl 头行 / onstat_V.unl） ----
    public String serverVersion = "";
    /** onstat -V 输出的完整版本串（如 12.10.FC4G1AEE_2.2.0_1X6_2） */
    public String serverFullVersion = "";
    public String instanceStatus = "";
    public String upTimeText = "";
    /** 已运行天数，-1 表示未知 */
    public double upDays = -1;

    // ---- onstat_p.unl 计数器 ----
    public long ovlock = -1;
    public long ovuserthread = -1;
    public long ovbuff = -1;
    public long commitCount = -1;
    public long rollbkCount = -1;

    // ---- vmstat.unl ----
    /** CPU 空闲百分比平均值，-1 表示未知 */
    public double cpuIdleAvg = -1;

    // ---- onstat_g_cluster.unl ----
    public boolean clusterPresent = false;
    /** 集群节点（name, status），status 如 SYNC(SDS),Connected,Active */
    public final List<String[]> clusterNodes = new ArrayList<>();
    /** 各节点类型（PRI/SDS/RSS/HDR），用于“集群环境”展示 */
    public final List<String> clusterNodeTypes = new ArrayList<>();

    // ---- onstat_g_seg.unl ----
    /** class=V 的虚拟内存段个数，-1 表示未知 */
    public int virtualSegmentCount = -1;

    // ---- online.log ----
    public boolean onlineLogPresent = false;
    public boolean paramsModified = false;
    /** online.log 中含 modified 关键字的匹配行（参数检查的检查记录） */
    public final List<String> paramModifiedLines = new ArrayList<>();
    public final List<String> onlineLogBadLines = new ArrayList<>();

    // ---- onstat_l.unl 逻辑日志 ----
    public int logicalLogTotal = -1;
    /** flags 中未归档（无 B 标记）的日志个数 */
    public int logicalLogNotArchived = 0;

    // ---- onstat_g_arc.unl 备份 ----
    /** 最后一次备份时间描述（原始串），空表示未知 */
    public String lastBackupDate = "";
    /** 最后一次备份执行耗时（秒），从 online.log Archive started/Completed 计算，-1 表示未知 */
    public double backupDurationSeconds = -1;

    // ---- onstat_d.unl ----
    public int chunkTotal = -1;
    /** flags 含 D（down）的 chunk 个数 */
    public int chunkDownCount = 0;

    /** dbspace 行：num|name|type|total|free|used%|pagesize|nchunks */
    public static class DbspaceRow {
        public String num = "";
        public String name = "";
        public String type = "";
        public String totalSize = "";
        public String freeSize = "";
        public String usedPct = "";
        public String pageSize = "";
        public String nchunks = "";
        /** total/free 的 GB 数值，用于与上次巡检对比，-1 表示解析失败 */
        public double totalGb = -1;
        public double freeGb = -1;
    }
    public final List<DbspaceRow> dbspaces = new ArrayList<>();

    // ---- onstat_F.unl ----
    public long fgWrites = -1;
    public long lruWrites = -1;

    // ---- onstat_g_ckp.unl ----
    /** 检查点 Total Time 最大值（秒），-1 表示未知 */
    public double checkpointMaxSeconds = -1;
    /** 依据最近检查点 LSN 估算的平均每天使用逻辑日志数量，-1 表示未知 */
    public double avgLogsPerDay = -1;

    // ---- onstat_g_ioq.unl ----
    /** AIO 队列 maxlen 最大值，-1 表示未知 */
    public long ioqMaxLen = -1;

    // ---- tab_io.unl ----
    /** tab_io 原始行（| 分隔，已去掉空行），文件本身已按磁盘读写页数降序 */
    public final List<String[]> tabIoRows = new ArrayList<>();

    // ---- tab_space.unl ----
    public static class TabSpaceRow {
        /** 原始列值（| 分隔拆分） */
        public String[] cols;
        /** 总大小（列8，如 98.11MB）换算的 MB 数值，用于对比，-1 表示解析失败 */
        public double totalMb = -1;
    }
    public final List<TabSpaceRow> tabSpaceRows = new ArrayList<>();

    // ---- tab_lock.unl ----
    /** tab_lock 原始行：dbsname|tabname|lockreqs|lockwaits|deadlocks，按死锁/等待降序 */
    public final List<String[]> tabLockRows = new ArrayList<>();
    public long deadlockTotal = 0;

    // ---- database.unl ----
    /** 数据库行：dbname|owner|created|dbspace|logging_mode */
    public final List<String[]> databaseRows = new ArrayList<>();

    // ---- *_stat.unl（按表聚合后的首行） ----
    public static class StatRow {
        public String dbName = "";
        public String tabName = "";
        public String created = "";
        public String nrows = "";
        public String realRows = "";
        public String lockLevel = "";
        public String ustlowts = "";
        public double nrowsNum = -1;
        public double realRowsNum = -1;
    }
    public final List<StatRow> statRows = new ArrayList<>();

    // ---- 原始文件内容（\n 连接，用于报告“检查记录”直接展示） ----
    public String vmstatContent = "";
    public String osiContent = "";
    public String onstatPFirstLine = "";
    public String onstatPContent = "";
    public String clusterContent = "";
    public String instanceContent = "";
    public String segContent = "";
    /** onstat_l.unl 中 flags 含 C 标记的行及其前后各 10 行 */
    public String llogCFlagContext = "";
    public String arcContent = "";
    public String onstatDContent = "";
    public String onstatFContent = "";
    public String ckpContent = "";
    public String ioqContent = "";
    public String databaseContent = "";
}
