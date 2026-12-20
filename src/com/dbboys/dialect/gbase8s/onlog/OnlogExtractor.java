package com.dbboys.dialect.gbase8s.onlog;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


/**
 * 从 onlog -l -n 输出中提取指定事务内某张表的行记录（16进制），
 * 逻辑移植自 GBaseOnlog2.sh 中的三段 gawk 脚本：
 * 1) 格式化 onlog 输出（拼接每条日志记录的数据行，附加逻辑日志号）
 * 2) 按 BEGIN 地址提取完整事务记录链
 * 3) 按 partnum 和操作类型提取行数据（含 RINSERT/RDELETE/RUPBEF 剩余页拼接）
 */
public class OnlogExtractor {
    private static final Logger log = LogManager.getLogger(OnlogExtractor.class);

    public enum OpType { UPDATE, DELETE, INSERT }

    private static final Pattern HEADER_RE =
            Pattern.compile("^[0-9a-f]+[ \\t]+[0-9]+[ \\t]+[A-Z]+[ \\t]+[0-9a-f]+");
    private static final Pattern DATA_RE =
            Pattern.compile("^[ \\t]+[0-9a-f]{8}");

    /**
     * @param onlogFile  onlog -l -n 的输出文件（不能使用 -t）
     * @param logUniqId  事务 BEGIN 所在逻辑日志唯一号（10进制）
     * @param beginAddr  事务 BEGIN 地址（16进制）
     * @param partnum    表/分片的 partnum（16进制）
     * @param opType     DML 操作类型
     * @return 每行一条记录的16进制字符串列表
     */
    public static List<String> extract(String onlogFile, String logUniqId, String beginAddr,
                                       String partnum, OpType opType, Consumer<String> logger) throws IOException {
        Consumer<String> log = logger != null ? logger : s -> { };
        String addr = beginAddr.toLowerCase();
        String ptn = partnum.toLowerCase();

        List<String> formatted = formatOnlog(onlogFile, addr, logUniqId, log);
        log.accept("格式化日志记录数：" + formatted.size());

        List<String> txLines = extractTransaction(formatted, addr, logUniqId, log);
        log.accept("事务记录数：" + txLines.size());

        List<String> rows = extractRows(txLines, ptn, opType, log);
        log.accept("提取行记录数：" + rows.size());
        return rows;
    }

    /** awk 默认字段分隔：跳过前导空白后按空白切分 */
    private static String[] fields(String line) {
        return line.trim().split("\\s+");
    }

    /** awk 的 == 比较语义：两侧均为数字串时按数值比较，否则按字符串比较 */
    private static boolean awkEquals(String a, String b) {
        try {
            return Long.parseLong(a) == Long.parseLong(b);
        } catch (NumberFormatException e) {
            return a.equals(b);
        }
    }

    /** awk int($x)：取前缀整数部分 */
    private static long awkInt(String s) {
        int i = 0;
        if (i < s.length() && (s.charAt(i) == '+' || s.charAt(i) == '-')) i++;
        int start = i;
        while (i < s.length() && Character.isDigit(s.charAt(i))) i++;
        if (i == start) return 0;
        return Long.parseLong(s.substring(0, i));
    }

    /** gawk substr($0, 0, 44)：实测等价于取前44个字符 */
    private static String substr44(String line) {
        return line.length() > 44 ? line.substring(0, 44) : line;
    }

    /** gawk substr($0, start, len)，1基址，越界截断；不够长度时返回可用部分 */
    private static String substr(String s, int start, int len) {
        int from = Math.min(start - 1, s.length());
        int to = Math.min(from + len, s.length());
        return s.substring(from, to);
    }

    /** gawk gsub("^0*","",s) */
    private static String stripLeadingZeros(String s) {
        return s.replaceFirst("^0+", "");
    }

    /**
     * 阶段1：格式化 onlog 输出。
     * 从指定 BEGIN 记录开始，拼接每条日志记录的数据行，并在记录头末尾附加当前逻辑日志号。
     */
    private static List<String> formatOnlog(String onlogFile, String addr, String logId,
                                            Consumer<String> log) throws IOException {
        List<String> out = new ArrayList<>();
        String currlog = "";
        boolean isdata = false;
        StringBuilder data = new StringBuilder();

        try (BufferedReader reader = new BufferedReader(new FileReader(onlogFile))) {
            String line;
            while ((line = reader.readLine()) != null) {
                // /^addr.*len|^$/{next}
                if (line.isEmpty() || (line.startsWith("addr") && line.contains("len"))) {
                    continue;
                }
                // /^log uniqid:/{currlog=int($3)}（无 next，继续匹配后续规则）
                if (line.startsWith("log uniqid:")) {
                    String[] f = fields(line);
                    if (f.length >= 3) {
                        currlog = String.valueOf(awkInt(f[2]));
                    }
                }
                String[] f = fields(line);
                // $1==ADDR && $3=="BEGIN" && $5==LOGID{isdata=1;...}
                if (f.length >= 5 && awkEquals(f[0], addr) && "BEGIN".equals(f[2]) && awkEquals(f[4], logId)) {
                    isdata = true;
                    if (currlog.isEmpty()) {
                        currlog = f[4];
                    }
                }
                // isdata==1 && 数据行：拼接前44列（去空格）
                if (isdata && DATA_RE.matcher(line).find()) {
                    data.append(substr44(line).replace(" ", ""));
                }
                // isdata==1 && 记录头：先输出上一条记录的数据，再输出记录头+逻辑日志号
                if (isdata && HEADER_RE.matcher(line).find()) {
                    if (data.length() > 0) {
                        out.add(data.toString());
                        data.setLength(0);
                    }
                    out.add(line + " " + currlog);
                }
            }
        }
        // END{print data}
        out.add(data.toString());
        return out;
    }

    /**
     * 阶段2：按 BEGIN 地址提取完整事务，沿 link 字段跟踪记录链，直到 COMMIT。
     * 输入输出均为"记录头行 + 数据行"交替的列表。
     */
    private static List<String> extractTransaction(List<String> formatted, String addr, String logId,
                                                   Consumer<String> log) {
        List<String> out = new ArrayList<>();
        Set<String> tx = new HashSet<>();
        boolean find = false;

        for (int i = 0; i < formatted.size(); i++) {
            String line = formatted.get(i);
            String[] f = fields(line);
            if (f.length < 5) {
                continue;
            }
            if (!find) {
                // $1==ADDR && $3=="BEGIN" && $5==LOGID
                if (awkEquals(f[0], addr) && "BEGIN".equals(f[2]) && awkEquals(f[4], logId)) {
                    find = true;
                    tx.add(f[0] + "_" + f[4]);
                    out.add(line);
                    if (i + 1 < formatted.size()) {
                        out.add(formatted.get(++i));
                    }
                }
                continue;
            }
            if (!HEADER_RE.matcher(line).find()) {
                continue;
            }
            String curraddr = f[0] + "_" + f[f.length - 1];
            long prelog = awkInt(f[f.length - 1]) - awkInt(f[4]);
            String preaddr = f[5] + "_" + prelog;
            String curopt = f[2];
            if (tx.contains(preaddr)) {
                tx.add(curraddr);
                out.add(line);
                if (i + 1 < formatted.size()) {
                    out.add(formatted.get(++i));
                }
                if ("COMMIT".equals(curopt)) {
                    break;
                }
            }
            tx.remove(preaddr);
        }
        return out;
    }

    /**
     * 阶段3：按 partnum 和操作类型提取行记录，处理跨页剩余记录（RINSERT/RDELETE/RUPBEF）的拼接。
     */
    private static List<String> extractRows(List<String> txLines, String ptn, OpType opType,
                                            Consumer<String> log) {
        List<String> rows = new ArrayList<>();
        Map<String, String> dataMap = new HashMap<>();
        boolean insertMode = opType == OpType.INSERT;

        for (int i = 0; i < txLines.size(); i++) {
            String line = txLines.get(i);
            if (!HEADER_RE.matcher(line).find()) {
                continue;
            }
            String[] f = fields(line);
            if (f.length < 9) {
                continue;
            }
            String type = f[2];
            String partnum = f[6];
            String rowid = f[7];
            boolean isHead = insertHead(type, insertMode);
            boolean isRest = insertRest(type, insertMode);
            if ((!isHead && !isRest) || !ptn.equals(partnum)) {
                continue;
            }
            int slotlen = (int) awkInt(f[8]);
            // getline：取该记录的数据行
            if (i + 1 >= txLines.size()) {
                break;
            }
            String hexLine = txLines.get(++i);
            // 是否有剩余页：第08-09字节 & 2，2表示无剩余页
            int flag = Integer.parseInt(substr(hexLine, 17, 2), 16) & 2;

            if (isHead) {
                if (flag == 2) {
                    // 跳过头部64字节（128个16进制字符）
                    rows.add(substr(hexLine, 129, slotlen * 2));
                } else {
                    slotlen -= 4;
                    if (insertMode) {
                        // RINSERT 用本记录 rowid 索引，需多跳8字符
                        dataMap.put(partnum + "_" + rowid, substr(hexLine, 137, slotlen * 2));
                    } else {
                        // RDELETE/RUPBEF 用数据中的下一段 rowid 索引
                        String nextrowid = stripLeadingZeros(substr(hexLine, 129, 8));
                        dataMap.put(partnum + "_" + nextrowid, substr(hexLine, 137, slotlen * 2));
                    }
                }
            } else if (insertMode) {
                // RINSERT：数据0x34-37处为前一段记录的rowid（需字节反转）
                String linkraw = substr(hexLine, 105, 8);
                String linkrowid = stripLeadingZeros(
                        linkraw.substring(6, 8) + linkraw.substring(4, 6)
                                + linkraw.substring(2, 4) + linkraw.substring(0, 2));
                String prev = dataMap.getOrDefault(partnum + "_" + linkrowid, "");
                if (flag == 2) {
                    rows.add(prev + substr(hexLine, 129, slotlen * 2));
                } else {
                    slotlen -= 4;
                    dataMap.put(partnum + "_" + rowid, prev + substr(hexLine, 137, slotlen * 2));
                }
                dataMap.remove(partnum + "_" + linkrowid);
            } else {
                // RDELETE/RUPBEF：数据0x40-43处为下一段记录的rowid，前一段指向本段
                String prev = dataMap.getOrDefault(partnum + "_" + rowid, "");
                if (flag == 2) {
                    rows.add(prev + substr(hexLine, 129, slotlen * 2));
                } else {
                    slotlen -= 4;
                    String nextrowid = stripLeadingZeros(substr(hexLine, 129, 8));
                    dataMap.put(partnum + "_" + nextrowid, prev + substr(hexLine, 137, slotlen * 2));
                }
                dataMap.remove(partnum + "_" + rowid);
            }
        }
        return rows;
    }

    private static boolean insertHead(String type, boolean insertMode) {
        return insertMode ? "HINSERT".equals(type) : ("HDELETE".equals(type) || "HUPBEF".equals(type));
    }

    private static boolean insertRest(String type, boolean insertMode) {
        return insertMode ? "RINSERT".equals(type) : ("RDELETE".equals(type) || "RUPBEF".equals(type));
    }
}
