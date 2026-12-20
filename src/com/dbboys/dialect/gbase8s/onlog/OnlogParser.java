package com.dbboys.dialect.gbase8s.onlog;

import com.dbboys.dialect.gbase8s.onlog.dbtype.LvarcharType;
import com.dbboys.dialect.gbase8s.onlog.dbtype.TextType;
import com.dbboys.dialect.gbase8s.onlog.dbtype.VarcharType;
import com.dbboys.dialect.gbase8s.onlog.func.FileUtils;
import com.dbboys.dialect.gbase8s.onlog.tabprop.DoTabProp;
import com.dbboys.dialect.gbase8s.onlog.tabprop.TabProp;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static com.dbboys.dialect.gbase8s.onlog.func.Func.Nextp;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


/**
 * 逻辑日志解析服务，解析逻辑移植自 GBaseOnlog2（com.gbasedbt.gbaseonlog2.GBaseOnlog），
 * 将原命令行 main() 重构为可复用 API：日志输出改为回调，结果以 {@link Result} 返回。
 */
public class OnlogParser {
    private static final Logger log = LogManager.getLogger(OnlogParser.class);

    public static class Options {
        /** 数据库使用的字符集，主要用于处理中文，可选 UTF-8 或者 GBK */
        public String charset = "UTF-8";
        /** 输出文件的分隔符 */
        public String delimiter = "|";
        /** 表结构文件，使用全路径 */
        public String tabSchemaFile;
        /** 16进制文件（逻辑日志记录内容，chunk内容） */
        public String onlogFile;
        /** 结果集输出文件，文件格式为 UTF-8 */
        public String resultFile;
        /** varchar 是否支持超过 32K 限制标识 */
        public boolean support32k = true;
        /** 输出调试信息 */
        public boolean debug = false;
    }

    public static class Result {
        public int totalRows;
        public int errorRows;
    }

    public static Result parse(Options options, Consumer<String> logger) throws IOException {
        return parse(options, FileUtils.readFileByLines(options.onlogFile), logger);
    }

    /** 直接传入16进制行数据（可以是onlog输出、chunk内容或oncheck输出处理后的行） */
    public static Result parse(Options options, List<String> list, Consumer<String> logger) throws IOException {
        Consumer<String> log = logger != null ? logger : s -> { };
        Result result = new Result();

        try (BufferedWriter buffwrite = new BufferedWriter(new OutputStreamWriter(
                new FileOutputStream(new File(options.resultFile)), StandardCharsets.UTF_8))) {

            // 获取表结构，文件中只需要字段、属性定义、最长行长
            ArrayList<TabProp> tablist = DoTabProp.readTabPropByLines(options.tabSchemaFile, options.support32k);

            result.totalRows = list.size();

            for (int i = 0; i < list.size(); i++) {
                String line = list.get(i);
                StringBuilder temp = new StringBuilder();
                String tmpcol;
                int cur = 0;
                int len;
                int nextp;

                log.accept("开始处理第 " + (i + 1) + " 行========: ");
                if (options.debug) {
                    log.accept("【DEBUG】当前行原始数据：" + line);
                }
                try {
                    // 按照数据类型的定义，属性，解析字段值
                    for (int j = 0; j < tablist.size(); j++) {
                        switch (tablist.get(j).coltype) {
                            case "varchar":
                                len = VarcharType.getLength(line.substring(cur, cur + 4), options.support32k);
                                break;
                            case "lvarchar":
                            case "raw":
                                len = LvarcharType.getLength(line.substring(cur, cur + 6));
                                break;
                            case "text":
                                len = (j < 1) ? 76 : TextType.getLength(tablist.get(j - 1).colmaxlen);
                                break;
                            default:
                                len = DoTabProp.ColLength(tablist.get(j).coltype, tablist.get(j).colprop, tablist.get(j).colmaxlen);
                        }
                        nextp = Nextp(cur, len);
                        log.accept("处理第 " + (i + 1) + " 行，第 " + (j + 1) + " 字段(" + tablist.get(j).colname
                                + ")，字段类型(" + tablist.get(j).coltype + ")字段长度(" + len + ")现有行长(" + tablist.get(j).colmaxlen + ")");
                        if (options.debug) {
                            log.accept("【DEBUG】当前字段原始数据：" + line.substring(cur, nextp));
                        }
                        tmpcol = DoTabProp.Col2String(tablist.get(j).coltype, line.substring(cur, nextp),
                                options.charset, tablist.get(j).colprop, options.support32k);
                        if (options.debug) {
                            log.accept("【DEBUG】当前字段解析结果：" + tmpcol);
                        }
                        temp.append(tmpcol).append(options.delimiter);
                        cur = nextp;
                    }
                    buffwrite.write(temp.toString());
                    buffwrite.newLine();
                } catch (Exception e) {
                    OnlogParser.log.error("Exception caught and handled by fallback (no rethrow)", e);
                    result.errorRows = result.errorRows + 1;
                    log.accept("【ERROR】:处理第 " + (i + 1) + " 行出现错误（" + e + "），跳过该行。");
                }
            }
        }
        return result;
    }
}
