package com.dbboys.dialect.gbase8s;

import com.dbboys.core.DdlRepository;
import com.dbboys.core.DdlRepository.DatabaseDdlParts;
import com.dbboys.core.TemporalDefaultSql;
import com.dbboys.dialect.common.MysqlDdlSupport;

import java.lang.reflect.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.LongConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import com.dbboys.model.ColumnsInfo;
import com.dbboys.model.CheckInfo;
import com.dbboys.model.ColumnsCommInfo;
import com.dbboys.model.ExtTableDfiles;
import com.dbboys.model.ExtTableInfo;
import com.dbboys.model.ForeignKeyInfo;
import com.dbboys.model.FragmentInfo;
import com.dbboys.model.Index;
import com.dbboys.model.MetadataObjectKind;
import com.dbboys.model.PrimaryKeyInfo;
import com.dbboys.model.Procedure;
import com.dbboys.model.Sequence;
import com.dbboys.model.Synonym;
import com.dbboys.model.Table;
import com.dbboys.model.TableConstraint;
import com.dbboys.model.TableWithColumn;
import com.dbboys.model.Trigger;
import com.dbboys.model.View;

import javafx.scene.control.Tab;

import com.dbboys.infra.db.SqlRunner;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.poi.ss.formula.functions.T;

public final class Gbase8sDdlRepository implements DdlRepository {
    private static final int DEFAULT_QUERY_TIMEOUT_SECONDS = 300;
    private static final Logger log = LogManager.getLogger(Gbase8sDdlRepository.class);

    /**
     * 获取当前的数据库
     * @param connection
     * @return
     * @throws SQLException
     */
    private static String getActiveDbname(Connection connection) throws SQLException {
        String sqlstr = "select dbinfo('dbname') as dbname from dual";
        String currdatabase = "sysmaster";
        try (PreparedStatement preparedStatement = connection.prepareStatement(sqlstr);
             ResultSet resultSet = preparedStatement.executeQuery()) {
            while (resultSet.next()){
                currdatabase = resultSet.getString("dbname").trim();
            }
        }
        return currdatabase;
    }

    /**
     * 设置当前数据库名
     * @param connection
     * @param database
     */
    private static void setActiveDbname(Connection connection, String database) throws SQLException {
        String sqlstr = "database " + database;
        try (PreparedStatement preparedStatement = connection.prepareStatement(sqlstr)) {
            preparedStatement.executeUpdate();
        }
    }

    /**
     * 是否需要打印sqlmode？3.5.1之前无此功能。
     * @param version
     * @return
     */
    public static boolean displaySqlMode(int version){
        return (version < 30501)?false:true;
    }

    /**
     * 获取数据库产品号，小版本号，大版本号v8.8/v8.7无实际意义。
     * @param connection
     * @return
     * @throws SQLException
     */
    public static int getDataBaseProductVersionNumber(Connection connection) {
        String sqlstr = "select dbinfo('version_gbase','minor') as version from dual";
        // AEE_3.5.1_3X2_8_25d861
        String pattern = "\\d+\\.\\d+\\.\\d+";
        Pattern r = Pattern.compile(pattern);
        String tmpversion = "TL_3.1.0_1";
        int version = 30100;                    // version 3.2.0

        // version_gbase 在 3.2.x及之后的版本中支持；
        // 3.5.1及之后支持sqlmode写法
        try (PreparedStatement preparedStatement = connection.prepareStatement(sqlstr);
             ResultSet resultSet = preparedStatement.executeQuery()) {
            while (resultSet.next()) {
                tmpversion = trim(resultSet.getString("version"));
            }
        } catch (SQLException e){
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", e);
           // 没有version_gbase, 使用默认的tmpversion
            // 不做任何事
        }
        Matcher m = r.matcher(tmpversion);
        if (m.find()){
            tmpversion = m.group(0);
            String[] tmpsplit = tmpversion.split("\\.");
            version = Integer.parseInt(tmpsplit[0]) * 10000 + Integer.parseInt(tmpsplit[1]) * 100 + Integer.parseInt(tmpsplit[2]);
        }
        return version;
    }

    /**
     * 获取数据库产品号，返回字符串
     * @param connection
     * @return
     */
    public static String getDataBaseProductVersion(Connection connection) {
        String version = "unkown version";
        String sqlstr = "select dbinfo('version_gbase','full') as version from dual";

        try (PreparedStatement preparedStatement = connection.prepareStatement(sqlstr);
             ResultSet resultSet = preparedStatement.executeQuery()) {
            while (resultSet.next()){
                version = trim(resultSet.getString("version"));
            }
        } catch (SQLException e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
              // 版本低于3.2.x
            sqlstr = "select dbinfo('version','full') as version from dual";
            try (PreparedStatement preparedStatement = connection.prepareStatement(sqlstr);
                 ResultSet resultSet = preparedStatement.executeQuery()) {
                while (resultSet.next()){
                    version = trim(resultSet.getString("version"));
                }
            } catch (SQLException e1) {
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", e1);
                // 不做任何事情
            }
        }
        return version;
    }

    /**
     * 删除前后空格
     * @param str
     * @return
     */
    private static String trim(String str){
        if (str == null){
            return null;
        } else {
            return str.trim();
        }
    }

    /**
     * sysdefaultsexpr fragments are fixed-width buffers padded with NUL.
     * Preserve ordinary spaces in expression/generated-column chunks because
     * a boundary can fall inside a string literal.
     */
    static String trimColDefChunk(String value, String colDefType) {
        String withoutNul = rtrimascii0(value);
        if ("E".equalsIgnoreCase(colDefType) || "G".equalsIgnoreCase(colDefType)) {
            return withoutNul;
        }
        return trim(withoutNul);
    }

    /**
     * 去除字符串右侧的'\0'，需要考虑null值
     * @param str
     * @return
     */
    private static String rtrimascii0(String str){
        if(str == null){
            return null;
        }
        int i = str.length();
        while (i > 0 && str.charAt(i-1) == '\0'){        // '\0' 表示ascii 0
            i--;
        }
        return str.substring(0,i);
    }

    static String appendViewTextChunk(String current, String chunk) {
        String cleanChunk = rtrimascii0(chunk);
        if (current == null || current.isEmpty()) {
            return cleanChunk == null ? "" : cleanChunk;
        }
        return cleanChunk == null ? current : current + cleanChunk;
    }

    /**
     * 根据参数判断是否需要加双引号
     * @param str
     * @return
     */
    private static String getName(String str){
        return getName(str,"GBase");
    }

    /**
     * 根据SQL模式、参数判断是否需要加反引号或者双引号
     * @param str
     * @param sqlmode
     * @return
     */
    private static String getName(String str, String sqlmode){
        if ("MySQL".equals(sqlmode)){
            return "`" + str + "`";
        } else {
            String patternDelimIdent = "^[a-z_][a-z0-9_]*$";
            if(Pattern.matches(patternDelimIdent,str)){
                return str;
            } else {
                return "\"" + str + "\"";
            }
        }
    }

    /**
     * 对于多数据类型，可使用此方法
     * 16384 ： Oracle，65536 ： MySQL, 0 : GBase 
     * @param flags
     * @return
     */
    @Deprecated
    private static String getSqlModeFunc(int flags){
        if ((flags % 16384) == 16384){
            return "Oracle";
        } else if ((flags % 65536) == 65536){
            return "MySQL";
        }
        return "GBase";
    }

    /**
     * 分片表的分片信息
     * @param connection
     * @param tablename
     * @return
     * @throws SQLException
     */
    private static ArrayList<FragmentInfo> getTableFragmentInfo(Connection connection, String tablename) throws SQLException {
        String sql = """
                SELECT frag.colno, frag.strategy, frag.evalpos, frag.exprtext, frag.flags, frag.dbspace, frag.partition
                FROM sysfragments frag, systables tab
                WHERE frag.tabid = tab.tabid
                AND tab.tabname = ?
                AND frag.fragtype = 'T'
                ORDER BY frag.evalpos
                """;
        SqlRunner runner = new SqlRunner(connection, DEFAULT_QUERY_TIMEOUT_SECONDS);
        return new ArrayList<>(runner.query(sql, List.of(tablename), resultSet -> {
            FragmentInfo tableFragmentInfo = new FragmentInfo();
            tableFragmentInfo.setFragName(tablename);
            tableFragmentInfo.setColNo(resultSet.getInt("colno"));
            tableFragmentInfo.setStrategy(resultSet.getString("strategy"));
            tableFragmentInfo.setEvalpos(resultSet.getInt("evalpos"));
            tableFragmentInfo.setExprtext(resultSet.getString("exprtext"));
            tableFragmentInfo.setFlags(resultSet.getInt("flags"));
            tableFragmentInfo.setDbspace(resultSet.getString("dbspace"));
            tableFragmentInfo.setPartition(resultSet.getString("partition"));
            return tableFragmentInfo;
        }));
    }

    /**
     * 依据collength返回datetime/interval的类型的后半部分（eg: year to second)
     * @param collength
     * @return
     */
    private static String getDTColTypeName(int collength){
        String coltypeName = null;
        String[] dtname = {"YEAR","","MONTH","","DAY","","HOUR","","MINUTE","","SECOND","FRACTION(1)","FRACTION(2)","FRACTION(3)","FRACTION(4)","FRACTION(5)"};
        int mylength = 0;
        mylength = (collength % 256) / 16;
        coltypeName = " " + dtname[mylength];
        mylength = collength % 16;
        coltypeName = coltypeName + " TO " + dtname[mylength];
        return coltypeName;
    }

    /**
     * 仅日期长度
     * @param coltype
     * @return
     */
    @Deprecated
    private static int getDTLength(String coltype){
        int mylength = 0;
        if     ("YEAR TO DAY".equals(coltype)) { mylength=10; }
        else if("YEAR TO HOUR".equals(coltype)) { mylength=13; }
        else if("YEAR TO MINUTE".equals(coltype)) { mylength=16; }
        else if("YEAR TO SECOND".equals(coltype)) { mylength=19; }
        else if("YEAR TO FRACTION(1)".equals(coltype)) { mylength=21; }
        else if("YEAR TO FRACTION(2)".equals(coltype)) { mylength=22; }
        else if("YEAR TO FRACTION(3)".equals(coltype)) { mylength=23; }
        else if("YEAR TO FRACTION(4)".equals(coltype)) { mylength=24; }
        else if("YEAR TO FRACTION(5)".equals(coltype)) { mylength=25; }
        else if("HOUR TO HOUR".equals(coltype)) { mylength=2; }
        else if("HOUR TO MINUTE".equals(coltype)) { mylength=5; }
        else if("HOUR TO SECOND".equals(coltype)) { mylength=8; }
        else if("HOUR TO FRACTION(1)".equals(coltype)) { mylength=10; }
        else if("HOUR TO FRACTION(2)".equals(coltype)) { mylength=11; }
        else if("HOUR TO FRACTION(3)".equals(coltype)) { mylength=12; }
        else if("HOUR TO FRACTION(4)".equals(coltype)) { mylength=13; }
        else if("HOUR TO FRACTION(5)".equals(coltype)) { mylength=14; }
        return mylength;
    }

    /**
     * 仅日期长度。 从collength的值计算字符显示长度
     * @param collength
     * @return
     */
    private static int getDTLength(int collength){
        int mylength = 2;
        int first = (collength % 256) / 16;
        int last  = collength % 16;
        // 分别对应 yyyy,-,mm,-,dd,' ',hh24,':',mi,':',ss,'.1',2,3,4,5
        int[] len = {4,5,7,8,10,11,13,14,16,17,19,21,22,23,24,25};
        // 当first为0（year）时，长度即为last的长度。
        if (first == 0){
            mylength = len[last];
        } else {
            mylength = len[last] - len[first-1];
        }
        return mylength;
    }

    /**
     * 原计划获取字段长度。
     * @param coltype
     * @param collength
     * @return
     */
    @Deprecated
    private static int getLength(String coltype, int collength){
        return getLength(coltype,collength,30000);
    }

    /**
     * 获取字段长度，按版本区分
     * @param coltype
     * @param collength
     * @param dbver
     * @return
     */
    private static int getLength(String coltype, int collength, int dbver){
        int mycollen = collength;
        switch (coltype) {
            case "TINYINT":
                mycollen = 3;
                break;
            case "SMALLINT":
            case "BOOLEAN":
                mycollen = 5;
                break;
            case "MEDIUMINT":
            	mycollen = 8;
            	break;
            case "INTEGER":
            case "SERIAL":
            case "DATE":
                mycollen = 10;
                break;
            case "INT8":
            case "SERIAL8":
            case "BIGINT":
            case "BIGSERIAL":
            case "BIGINT UNSIGNED":
                mycollen = 19;
                break;
            case "FLOAT":
                mycollen = 17;
                break;
            case "SMALLFLOAT":
                mycollen = 7;
                break;
            case "DECIMAL":
            case "MONEY":
                mycollen = collength / 256;
                break;
            case "TEXT":
            case "BYTE":
            case "BLOB":
            case "CLOB":
                mycollen = 2147483647;
                break;
            case "VARCHAR":
            case "NVARCHAR":
            case "VARCHAR2":
            case "NVARCHAR2":
                // collength = (min_space * 256) + max_size （对于2.0及之前），collength = (min_space * 65536) + max_size（3.0及之后）
                if (dbver > 30000) {
                    if (collength > 0) {
                        mycollen = collength % 65536;
                    } else {
                        mycollen = Long.valueOf((collength + 4294967296L) % 65536).intValue();
                    }
                } else {
                    if (collength > 0) {
                        mycollen = collength % 256;
                    } else {
                        mycollen = (collength + 65536) % 256;
                    }
                }
                break;
            default:
                break;
        }
        // datetime 类型特殊处理
        if(coltype.startsWith("DATETIME") || coltype.startsWith("TIMESTAMP")){ 
            mycollen = getDTLength(collength); 
        } else if (coltype.startsWith("TIMESTAMP")){
            mycollen = 26 ;
        }
        return mycollen;
    }

    /** GBase 8s TEXT/BYTE 是 LOB，系统目录里的 collength 不是用户可见长度。 */
    static void applyColumnTypeInfo(ColumnsInfo column,
                                            String columnType,
                                            int storedLength,
                                            int dbVersion) {
        column.setColType(columnType);
        if (isLargeObjectTypeName(columnType)) {
            column.setColLength(0);
            column.setTypeP(0);
            column.setTypeS(0);
            return;
        }
        column.setColLength(storedLength);
        column.setColTypePS(storedLength, columnType, dbVersion);
    }

    private static boolean isLargeObjectTypeName(String columnType) {
        if (columnType == null || columnType.isBlank()) {
            return false;
        }
        String normalized = columnType.trim().toUpperCase(java.util.Locale.ROOT);
        int parameterStart = normalized.indexOf('(');
        if (parameterStart >= 0) {
            normalized = normalized.substring(0, parameterStart).trim();
        }
        return switch (normalized) {
            case "TEXT", "NTEXT", "LONGTEXT", "CLOB", "CLOB2", "NCLOB", "DBCLOB",
                 "BYTE", "BYTEA", "BLOB", "IMAGE" -> true;
            default -> false;
        };
    }

    /**
     * 返回数据类型名称。除40、41需要使用扩展类型外，其它都可通过coltype,collength计算得到。默认sqlmode为GBase。
     * @param coltype
     * @param collength
     * @param extended_id
     * @param df
     * @param extypename
     * @return
     */
    private static String getColTypeName(int coltype, int collength, int extended_id, int df, String extypename){
        return getColTypeName(coltype, collength, extended_id, df, extypename, "GBase");
    }

    /**
     * 返回数据类型名称。除40、41需要使用扩展类型外，其它都可通过coltype,collength计算得到。
     * @param coltype
     * @param collength
     * @param extended_id
     * @param df
     * @param extypename
     * @param sqlmode
     * @return
     */
    static String getColTypeName(int coltype, int collength, int extended_id, int df, String extypename, String sqlmode){
        String coltypeName = null;
        int mycoltype = coltype % 256;
        switch (mycoltype) {
            case 0:
                coltypeName = "CHAR";               break;
            case 1:
                coltypeName = "SMALLINT";           break;
            case 2:
                coltypeName = "INTEGER";            break;
            case 3:
                coltypeName = "FLOAT";              break;
            case 4: 
                coltypeName = "SMALLFLOAT";         break;
            case 5:
                coltypeName = "DECIMAL";            break;
            case 6:
                coltypeName = "SERIAL";             break;
            case 7:
                coltypeName = "DATE";               break;
            case 8:
                coltypeName = "MONEY";              break;
            case 9:
                coltypeName = "NULL";               break;
            case 10:
                coltypeName = "MySQL".equals(sqlmode)
                        ? getMySQLDateTimeType(collength)
                        : "DATETIME" + getDTColTypeName(collength);
                break;
            case 11:
                coltypeName = "BYTE";               break;
            case 12:
                    coltypeName = "TEXT";
                break;
            case 13:    
                coltypeName = "VARCHAR";            break;
            case 14:
                coltypeName = "INTERVAL" + getDTColTypeName(collength); break;
            case 15:
                coltypeName = "NCHAR";              break;
            case 16:
                coltypeName = "NVARCHAR";           break;
            case 17:
                coltypeName = "INT8";               break;
            case 18:
                coltypeName = "SERIAL8";            break;
            case 19:
                coltypeName = "SET(LVARCHAR)";      break;
            case 20:
                coltypeName = "MULTISET(SENDRECEIVE)"; break;
            case 21:
                coltypeName = "LIST";               break;
            case 22:
                coltypeName = "ROW";                break;
            case 23:
                coltypeName = "COLLECTION";         break;
            case 24:
                coltypeName = "ROWREF";             break;
            case 40:
            case 41:
                coltypeName = getExtendedTypeName(sqlmode, extypename);
                break;
            case 42:
                coltypeName = "REFSERIAL8";         break;
            case 52:
                coltypeName = "BIGINT";             break;
            case 53:
                coltypeName = "BIGSERIAL";          break;
            case 63:
                coltypeName = collength == 65535 ? "TEXT" : "VARCHAR2";           break;
            case 64:
                coltypeName = "NVARCHAR2";          break;
            case 65:
                coltypeName = "MySQL".equals(sqlmode)
                        ? "TIMESTAMP"
                        : "TIMESTAMP WITH TIME ZONE";
                break;
            case 66:
                coltypeName = "BIGINT UNSIGNED";    break;
            case 67:
                coltypeName = "TINYINT";            break;
            case 68:
                coltypeName = "MEDIUMINT";          break;
            case 69:
                coltypeName = "BIT";                break;
            default:
                break;
        }
        return coltypeName;
    }

    private static String getMySQLDateTimeType(int collength) {
        int first = (collength % 256) / 16;
        int last = collength % 16;
        if (first == 0 && last == 0) {
            return "YEAR";
        }
        int fraction = last >= 11 ? last - 10 : 0;
        String precision = fraction > 0 ? "(" + fraction + ")" : "";
        if (first >= 6) {
            return "TIME" + precision;
        }
        return "DATETIME" + precision;
    }

    private static String getExtendedTypeName(String sqlmode, String extype) {
        if (extype == null) {
            return null;
        }
        if (!"MySQL".equals(sqlmode)) {
            return extype.toUpperCase();
        }
        return switch (extype.trim().toLowerCase()) {
            case "binary" -> "BINARY";
            case "varbinary" -> "VARBINARY";
            case "blob" -> "BLOB";
            default -> extype.toUpperCase();
        };
    }
    
    /**
     * 获取注释标识，1为有syscomms表，10为表syscomms表有seqno字段（用于排序）
     * @param connection
     * @return
     * @throws SQLException
     */
    private static int getCommentFlags(Connection connection) throws SQLException {
        int commflags = 0;
        String sqlstr = """
                select sum(comm) as commflags  
                from ( 
                    select 1 as comm from systables t where t.tabname = 'syscomms' 
                    union all 
                    select 10 as comm from syscolumns c,systables t where c.tabid = t.tabid and t.tabname = 'syscomms' and c.colname = 'segno' 
                );
                """;     
        try (PreparedStatement preparedStatement = connection.prepareStatement(sqlstr);
            ResultSet resultSet = preparedStatement.executeQuery()) {
            while (resultSet.next()){
                commflags = resultSet.getInt("commflags");
            }
        }
        return commflags;
    }

    /**
     * 获取表信息
     * @param connection
     * @param tablename
     * @param delimident
     * @return
     * @throws SQLException
     */
    private static Table getTableInfo(Connection connection, String tablename) throws SQLException {
        Table tableInfo = null;
        int commflags = getCommentFlags(connection);
        int dbVersion = 30000; // 默认数据库JDBC版本
        // 考虑syscomments表是否存在，是否存在多行的问题，将tablecomm移出主表查询。
        String sql = """
                select t.tabname,dbinfo('dbname') as tablecatalog, t.owner as tableowner,t.locklevel as locktype, 
                t.fextsize as firstextsize, t.nextsize as nextextsize, t.tabtype as tabletype,
                t.flags as tableflags 
                from systables t 
                where t.tabname = ? 
                """;
        SqlRunner runner = new SqlRunner(connection, DEFAULT_QUERY_TIMEOUT_SECONDS);
        List<Table> tables = runner.query(sql, List.of(tablename), resultSet -> {
            Table rowTableInfo = new Table(trim(resultSet.getString("tabname")));
            rowTableInfo.setTableCatalog(resultSet.getString("tablecatalog"));
            rowTableInfo.setTableOwner(trim(resultSet.getString("tableowner")));
            rowTableInfo.setLockType(trim(resultSet.getString("locktype")));
            rowTableInfo.setFirstExtSize(resultSet.getInt("firstextsize"));
            rowTableInfo.setNextExtSize(resultSet.getInt("nextextsize"));
            rowTableInfo.setTableTypeCode(trim(resultSet.getString("tabletype")));
            rowTableInfo.setFlags(resultSet.getInt("tableflags"));
            rowTableInfo.setTableSqlMode(resultSet.getInt("tableflags"));
            return rowTableInfo;
        });
        if (tables.isEmpty()) {
            String lowerSql = sql.replace("where t.tabname = ?", "where lower(t.tabname) = lower(?)");
            tables = runner.query(lowerSql, List.of(tablename), resultSet -> {
                Table rowTableInfo = new Table(trim(resultSet.getString("tabname")));
                rowTableInfo.setTableCatalog(resultSet.getString("tablecatalog"));
                rowTableInfo.setTableOwner(trim(resultSet.getString("tableowner")));
                rowTableInfo.setLockType(trim(resultSet.getString("locktype")));
                rowTableInfo.setFirstExtSize(resultSet.getInt("firstextsize"));
                rowTableInfo.setNextExtSize(resultSet.getInt("nextextsize"));
                rowTableInfo.setTableTypeCode(trim(resultSet.getString("tabletype")));
                rowTableInfo.setFlags(resultSet.getInt("tableflags"));
                rowTableInfo.setTableSqlMode(resultSet.getInt("tableflags"));
                return rowTableInfo;
            });
        }
        if (! tables.isEmpty()) {
            tableInfo = tables.get(0);
            tablename = tableInfo.getName();
        } else {
            tableInfo = new Table(tablename);
        }
        tableInfo.setName(tablename);

        // comment， comm
        if(commflags == 11){        // 有segno
            sql = """
            select c.comments as tablecomm 
            from syscomms c, systables t 
            where c.tabid = t.tabid and t.tabname = ? 
            order by c.segno asc;
            """;
        } else if(commflags == 1){  // 无segno
            sql = """
            select c.comments as tablecomm 
            from syscomms c, systables t 
            where c.tabid = t.tabid and t.tabname = ?         
            """;
        }

        if (commflags > 0){
            List<String> commStrings = runner.query(sql, List.of(tablename), resultSet-> {
                String commstr = resultSet.getString("tablecomm");
                return commstr;
            });

            if(! commStrings.isEmpty()){
                tableInfo.setTableComm(commStrings.get(0));
                for(int i=1; i<commStrings.size(); i++) {
                    tableInfo.setTableComm(tableInfo.getTableComm() + commStrings.get(i));
                }
                tableInfo.setTableComm(tableInfo.getTableComm().replace("'","''").trim());
            }
        }

        dbVersion=getDataBaseProductVersionNumber(connection);
        tableInfo.setDbVersion(dbVersion);
        return tableInfo;
    }

    //added by L3 20260205，用于返回字段列表
    public static ArrayList<ColumnsInfo> getColInfo(Connection connection,String tabname) throws SQLException {
        ArrayList<ColumnsInfo> arrayList = new ArrayList<ColumnsInfo>();
        Table tableInfo=getTableInfo(connection, tabname);
        arrayList=getColInfo(connection,tableInfo);
        return arrayList;
    }

    /**
     * 获取字段信息
     * @param connection
     * @param tablename
     * @param delimident
     * @throws SQLException
     */
    private static ArrayList<ColumnsInfo> getColInfo(Connection connection, Table tableInfo) throws SQLException {
        // 调用方负责在 gbase 模式下执行；迁移/导出入口会临时切换并恢复原模式。
        return getColInfoInternal(connection, tableInfo);
    }

    private static ArrayList<ColumnsInfo> getColInfoInternal(Connection connection, Table tableInfo) throws SQLException {
        ArrayList<ColumnsInfo> arrayList = new ArrayList<>();
        ArrayList<ColumnsCommInfo> columnsCommInfos = getColCommInfo(connection,tableInfo);
        // 对于default默认值，C=Current，L=Literal value,N=Null,S=Dbservername or Sitename，T=Today, U=User
        // 对于虚拟表，sysdefaultsexpr可能多行定义
        // 是否存在comments多行的问题，将colcomm移出主表查询。
        // 去除隐藏列
        /*  SQL语句中不要以下两行，可以直接依据程序中计算得到（同时解决p,s允许空的问题（不赋值））
         *        ,CASE WHEN mod(sc.coltype,256) in (1,2,52,17,6,18,53,5,8) THEN 10 WHEN mod(sc.coltype,256) in (3,4) THEN 2 ELSE 0 END as typep
         *        ,CASE WHEN mod(sc.coltype,256) in (5,8) THEN MOD(sc.collength,256) ELSE 0 END as types
         *   bitand(sc.colattr,1) = 0 用于去除隐藏列
         */
        String sql = """
                SELECT
                   sc.colno colno
                  ,sc.colname colname
                  ,sc.coltype,sc.collength
                  ,CASE WHEN bitand(sc.coltype,256) = 256 THEN 0 ELSE 1 END as isnullable
                  ,sc.colattr colattr
                  ,CASE WHEN bitand(sc.colattr,768) = 768 THEN 'G' ELSE df.type END as coldeftype
                  ,CASE
                         WHEN bitand(sc.colattr,768) = 768 THEN de.default::VARCHAR(254)
                         WHEN df.type = 'L' THEN get_default_value(sc.coltype, sc.extended_id, sc.collength, df.default::lvarchar(256))::VARCHAR(254)
                         WHEN df.type = 'C' THEN 'current year to second'::VARCHAR(254)
                         WHEN df.type = 'S' THEN 'dbservername'::VARCHAR(254)
                         WHEN df.type = 'U' THEN 'user'::VARCHAR(254)
                         WHEN df.type = 'T' THEN 'today'::VARCHAR(254)
                         WHEN df.type = 'E' THEN de.default::VARCHAR(254)
                         ELSE          NULL::VARCHAR(254)
                   END as coldef
                  ,CASE WHEN mod(sc.coltype,256) in (6,18,53) THEN 1 ELSE 0 END as ISAUTOINCREMENT
                  ,sx.name sxname
                  ,de.seqno exprseqno
                FROM systables t
                LEFT JOIN syscolumns sc ON t.tabid = sc.tabid and bitand(sc.colattr,1) = 0
                LEFT JOIN sysdefaults df ON (t.tabid = df.tabid AND sc.colno = df.colno)
                LEFT JOIN sysdefaultsexpr de ON (t.tabid = de.tabid AND sc.colno = de.colno and de.type='T')
                LEFT JOIN sysxtdtypes sx ON (sx.type in (sc.coltype,mod(sc.coltype,256)) AND sx.extended_id = sc.extended_id)
                WHERE t.tabname = ?
                ORDER BY sc.colno, de.seqno;
                """;
        SqlRunner runner = new SqlRunner(connection, DEFAULT_QUERY_TIMEOUT_SECONDS);
        List<ColumnsInfo> rows = runner.query(sql, List.of(tableInfo.getName()), resultSet -> {
            ColumnsInfo columnsInfo = new ColumnsInfo();
            columnsInfo.setColNo(resultSet.getInt("colno"));
            columnsInfo.setColName(resultSet.getString("colname"));
            String coltypename = getColTypeName(resultSet.getInt("coltype"), 
                                                resultSet.getInt("collength"), 0, 0, 
                                                resultSet.getString("sxname"),
                                                tableInfo.getTableSqlMode()
                                            );
            applyColumnTypeInfo(columnsInfo, coltypename, resultSet.getInt("collength"),
                    tableInfo.getDbVersion());
            columnsInfo.setIsNullable((resultSet.getInt("isnullable") == 1));
            columnsInfo.setIsPK(getIsPkColattr(resultSet.getInt("colattr")));
            String colDefType = resultSet.getString("coldeftype");
            String colDef = trimColDefChunk(
                    resultSet.getString("coldef"), colDefType);
            columnsInfo.setColDefType(colDefType);
            if ("G".equalsIgnoreCase(colDefType)) {
                colDef = normalizeNumericTrailingDot(colDef);
            }
            columnsInfo.setColDef(colDef);
            if ("G".equalsIgnoreCase(colDefType)) {
                columnsInfo.setGenerationExpression(colDef);
                columnsInfo.setGenerationStorage("");
            }
            columnsInfo.setIsAutoincrement((resultSet.getInt("isautoincrement") == 1));
            columnsInfo.setOnUpdateCurrentTimestamp(
                    (resultSet.getInt("colattr") & 65536) == 65536);
            columnsInfo.setColCollate(getMySQLCollate(resultSet.getInt("colattr")));
            return columnsInfo;
        });

        for (ColumnsInfo columnsInfo : rows) {
            int size = arrayList.size();
            if (size > 0 && arrayList.get(size - 1).getColNo() == columnsInfo.getColNo()) {
                ColumnsInfo last = arrayList.get(size - 1);
                columnsInfo.setColName(last.getColName());
                columnsInfo.setColType(last.getColType());
                columnsInfo.setColLength(last.getColLength());
                columnsInfo.setTypeP(last.getTypeP());
                columnsInfo.setTypeS(last.getTypeS());
                columnsInfo.setIsNullable(last.isIsNullable());
                columnsInfo.setIsPK(last.isIsPK());
                columnsInfo.setColDefType(last.getColDefType());
                String mergedDef = last.getRawColDef()
                        + trimColDefChunk(columnsInfo.getRawColDef(), last.getColDefType());
                if ("G".equalsIgnoreCase(last.getColDefType())) {
                    mergedDef = normalizeNumericTrailingDot(mergedDef);
                }
                columnsInfo.setColDef(mergedDef);
                columnsInfo.setGenerationExpression("G".equalsIgnoreCase(last.getColDefType())
                        ? mergedDef : last.getGenerationExpression());
                columnsInfo.setGenerationStorage(last.getGenerationStorage());
                columnsInfo.setIsAutoincrement(last.isIsAutoincrement());
                columnsInfo.setOnUpdateCurrentTimestamp(
                        last.isOnUpdateCurrentTimestamp());
                columnsInfo.setColCollate(last.getColCollate());
                arrayList.set(size - 1, columnsInfo); 
            } else {
                arrayList.add(columnsInfo);
            }
        }
        // 增加注释信息
        if (columnsCommInfos != null) {
            for (ColumnsCommInfo columnsCommInfo : columnsCommInfos) {
                if (arrayList.stream().anyMatch(colInfo -> colInfo.getColName().equals(columnsCommInfo.getColName()))) {
                    arrayList.stream()
                            .filter(colInfo -> colInfo.getColName().equals(columnsCommInfo.getColName()))
                            .findFirst()
                            .ifPresent(colInfo -> colInfo.setColComm(columnsCommInfo.getColComm()));
                }
            }
        }
        return arrayList;
    }

    /**
     * 获取字段的注释信息，基于可能存在注释可能超过nvarchar256的情况，适用于指定单表
     * @param connection
     * @param tableInfo
     * @return
     * @throws SQLException
     */
    private static ArrayList<ColumnsCommInfo> getColCommInfo(Connection connection,Table tableInfo) throws SQLException {
        ArrayList<ColumnsCommInfo> arrayList = new ArrayList<>();
        int commflags = getCommentFlags(connection);
        String sql = "";
        int colno;
        String colname;
        String colcomm;
        if (commflags == 11){           // 有segno的版本
            sql = """
            select c.colname,cc.colno,cc.comments,cc.segno 
            from syscolcomms cc, systables t, syscolumns c 
            where cc.tabid = t.tabid  
            and t.tabid = c.tabid 
            and cc.colno = c.colno  
            and t.tabname = ? 
            order by cc.colno asc, cc.segno asc;
            """;
        } else if (commflags == 1){     // 无segno的版本
            sql = """
            select c.colname,cc.colno,cc.comments 
            from syscolcomms cc, systables t, syscolumns c 
            where cc.tabid = t.tabid  
            and t.tabid = c.tabid 
            and cc.colno = c.colno  
            and t.tabname = ? 
            order by cc.colno asc;        
            """;
        } else if (commflags == 0){            // 无注释
            return null;
        }

        SqlRunner runner = new SqlRunner(connection, DEFAULT_QUERY_TIMEOUT_SECONDS);
        List<ColumnsCommInfo> rows = runner.query(sql, List.of(tableInfo.getName()), resultSet -> {
            ColumnsCommInfo columnsCommInfo = new ColumnsCommInfo();
            columnsCommInfo.setColName(resultSet.getString("colname"));
            columnsCommInfo.setColNo(resultSet.getInt("colno"));
            columnsCommInfo.setColComm(resultSet.getString("comments"));
            return columnsCommInfo;
        });

        if (! rows.isEmpty()){
            colname = rows.get(0).getColName();
            colno = rows.get(0).getColNo();
            colcomm = rows.get(0).getColComm();
            for (int i=1; i<rows.size(); i++){
                if (colno == rows.get(i).getColNo()){
                    colcomm = colcomm + rows.get(i).getColComm();
                } else {
                    colcomm = trim(colcomm.replace("'", "''"));
                    ColumnsCommInfo columnsCommInfo = new ColumnsCommInfo();
                    columnsCommInfo.setTabName(tableInfo.getName());
                    columnsCommInfo.setColName(colname);
                    columnsCommInfo.setColNo(colno);
                    columnsCommInfo.setColComm(colcomm);
                    arrayList.add(columnsCommInfo);
                    colname = rows.get(i).getColName();
                    colno = rows.get(i).getColNo();
                    colcomm = rows.get(i).getColComm();
                }
            }
            colcomm = trim(colcomm.replace("'", "''"));
            ColumnsCommInfo columnsCommInfo = new ColumnsCommInfo();
            columnsCommInfo.setTabName(tableInfo.getName());
            columnsCommInfo.setColName(colname);
            columnsCommInfo.setColNo(colno);
            columnsCommInfo.setColComm(colcomm);
            arrayList.add(columnsCommInfo);
        }
        return arrayList;
    }

    /**
     * 获取数据类型名称，默认数据库版本为30000
     * @param coltype
     * @param collength
     * @return
     */
    private static String getColTypeName(String coltype, int collength){
        return getColTypeName(coltype, collength, 30000);
    }

    /**
     * 有精度和标度的数据类型需要处理
     * @param coltype
     * @param collength
     * @return
     */
    private static String getColTypeName(String coltype, int collength, int dbversion){
        String coltypename = coltype;
        switch (coltype) {
            case "VARCHAR":
            case "NVARCHAR":
            case "VARCHAR2":
            case "NVARCHAR2":
                 // 有最小字段长度，需处理，是否需要考虑32K？
                if (collength/65536 > 0){
                    coltypename = coltypename + "(" + collength + "," + collength/65536 + ")";
                } else {
                    coltypename = coltypename + "(" + collength + ")";
                }
                break;
            case "DECIMAL":
            case "MONEY":
                if (collength%256 == 255){
                    coltypename = coltypename + "(" + collength/256 + ")";
                } else {
                    coltypename = coltypename + "(" + collength/256 + "," + collength%256 + ")";
                }
                break;
            case "LVARCHAR":
            case "CHAR":
            case "NCHAR":
            case "RAW":
                coltypename = coltypename + "(" + collength + ")";
                break;
            case "BIT":
                coltypename = coltypename + "(" + collength/256 + ")";
                break;
            case "BINARY":
            case "VARBINARY":
                coltypename = coltypename + "(" + Math.max(0, collength - 4) + ")";
                break;
            default:
                break;
        }
        return coltypename;
    }

    /**
     * 获取约束信息
     * @param connection
     * @param tablename
     * @return
     * @throws SQLException
     * 更新 2025-06-16，修复check显示不足问题
     */
    private static ArrayList<CheckInfo> getCheck(Connection connection,String tablename) throws SQLException {
        String sql = """
                SELECT con.constrname, chk.seqno as checkseqno, chk.checktext as checktext
                FROM sysconstraints con, syschecks chk, systables t
                WHERE con.constrid = chk.constrid
                AND con.tabid = t.tabid
                AND t.tabname = ?
                AND con.constrtype = 'C'
                AND chk.TYPE = 'T'
                ORDER BY con.constrname, chk.seqno
                """;
        SqlRunner runner = new SqlRunner(connection, DEFAULT_QUERY_TIMEOUT_SECONDS);
        List<CheckInfo> rows = runner.query(sql, List.of(tablename), resultSet -> {
            CheckInfo checkInfo = new CheckInfo();
            checkInfo.setConstrName(resultSet.getString("constrname"));
            checkInfo.setCheckText(normalizeNumericTrailingDot(
                    trim(resultSet.getString("checkText"))));
            return checkInfo;
        });

        ArrayList<CheckInfo> arrayList = new ArrayList<>();
        for (CheckInfo checkInfo : rows) {
            int size = arrayList.size();
            if (size > 0 && arrayList.get(size - 1).getConstrName().equals(checkInfo.getConstrName())) {
                CheckInfo merged = new CheckInfo();
                merged.setConstrName(arrayList.get(size - 1).getConstrName());
                merged.setCheckText(arrayList.get(size - 1).getCheckText() + checkInfo.getCheckText());
                arrayList.set(size - 1, merged);
            } else {
                arrayList.add(checkInfo);
            }
        }
        return arrayList;
    }

    /** GBase emits integer literals as "0." in CHECK/generation expressions; drop only that dot. */
    static String normalizeNumericTrailingDot(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        return text.replaceAll("(?<=\\d)\\.(?=\\s|\\)|,|;|$)", "");
    }

    /**
     * 获取主键索引信息
     * @param connection
     * @param columns
     * @param tablename
     * @param delimident
     * @return
     * @throws SQLException
     */
    private static ArrayList<PrimaryKeyInfo> getPrimaryKey(Connection connection, ArrayList<ColumnsInfo> columns, String tablename, String sqlmode) throws SQLException {
        // 去除虚拟字段产生的约束，增加mysqlmode下K（key）,Q（unique key）的约束类型
        String sql = """
                SELECT con.constrname,con.constrtype,cast(idx.indexkeys as lvarchar) as idxcols
                FROM sysconstraints con, sysindices idx, systables t
                WHERE con.idxname = idx.idxname
                AND con.tabid = t.tabid
                AND t.tabname = ?
                AND con.constrtype in ('P','U','K','Q')
                AND LEFT(con.constrname,1) != ' '
                """;
        SqlRunner runner = new SqlRunner(connection, DEFAULT_QUERY_TIMEOUT_SECONDS);
        return new ArrayList<>(runner.query(sql, List.of(tablename), resultSet -> {
            PrimaryKeyInfo primaryKeyInfo = new PrimaryKeyInfo();
            primaryKeyInfo.setIdxCols(getIdxCols(connection, resultSet.getString("idxcols"), getColNameListByColumnsInfo(columns),sqlmode));
            primaryKeyInfo.setConstrName(resultSet.getString("constrname"));
            primaryKeyInfo.setConstrType(resultSet.getString("constrtype"));
            return primaryKeyInfo;
        }));
    }

    /**
     * Cross-dialect table constraints used by migration: UNIQUE/CHECK only.
     * PRIMARY KEY is transferred separately by the migration engine.
     */
    public static List<TableConstraint> getTableConstraintsForMigration(
            Connection connection, String tablename) throws SQLException {
        Table tableInfo = getTableInfo(connection, tablename);
        String sqlmode = tableInfo.getTableSqlMode();
        ArrayList<ColumnsInfo> columns = getColInfo(connection, tableInfo);
        List<TableConstraint> constraints = new ArrayList<>();
        for (PrimaryKeyInfo key : getPrimaryKey(connection, columns, tablename, sqlmode)) {
            String type = key.getConstrType() == null
                    ? "" : key.getConstrType().trim().toUpperCase(java.util.Locale.ROOT);
            String keyColumns = key.getIdxCols() == null ? "" : key.getIdxCols().trim();
            if (("U".equals(type) || "Q".equals(type)) && !keyColumns.isBlank()) {
                constraints.add(new TableConstraint(
                        key.getConstrName(), List.of(),
                        "UNIQUE (" + keyColumns + ")"));
            }
        }
        for (CheckInfo check : getCheck(connection, tablename)) {
            String text = check.getCheckText() == null ? "" : check.getCheckText().trim();
            if (text.isBlank()) {
                continue;
            }
            String definition = text.regionMatches(true, 0, "CHECK", 0, 5)
                    ? text
                    : "CHECK " + (text.startsWith("(") ? text : "(" + text + ")");
            constraints.add(new TableConstraint(check.getConstrName(), List.of(), definition));
        }
        return constraints;
    }

    /**
     * 从ColumnsInfo中获取字段名称列表
     * @param columns
     * @return
     */
    private static ArrayList<String> getColNameListByColumnsInfo(ArrayList<ColumnsInfo> columns){
        ArrayList<String> colNameList = new ArrayList<>();
        for(int i=0;i<columns.size();i++){
            colNameList.add(columns.get(i).getColName());
        }
        return colNameList;
    }

    /**
     * 表的所有索引列表
     * @param connection
     * @param columns
     * @param tablename
     * @return
     * @throws SQLException
     */
    private static ArrayList<Index> getIndexesInfo(Connection connection, ArrayList<ColumnsInfo> columns, String tablename, String sqlmode) throws SQLException {
        // 去除虚拟字段产生的索引和约束、主键字段索引
        String sql = """
                SELECT idx.idxname, idx.owner as idxowner, idx.idxtype, idx.clustered as idxcluster, idx.indexkeys::lvarchar as idxcols, t.flags
                FROM sysindices idx, systables t
                WHERE idx.tabid = t.tabid
                AND t.tabname = ?
                AND NOT EXISTS (SELECT 1 FROM sysconstraints c WHERE c.idxname = idx.idxname AND LEFT(c.constrname,1) = ' ') 
                AND LEFT(idx.idxname,1) != ' '
                """;
        SqlRunner runner = new SqlRunner(connection, DEFAULT_QUERY_TIMEOUT_SECONDS);
        return new ArrayList<>(runner.query(sql, List.of(tablename), resultSet -> {
            Index indexInfo = new Index(resultSet.getString("idxname"));
            indexInfo.setIndexOwner(trim(resultSet.getString("idxowner")));
            indexInfo.setIndexType(resultSet.getString("idxtype"));
            indexInfo.setIndexCluster(resultSet.getString("idxcluster"));
            indexInfo.setIndexCols(getIdxCols(connection, resultSet.getString("idxcols"), getColNameListByColumnsInfo(columns),sqlmode));
            indexInfo.setTableSqlMode(resultSet.getInt("flags"));
            indexInfo.setTableName(tablename);
            return indexInfo;
        }));
    }

    /**
     * 默认值处理。
     * @param coltype
     * @param coldeftype
     * @param coldef
     * @return
     */
    private static String getDefaults(String coltype, String coldeftype, String coldef,
                                      String sqlmode) {
        String strdef = null;
        if ("C".equals(coldeftype)) {
            strdef = TemporalDefaultSql.map(
                    "DATE".equals(coltype) ? "CURRENT_DATE" : "CURRENT_TIMESTAMP",
                    sqlmode, "GBASE 8S");
        } else if ("T".equals(coldeftype)) {
            strdef = TemporalDefaultSql.map("TODAY", sqlmode, "GBASE 8S");
        } else if ("E".equals(coldeftype)){
            String expr = coldef == null ? null
                    : coldef.replace("\u0000", "").trim();
            String temporalDefault = TemporalDefaultSql.map(
                    expr, sqlmode, "GBASE 8S");
            if (temporalDefault != null) {
                strdef = temporalDefault;
            } else if (Pattern.matches(".+\\(.*\\)", expr == null ? "" : expr)){
                strdef = "(" + expr + ")";
            } else {
                strdef = expr;
            }
        } else if ("L".equals(coldeftype)) {
            // INT..., DEC...,BIG...,SMALL
            switch (coltype) {
                case "SMALLINT":
                case "INTEGER":
                case "INT":
                case "SERIAL": 
                case "SERIAL8":
                case "INT8":
                case "BIGSERIAL":
                case "BIGINT":
                case "NUMBER":
                case "FLOAT":
                case "SMALLFLOAT":
                case "DOUBLE":
                case "MONEY":
                case "DECIMAL":
                case "BIT":
                case "TINYINT":
                case "MEDIUMINT":
                case "BIGINT UNSIGNED":
                case "BOOLEAN":
                case "YEAR":
                    strdef = coldef;
                    break;           
                default:
                    if (coldef != null) {
                        strdef = "\'" + coldef.replace("'", "''") + "\'";
                    } else {
                        strdef = "NULL";
                    }
                    break;
            }
        } else if ("N".equals(coldeftype)){
            strdef = "NULL";
        } else {
            strdef = coldef;
        }
        return strdef;
    }

    /**
     * 获取触发器列表
     * @param connection
     * @param tablename
     * @return
     * @throws SQLException
     */
    private static ArrayList<String> getTriggerList(Connection connection, String tablename) throws SQLException {
        String sql = """
                SELECT trigname
                FROM systriggers tri, systables t
                WHERE tri.tabid = t.tabid
                AND t.tabname = ?;
                """;
        SqlRunner runner = new SqlRunner(connection, DEFAULT_QUERY_TIMEOUT_SECONDS);
        return new ArrayList<>(runner.query(sql, List.of(tablename), resultSet -> resultSet.getString("trigname")));
    }

    /**
     * 获取外部表定义，来源于sysexternal
     * @param connection
     * @param tablename
     * @return
     */
    private static ExtTableInfo getExtTableInfo(Connection connection, String tablename) throws SQLException {
        String sql = """
                SELECT t.tabname as tablename, e.fmttype as formattype, e.codeset as codeset, e.recdelim as recorddelimiter,
                e.flddelim as fielddelimiter, e.datefmt as dateformat, e.moneyfmt as moneyformat, e.maxerrors as maxerrors,
                e.rejectfile as rejectfile, e.flags as flags, e.ndfiles as numdfiles
                FROM systables t, sysexternal e
                WHERE t.tabid = e.tabid
                AND t.tabname = ?
                """;
        SqlRunner runner = new SqlRunner(connection, DEFAULT_QUERY_TIMEOUT_SECONDS);
        ExtTableInfo extTableInfo = runner.queryOne(sql, List.of(tablename), resultSet -> {
            ExtTableInfo row = new ExtTableInfo();
            row.setFormatType(resultSet.getString("formattype"));
            row.setCodeSet(resultSet.getString("codeset"));
            row.setRecordDelimiter(resultSet.getString("recorddelimiter"));
            row.setFieldDelimiter(resultSet.getString("fielddelimiter"));
            row.setDateFormat(resultSet.getString("dateformat"));
            row.setMoneyFormat(resultSet.getString("moneyformat"));
            row.setMaxErrors(resultSet.getInt("maxerrors"));
            row.setRejectFile(resultSet.getString("rejectfile"));
            row.setFlags(resultSet.getInt("flags"));
            row.setNumDfiles(resultSet.getInt("numdfiles"));
            return row;
        });
        if (extTableInfo == null) {
            extTableInfo = new ExtTableInfo();
        }
        extTableInfo.setTableName(tablename);
        return extTableInfo;
    }

    /**
     * 返回外部表数据存储文件（多行）
     * @param connection
     * @param tablename
     * @return
     * @throws SQLException
     */
    private static ArrayList<ExtTableDfiles> getExtTableDfiles(Connection connection, String tablename) throws SQLException {
        String sql = """
                SELECT t.tabname as tablename,e.dfentry as datafile, e.blobdir as blobdir, e.clobdir as clobdir
                FROM systables t, sysextdfiles e
                WHERE t.tabid = e.tabid
                AND t.tabname = ?
                """;
        SqlRunner runner = new SqlRunner(connection, DEFAULT_QUERY_TIMEOUT_SECONDS);
        return new ArrayList<>(runner.query(sql, List.of(tablename), resultSet -> {
            ExtTableDfiles extTableDfiles = new ExtTableDfiles();
            extTableDfiles.setTableName(resultSet.getString("tablename"));
            extTableDfiles.setDataFile(resultSet.getString("datafile"));
            extTableDfiles.setBlobDir(resultSet.getString("blobdir"));
            extTableDfiles.setClobDir(resultSet.getString("clobdir"));
            return extTableDfiles;
        }));
    }

    /**
     * 获取外键信息表（可能多行）
     * @param connection
     * @param tablename
     * @return
     * @throws SQLException
     */
    private static ArrayList<ForeignKeyInfo> getForeignKeyInfo(Connection connection, String tablename) throws SQLException {
        String sql = """
                SELECT fk_c.constrname,fk_t.owner AS fkowner, fk_t.tabid AS fktabid, fk_t.tabname AS fktabname, 
                cast(fk_i.indexkeys as lvarchar) AS fk_keys, fk_c.idxname as fkidxname, pk_t.owner AS pkowner, 
                pk_t.tabid AS pktabid, pk_t.tabname AS pktabname, cast(pk_i.indexkeys as lvarchar) AS pk_keys,
                pk_i.idxname as pkidxname, obj.state, fk_t.flags,
                fk_r.updrule, fk_r.delrule
                FROM sysconstraints fk_c, systables fk_t, sysindices fk_i,sysreferences fk_r,
                     sysconstraints pk_c, systables pk_t, sysindices pk_i,sysobjstate obj
                WHERE fk_c.tabid = fk_t.tabid
                AND fk_c.constrname = obj.name
                AND obj.objtype = 'C'
                AND fk_t.tabname = ?
                AND fk_c.constrtype = 'R'
                AND fk_c.idxname = fk_i.idxname
                AND fk_c.constrid = fk_r.constrid
                AND fk_r.PRIMARY = pk_c.constrid
                AND pk_c.tabid = pk_t.tabid
                AND pk_c.idxname = pk_i.idxname;
                """;
        SqlRunner runner = new SqlRunner(connection, DEFAULT_QUERY_TIMEOUT_SECONDS);
        return new ArrayList<>(runner.query(sql, List.of(tablename), resultSet -> {
            ForeignKeyInfo foreignKeyInfo = new ForeignKeyInfo();
            foreignKeyInfo.setFkName(normalizeForeignKeyName(resultSet.getString("constrname")));
            foreignKeyInfo.setFkOwner(resultSet.getString("fkowner"));
            foreignKeyInfo.setFkTabid(resultSet.getInt("fktabid"));
            foreignKeyInfo.setFkTabname(resultSet.getString("fktabname"));
            foreignKeyInfo.setFkCols(resultSet.getString("fk_keys"));
            foreignKeyInfo.setFkIdxName(resultSet.getString("fkidxname"));
            foreignKeyInfo.setPkOwner(resultSet.getString("pkowner"));
            foreignKeyInfo.setPkTabid(resultSet.getInt("pktabid"));
            foreignKeyInfo.setPkTabname(resultSet.getString("pktabname"));
            foreignKeyInfo.setPkCols(resultSet.getString("pk_keys"));
            foreignKeyInfo.setPkIdxName(resultSet.getString("pkidxname"));
            foreignKeyInfo.setUpdateRule(resultSet.getString("updrule"));
            foreignKeyInfo.setDeleteRule(resultSet.getString("delrule"));
            foreignKeyInfo.setIsdisabled(("D".equals(resultSet.getString("state")))?true:false);
            foreignKeyInfo.setFlags(resultSet.getInt("flags"));
            foreignKeyInfo.setForeignKeySqlMode(resultSet.getInt("flags"));
            return foreignKeyInfo;
        }));
    }

    /** 去掉 GBase 8S 内部对象名前缀，例如 emp_t$$fk_emp_dept → fk_emp_dept。 */
    private static String normalizeForeignKeyName(String name) {
        if (name == null) {
            return null;
        }
        int separator = name.lastIndexOf("$$");
        return separator >= 0 ? name.substring(separator + 2) : name;
    }

    /**
     * Informix/GBase {@code sysreferences} stores referential actions as
     * one-character codes. RESTRICT/NO ACTION are the defaults and are omitted.
     */
    private static void appendForeignKeyRules(StringBuilder ddl, ForeignKeyInfo foreignKey) {
        String deleteRule = foreignKeyRule(foreignKey.getDeleteRule());
        if (deleteRule != null) {
            ddl.append(" ON DELETE ").append(deleteRule);
        }
        String updateRule = foreignKeyRule(foreignKey.getUpdateRule());
        if (updateRule != null) {
            ddl.append(" ON UPDATE ").append(updateRule);
        }
    }

    private static String foreignKeyRule(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        return switch (Character.toUpperCase(code.trim().charAt(0))) {
            case 'C' -> "CASCADE";
            case 'S' -> "SET NULL";
            case 'D' -> "SET DEFAULT";
            default -> null;
        };
    }

    /**
     * 生成ddl语句，能调用printview, printsequenc,printsynonym等可从systables读取的信息。
     * @param connection
     * @param tablename
     * @return
     * @throws SQLException
     * @throws ClassNotFoundException
     */
    @Override
    public String printTable(Connection connection,String tablename) throws Exception {
        return Gbase8sSqlexeRepository.executeInGbaseModeEx(connection,
                () -> printTable(connection, tablename, false, null));
    }

    @Override
    public String printTableWithDependencies(Connection connection, String tablename) throws Exception {
        return printTable(connection, tablename);
    }

    /** 迁移用建表 DDL：不带索引和约束（索引/外键作为独立迁移对象，在全部表数据迁移完成后才创建）。 */
    @Override
    public String printTableForMigration(Connection connection, String tablename) throws Exception {
        return Gbase8sSqlexeRepository.executeInGbaseModeEx(connection,
                () -> printTable(connection, tablename, true, null));
    }

    /** 单表导出 SQL 脚本：前段为不含索引/外键/触发器的建表主体，后段按 索引 → 外键 → 触发器 输出并保留 SQLMODE。 */
    @Override
    public TableDdlParts printTableDdlParts(Connection connection, String tablename) throws Exception {
        return Gbase8sSqlexeRepository.executeInGbaseModeEx(connection, () -> {
            Table tableInfo = getTableInfo(connection, tablename);
            if ("E".equals(tableInfo.getTableTypeCode())) {
                StringBuilder extTriggers = new StringBuilder();
                String extPre = printTable(connection, tablename, false, extTriggers);
                return new TableDdlParts(extPre, extTriggers.toString().stripTrailing());
            }

            String pre = printTable(connection, tablename, true, null);
            String sqlmode = tableInfo.getTableSqlMode();
            String patternConstraint = "^[cur]\\d+_\\d+";
            ArrayList<ColumnsInfo> columns = getColInfo(connection, tableInfo);
            ArrayList<Index> indexes = getIndexesInfo(connection, columns, tablename, sqlmode);
            ArrayList<ForeignKeyInfo> foreignKeys = getForeignKeyInfo(connection, tablename);
            ArrayList<String> triggers = getTriggerList(connection, tablename);

            StringBuilder post = new StringBuilder();
            appendIndexesAndForeignKeysDdl(connection, post, tableInfo, sqlmode, patternConstraint,
                    columns, indexes, foreignKeys);
            for (String triggerName : triggers) {
                post.append("\n").append(printTriggerInternal(connection, triggerName));
            }
            return new TableDdlParts(pre.strip(), post.toString().strip());
        });
    }

    private String printTable(Connection connection, String tablename, boolean skipIndexesAndConstraints,
                              StringBuilder triggerOut) throws Exception {
        String patternConstraint = "^[cur]\\d+_\\d+";              // u=unique,r=reference,c=check
        Table tableInfo = getTableInfo(connection,tablename);
        String sqlmode = tableInfo.getTableSqlMode();
        int dbVersion = getDataBaseProductVersionNumber(connection);
        boolean displaySqlMode = displaySqlMode(dbVersion);
        StringBuilder ddl = new StringBuilder();
        
        // 视图，序列、同义词暂时只打印自己的信息
        if ("V".equalsIgnoreCase(tableInfo.getTableTypeCode())){
            return printView(connection,tablename);
        } else if("Q".equalsIgnoreCase(tableInfo.getTableTypeCode())) {
            return printSequence(connection,tablename);
        } else if("P".equalsIgnoreCase(tableInfo.getTableTypeCode()) || "S".equalsIgnoreCase(tableInfo.getTableTypeCode())) {
            return printSynonym(connection, tablename);
        }

        if(displaySqlMode){
            ddl.append("SET ENVIRONMENT SQLMODE '").append(sqlmode).append("';\n");
        }
        ddl.append("CREATE ");
        // global temporary
        ddl.append(tableInfo.getTableGlobalTemporary());
        // external && raw 
        ddl.append(tableInfo.getTableFlag()).append("TABLE ");
        // OWNER
        if (tableInfo.getTableOwner()==null){
            return "";
        }
        ddl.append(getName(tableInfo.getName(),sqlmode)).append(" (\n");

        // 迁移建表保留 PK/UNIQUE/CHECK；索引、外键、触发器由独立迁移对象在数据后执行。
        ArrayList<CheckInfo> checks = getCheck(connection,tablename);
        ArrayList<ColumnsInfo> columns = getColInfo(connection,tableInfo);
        ArrayList<PrimaryKeyInfo> primaryKeys = getPrimaryKey(connection,columns,tablename,sqlmode);
        ArrayList<Index> indexes = skipIndexesAndConstraints ? new ArrayList<>() : getIndexesInfo(connection,columns,tablename,sqlmode);
        ArrayList<FragmentInfo> tableFragments = getTableFragmentInfo(connection,tablename);
        ArrayList<String> triggers = skipIndexesAndConstraints ? new ArrayList<>() : getTriggerList(connection,tablename);
        ArrayList<ForeignKeyInfo> foreignKeys = skipIndexesAndConstraints ? new ArrayList<>() : getForeignKeyInfo(connection,tablename);

        appendColumnsDefinition(ddl, columns, sqlmode);
        appendCheckConstraints(ddl, checks, sqlmode, patternConstraint);
        appendPrimaryConstraints(ddl, primaryKeys, sqlmode, patternConstraint);
        ddl.append("\n) ");

        // 增加mysql模式下表的comment
        if ("MySQL".equals(sqlmode) && tableInfo.getTableComm() != null){
            ddl.append("COMMENT '").append(tableInfo.getTableComm()).append("' ");
        }

        // E 外部表处理，不考虑maxrows，TODO：没处理外部数据类型对应
        if ("E".equals(tableInfo.getTableTypeCode())){
            appendExternalTableDefinition(connection, ddl, tableInfo);
        } else {        // T 普通表
            appendNormalTableDefinition(
                    connection,
                    ddl,
                    tableInfo,
                    tablename,
                    sqlmode,
                    patternConstraint,
                    columns,
                    indexes,
                    tableFragments,
                    foreignKeys,
                    triggers,
                    triggerOut
            );
        }

        return ddl.toString();
    }

    private static void appendIndexesAndForeignKeysDdl(
            Connection connection, StringBuilder ddl, Table tableInfo, String sqlmode,
            String patternConstraint, ArrayList<ColumnsInfo> columns,
            ArrayList<Index> indexes, ArrayList<ForeignKeyInfo> foreignKeys) throws SQLException {
        for (Index index : indexes) {
            ddl.append("\nCREATE");
            if ("U".equals(index.getIndexType())) {
                ddl.append(" UNIQUE INDEX");
            } else if ("C".equals(index.getIndexCluster())) {
                ddl.append(" CLUSTER INDEX");
            } else {
                ddl.append(" INDEX");
            }
            // 不再打印表owner及索引owner
            ddl.append(" ").append(getName(getIndexNameBySqlMode(index.getName(), sqlmode),sqlmode)).append(" ON ");
            ddl.append(getName(tableInfo.getName(),sqlmode)).append("(").append(index.getIndexCols()).append(")");
            ddl.append(buildFragmentString(getIndexFragmentInfo(connection, index.getName()), false)).append(";");
        }
        ddl.append("\n\n");

        ArrayList<String> fkColumns = getColNameListByColumnsInfo(columns);
        for (ForeignKeyInfo foreignKey : foreignKeys) {
            if ("Oracle".equals(foreignKey.getForeignKeyModeFunc())
                || "MySQL".equals(foreignKey.getForeignKeyModeFunc())){
                ddl.append("SET ENVIRONMENT SQLMODE '").append(sqlmode).append("';\n");
                ddl.append("ALTER TABLE ").append(getName(foreignKey.getFkTabname()));
                ddl.append(" ADD ");
                if (!Pattern.matches(patternConstraint, foreignKey.getFkName())) {
                    ddl.append("CONSTRAINT ").append(getName(foreignKey.getFkName(),sqlmode));
                }
                ddl.append(" FOREIGN KEY(");
            } else {
                if(displaySqlMode(getDataBaseProductVersionNumber(connection))){
                    ddl.append("SET ENVIRONMENT SQLMODE 'GBase';\n");
                }
                ddl.append("ALTER TABLE ").append(getName(foreignKey.getFkTabname(),sqlmode));
                ddl.append(" ADD CONSTRAINT FOREIGN KEY(");
            }
            ddl.append(getIdxCols(foreignKey.getFkCols(), fkColumns,sqlmode)).append(") ");

            ArrayList<String> pkColumns = getColNameListByTablename(connection, foreignKey.getPkTabname());
            ddl.append("REFERENCES ").append(getName(foreignKey.getPkTabname(),sqlmode));
            ddl.append("(").append(getIdxCols(foreignKey.getPkCols(), pkColumns,sqlmode)).append(")");
            appendForeignKeyRules(ddl, foreignKey);

            if ("GBase".equals(foreignKey.getForeignKeyModeFunc())) {
                if (!Pattern.matches(patternConstraint, foreignKey.getFkName())) {
                    ddl.append(" CONSTRAINT ").append(getName(foreignKey.getFkName(),sqlmode));
                }
            }
            ddl.append(";\n");

            // TODO: Oracle模式也是这么写？？
            if (foreignKey.isIsdisabled()){
                ddl.append("SET CONSTRAINTS ").append(getName(foreignKey.getFkName(),sqlmode)).append(" DISABLED;\n");
            }
        }
    }

    /**
     * 按顺序处理各个字段及属性
     * @param ddl
     * @param columns
     */
    private static void appendColumnsDefinition(StringBuilder ddl, ArrayList<ColumnsInfo> columns, String sqlmode) {
        for (int i = 0; i < columns.size(); i++) {
            ColumnsInfo column = columns.get(i);
            ddl.append("  ").append(getName(column.getColName(),sqlmode));
            ddl.append(" ").append(getColTypeName(
                    column.getColType(),
                    column.getColLength()
            ));
            // mysql模式增加collate
            if ("MySQL".equalsIgnoreCase(sqlmode)
                    && !"G".equals(column.getColDefType())){
                if (! "".equals(column.getColCollate())){
                    ddl.append(" collate ").append(column.getColCollate());
                }
            }
            // 修改为先 default, 再not null
            if ("G".equals(column.getColDefType())) {
                ddl.append(" GENERATED ALWAYS AS (")
                        .append(column.getRawColDef() == null ? "NULL" : column.getRawColDef().trim())
                        .append(")");
            } else if (column.getColDefType() != null) {
                ddl.append(" DEFAULT ").append(getDefaults(
                        column.getColType(),
                        column.getColDefType(),
                        column.getRawColDef(),
                        sqlmode
                ));
            }
            // 非空约束
            if (!column.isIsNullable()) {
                ddl.append(" NOT NULL");
            }
            if ("MySQL".equalsIgnoreCase(sqlmode)
                    && column.isOnUpdateCurrentTimestamp()) {
                ddl.append(" ON UPDATE CURRENT_TIMESTAMP");
            }
            // mysql模式下，comment在字段后面
            if ("MySQL".equals(sqlmode)){
                if (column.getColComm() != null){
                    ddl.append(" COMMENT '").append(column.getColComm()).append("'");
                }
            }
            if (i < columns.size() - 1) {
                ddl.append(",\n");
            }
        }
    }

    /**
     * 检查约束
     * @param ddl
     * @param checks
     * @param sqlmode
     * @param patternConstraint
     */
    private static void appendCheckConstraints(StringBuilder ddl, ArrayList<CheckInfo> checks, String sqlmode, String patternConstraint) {
        String tmp_keyName = "";
        for (CheckInfo check : checks) {
            ddl.append(",\n ");
            tmp_keyName = check.getConstrName();
            if ("Oracle".equalsIgnoreCase(sqlmode)){            // Oracle模式
                if (!Pattern.matches(patternConstraint, tmp_keyName)){
                    ddl.append(" CONSTRAINT ").append(getName(tmp_keyName,sqlmode));
                }
                 ddl.append(" CHECK ").append(check.getCheckText());
            } else if ("MySQL".equalsIgnoreCase(sqlmode)){      // MySQL模式
                if (!Pattern.matches(patternConstraint, tmp_keyName)){
                    ddl.append(" CONSTRAINT ").append(getName(getIndexNameBySqlMode(tmp_keyName,sqlmode),sqlmode));
                }
                 ddl.append(" CHECK ").append(check.getCheckText());
            } else {                                            // 默认GBase模式
                ddl.append(" CHECK ").append(check.getCheckText());
                if (!Pattern.matches(patternConstraint, tmp_keyName)) {
                    ddl.append(" CONSTRAINT ").append(getName(tmp_keyName,sqlmode));
                }
            }
        }
    }

    /**
     * 主键约束及唯一约束
     * @param ddl
     * @param primaryKeys
     * @param sqlmode
     * @param patternConstraint
     */
    private static void appendPrimaryConstraints(StringBuilder ddl, ArrayList<PrimaryKeyInfo> primaryKeys, String sqlmode, String patternConstraint) {
        String tmp_keyName = "";
        ArrayList<PrimaryKeyInfo> orderedKeys = new ArrayList<>(primaryKeys);
        orderedKeys.sort(java.util.Comparator.comparingInt(
                Gbase8sDdlRepository::primaryConstraintOrder));
        for (PrimaryKeyInfo primaryKey : orderedKeys) {
            tmp_keyName = primaryKey.getConstrName();
            ddl.append(",\n ");
            if ("Oracle".equalsIgnoreCase(sqlmode)) {       // Oracle模式下的主键约束及唯一索引
                if (!Pattern.matches(patternConstraint,tmp_keyName)){
                    ddl.append(" CONSTRAINT ").append(getName(tmp_keyName,sqlmode));
                }
                if ("P".equals(primaryKey.getConstrType())) {
                    ddl.append(" PRIMARY KEY(");
                } else if ("U".equals(primaryKey.getConstrType())) {
                    ddl.append(" UNIQUE(");
                }
                ddl.append(primaryKey.getIdxCols()).append(")");
            } else if ("MySQL".equalsIgnoreCase(sqlmode)){  // MySQL模式下的主键约束及唯一索引：主键显示为P，唯一索引显示为Q，普通索引显示为K
                if ("P".equals(primaryKey.getConstrType())){
                    ddl.append(" PRIMARY KEY ");
                } else if ("K".equals(primaryKey.getConstrType())){
                    ddl.append(" KEY ");
                } else if ("U".equals(primaryKey.getConstrType())) {
                    ddl.append(" UNIQUE KEY ");
                } else if ("Q".equals(primaryKey.getConstrType())) {
                    ddl.append(" UNIQUE KEY ");
                }
                if (!Pattern.matches(patternConstraint,tmp_keyName)){
                    ddl.append(getName(getIndexNameBySqlMode(tmp_keyName,sqlmode),sqlmode));
                }
                ddl.append(" (").append(primaryKey.getIdxCols()).append(")");      
            } else {
                if ("P".equals(primaryKey.getConstrType())) {
                    ddl.append(" PRIMARY KEY(");
                } else if ("U".equals(primaryKey.getConstrType())) {
                    ddl.append(" UNIQUE(");
                }
                ddl.append(primaryKey.getIdxCols()).append(")");
                if (!Pattern.matches(patternConstraint, tmp_keyName)) {
                    ddl.append(" CONSTRAINT ").append(getName(tmp_keyName,sqlmode));
                }
            }
        }
    }

    /** 表定义中的约束顺序：PRIMARY KEY -> UNIQUE -> 其他索引键 -> CHECK。 */
    private static int primaryConstraintOrder(PrimaryKeyInfo primaryKey) {
        String type = primaryKey == null || primaryKey.getConstrType() == null
                ? "" : primaryKey.getConstrType().trim().toUpperCase(java.util.Locale.ROOT);
        return switch (type) {
            case "P" -> 0;
            case "U", "Q" -> 1;
            case "K" -> 2;
            default -> 3;
        };
    }

    /**
     * 外部表定义
     * @param connection
     * @param ddl
     * @param tableInfo
     * @throws SQLException
     */
    private static void appendExternalTableDefinition(Connection connection, StringBuilder ddl, Table tableInfo) throws SQLException {
        ExtTableInfo extTableInfo = getExtTableInfo(connection, tableInfo.getName());
        ArrayList<ExtTableDfiles> extTableFiles = getExtTableDfiles(connection, tableInfo.getName());
        if (extTableInfo == null) {
            ddl.append(";");
            return;
        }
        ddl.append("\nUSING ( \n  DATAFILES(\n");
        for (int i = 0; i < extTableInfo.getNumDfiles(); i++) {
            ddl.append("    '").append(trim(extTableFiles.get(i).getDataFile()));
            if (extTableFiles.get(i).getBlobDir() != null && !"".equals(trim(extTableFiles.get(i).getBlobDir()))) {
                ddl.append(";BLOBDIR:").append(trim(extTableFiles.get(i).getBlobDir()));
            }
            if (extTableFiles.get(i).getClobDir() != null && !"".equals(trim(extTableFiles.get(i).getClobDir()))) {
                ddl.append(";CLOBDIR:").append(trim(extTableFiles.get(i).getClobDir()));
            }
            if (i == (extTableInfo.getNumDfiles() - 1)) {
                ddl.append("'\n  ),\n");
            } else {
                ddl.append("',\n");
            }
        }

        if ("D".equals(extTableInfo.getFormatType())) {
            ddl.append("  FORMAT 'DELIMITED',\n");
        } else if ("F".equals(extTableInfo.getFormatType())) {
            ddl.append("  FORMAT 'FIXED',\n");
        } else if ("I".equals(extTableInfo.getFormatType())) {
            ddl.append("  FORMAT 'GBASEDBT',\n");
        }
        if (extTableInfo.getFieldDelimiter() != null) {
            ddl.append("  DELIMITER '").append(extTableInfo.getFieldDelimiter()).append("',\n");
        }
        if (extTableInfo.getRecordDelimiter() != null) {
            ddl.append("  RECORDEND '").append(extTableInfo.getRecordDelimiter()).append("',\n");
        }
        if (extTableInfo.getDateFormat() != null) {
            ddl.append("  DBDATE '").append(trim(extTableInfo.getDateFormat())).append("',\n");
        }
        if (extTableInfo.getMoneyFormat() != null) {
            ddl.append("  DBMONEY '").append(trim(extTableInfo.getMoneyFormat())).append("',\n");
        }
        if (extTableInfo.getMaxErrors() != -1) {
            ddl.append("  MAXERRORS ").append(extTableInfo.getMaxErrors()).append(",\n");
        }
        if (extTableInfo.getRejectFile() != null) {
            ddl.append("  REJECTFILE '").append(trim(extTableInfo.getRejectFile())).append("',\n");
        }
        if ((extTableInfo.getFlags() & 4) == 4) {
            ddl.append("  DELUXE,\n");
        } else if ((extTableInfo.getFlags() & 8) == 8) {
            ddl.append("  EXPRESS,\n");
        }
        if ((extTableInfo.getFlags() & 2) == 2) {
            ddl.append("  ESCAPE ON\n);");
        } else {
            ddl.append("  ESCAPE OFF\n);");
        }
    }

    /**
     * 仅用于获取索引名称，mysql模式下索引名称为 表名$$索引名
     * @param indexname
     * @param sqlmode
     * @return
     */
    private static String getIndexNameBySqlMode(String indexname, String sqlmode){
        if ("MySQL".equals(sqlmode)){
            String[] tmpstr = indexname.split("\\$\\$");
            if (tmpstr.length > 1){
                return tmpstr[1];
            } else {
                return tmpstr[0];
            }
        } else {
            return indexname;
        }
    }

    /**
     * 普通表定义
     * @param connection
     * @param ddl
     * @param tableInfo
     * @param tablename
     * @param sqlmode
     * @param patternConstraint
     * @param columns
     * @param indexes
     * @param tableFragments
     * @param foreignKeys
     * @param triggers
     * @throws SQLException
     */
    private static void appendNormalTableDefinition(
            Connection connection,
            StringBuilder ddl,
            Table tableInfo,
            String tablename,
            String sqlmode,
            String patternConstraint,
            ArrayList<ColumnsInfo> columns,
            ArrayList<Index> indexes,
            ArrayList<FragmentInfo> tableFragments,
            ArrayList<ForeignKeyInfo> foreignKeys,
            ArrayList<String> triggers,
            StringBuilder triggerOut
    ) throws SQLException {
        if (!tableFragments.isEmpty()) {
            ddl.append(buildFragmentString(tableFragments));
        }

        if ("".equals(tableInfo.getTableGlobalTemporary())) {
            ddl.append("\n");
        } else {
            ddl.append("\n").append(tableInfo.getTableGlobalTemporaryLevel()).append(" ");
        }
        
        ddl.append(";\n");

        appendIndexesAndForeignKeysDdl(connection, ddl, tableInfo, sqlmode, patternConstraint,
                columns, indexes, foreignKeys);

        if (tableInfo.getTableComm() != null) {
            // mysql创建comment的语法不同
            if ("Oracle".equals(sqlmode) || "GBase".equals(sqlmode) ){
                ddl.append("\nCOMMENT ON TABLE ").append(getName(tablename,sqlmode)).append(" IS '")
                    .append(tableInfo.getTableComm()).append("';");
            }
        }
        for (ColumnsInfo column : columns) {
            if (column.getColComm() != null) {
                if ("Oracle".equals(sqlmode) || "GBase".equals(sqlmode) ){
                    ddl.append("\nCOMMENT ON COLUMN ").append(getName(tablename,sqlmode)).append(".")
                        .append(getName(column.getColName(),sqlmode)).append(" IS '")
                        .append(column.getColComm()).append("';");
                }
            }
        }

        ddl.append("\n");
        StringBuilder triggerTarget = triggerOut != null ? triggerOut : ddl;
        for (String triggerName : triggers) {
            triggerTarget.append("\n").append(new Gbase8sDdlRepository()
                    .printTriggerInternal(connection, triggerName));
        }
    }

    /**
     * 内部函数编号
     */
    private static final HashMap<Integer,String> INNER_FUNC_NAME;
    static {
        INNER_FUNC_NAME = new HashMap<>();
        INNER_FUNC_NAME.put(-1010,"abs");
        INNER_FUNC_NAME.put(-1015,"mod");
        INNER_FUNC_NAME.put(-173,"substr");
        INNER_FUNC_NAME.put(-201,"ascii");
        INNER_FUNC_NAME.put(-205,"to_number");
        INNER_FUNC_NAME.put(-212,"ceil");
        INNER_FUNC_NAME.put(-213,"floor");
        INNER_FUNC_NAME.put(-224,"degrees");
        INNER_FUNC_NAME.put(-225,"radians");
        INNER_FUNC_NAME.put(-227,"instr");
        INNER_FUNC_NAME.put(-231,"reverse");
        INNER_FUNC_NAME.put(-233,"len");
        INNER_FUNC_NAME.put(-234,"substrb");
        INNER_FUNC_NAME.put(-45,"length");
        INNER_FUNC_NAME.put(-46,"octet_length");
        INNER_FUNC_NAME.put(-47,"char_length");
        INNER_FUNC_NAME.put(-48,"upper");
        INNER_FUNC_NAME.put(-49,"lower");
        INNER_FUNC_NAME.put(-50,"initcap");
        INNER_FUNC_NAME.put(-175,"to_char");        // add 2026-07-27
        INNER_FUNC_NAME.put(-294,"to_date");        // add 2026-07-27
    }

    /**
     * 索引分片信息
     * @param connection
     * @param indexname
     * @return
     * @throws SQLException
     */
    private static ArrayList<FragmentInfo> getIndexFragmentInfo(Connection connection, String indexname) throws SQLException {
        String sql = """
                SELECT frag.colno, frag.strategy, frag.evalpos, frag.exprtext, frag.flags, frag.dbspace, frag.partition
                FROM sysfragments frag
                WHERE frag.indexname = ?
                AND frag.fragtype = 'I'
                ORDER BY frag.evalpos
                """;
        SqlRunner runner = new SqlRunner(connection, DEFAULT_QUERY_TIMEOUT_SECONDS);
        return new ArrayList<>(runner.query(sql, List.of(indexname), resultSet -> {
            FragmentInfo indexFragmentInfo = new FragmentInfo();
            indexFragmentInfo.setFragName(indexname);
            indexFragmentInfo.setColNo(resultSet.getInt("colno"));
            indexFragmentInfo.setStrategy(resultSet.getString("strategy"));
            indexFragmentInfo.setEvalpos(resultSet.getInt("evalpos"));
            indexFragmentInfo.setExprtext(resultSet.getString("exprtext"));
            indexFragmentInfo.setFlags(resultSet.getInt("flags"));
            indexFragmentInfo.setDbspace(resultSet.getString("dbspace"));
            indexFragmentInfo.setPartition(resultSet.getString("partition"));
            return indexFragmentInfo;
        }));
    }

    /**
     * 生成分片信息
     * @param arrayList
     * @return
     */
    private static String buildFragmentString(ArrayList<FragmentInfo> arrayList) {
        return buildFragmentString(arrayList, true);
    }

    /**
     * 生成分片信息。
     * {@code includeStorage} 为 false 时（索引页）省略末尾的 {@code IN <dbspace>}。
     */
    private static String buildFragmentString(ArrayList<FragmentInfo> arrayList, boolean includeStorage) {
        StringBuilder ddl = new StringBuilder();
        String fragtype = "";
        String fragcolumn = "";         // for List and range, column
        String fraginterval = "";       // for range, interval
        String fragdbslist = "";        // for range, dbspace list or function name;
        String fragdetech = "";         // for range, detech or discard
        int numfragments = 0;           // for range, num

        if (arrayList.size() == 0) {
            return "";
        }
        /**
         * 分片类型是I,表示按表分片规则
         * 分片类型是R(round robin)和E(expression)时，evalpos从0开始；
         * 分片类型是L(List)时，evalpos有-3，exprtext用于定义list字段
         * 分片类型是N(raNge-iNterval (or rolliNg wiNdow))时，需要考虑的就比较多了：
         *     evalpos如果有-4时，colno表示rolling的分片数量，flags值为16表示detach, 8表示discard
         *     evalpos为-3时,exprtext用于定义range字段。  -- 同list
         *     evalpos为-2时,exprtext用于定义interval时长
         *     evalpos为-1时,flags值为4096时：exprtext表示空间；为36874时：exprtext表示使用的函数名称； colno表示有几个空间或者1个函数。
         * evalpos :
         * -1 = 时间间隔分段的数据库空间列表
         * -2 = 时间间隔值
         * -3 = 分段存储键
         * -4 = 滚动窗口分段
         * 按 LIST 的分段存储也使用值 -3。
         */
        for (int i = 0; i < arrayList.size(); i++) {
            if (i == 0) {
                fragtype = arrayList.get(0).getStrategy();
            }
            if (arrayList.get(i).getEvalpos() == 0) {
                break;
            }
            // rolling 窗口数量，及 rolling detach / discard
            if (arrayList.get(i).getEvalpos() == -4) {
                numfragments = arrayList.get(i).getColNo();
                if (arrayList.get(i).getFlags() == 16) {
                    fragdetech = " DETEAH";
                } else if (arrayList.get(i).getFlags() == 8) {
                    fragdetech = " DISCARD";
                }
                // list or range 字段，可能是函数处理后的
            } else if (arrayList.get(i).getEvalpos() == -3) {
                fragcolumn = arrayList.get(i).getExprtext();
            } else if (arrayList.get(i).getEvalpos() == -2) {
                fraginterval = arrayList.get(i).getExprtext();
            } else if (arrayList.get(i).getEvalpos() == -1) {
                // switch ?
                if (arrayList.get(i).getFlags() == 4096) {
                    fragdbslist = arrayList.get(i).getExprtext();        // dbspaces list
                } else if (arrayList.get(i).getFlags() == 36864) {
                    fragdbslist = arrayList.get(i).getExprtext() + "()"; // function
                }
            }
        }
        if ("I".equals(fragtype)) {                     // in dbspace
            if (includeStorage) {
                ddl.append(" IN ").append(arrayList.get(0).getDbspace());
            }
        } else if ("T".equals(fragtype)){               // 索引使用表的分片表达式

        } else if ("R".equals(fragtype)){
            ddl.append(" \nFRAGMENT BY ROUND ROBIN \n");
            for(int i=0;i<arrayList.size();i++){
                ddl.append("PARTITION ").append(arrayList.get(i).getPartition()).append(" IN ").append(arrayList.get(i).getDbspace());
                if (i<arrayList.size()-1){
                    ddl.append(",\n");
                }
            }
        } else if ("E".equals(fragtype)){
            ddl.append(" \nFRAGMENT BY EXPRESSION \n");
            for(int i=0;i<arrayList.size();i++){
                ddl.append("PARTITION ").append(arrayList.get(i).getPartition()).append(" ").append(arrayList.get(i).getExprtext());
                ddl.append(" IN ").append(arrayList.get(i).getDbspace());
                if (i<arrayList.size()-1){
                    ddl.append(",\n");
                }
            }
        } else if ("L".equals(fragtype)){
            ddl.append(" \nFRAGMENT BY LIST(").append(fragcolumn).append(") \n");
            for(int i=0;i<arrayList.size();i++){
                if (arrayList.get(i).getEvalpos() < 0){
                    continue;
                }
                ddl.append("PARTITION ").append(arrayList.get(i).getPartition()).append(" ").append(arrayList.get(i).getExprtext());
                ddl.append(" IN ").append(arrayList.get(i).getDbspace());
                if (i<arrayList.size()-1){
                    ddl.append(",\n");
                }
            }
        } else if ("N".equals(fragtype)){
            ddl.append(" \nFRAGMENT BY RANGE(").append(fragcolumn).append(") INTERVAL(").append(fraginterval).append(") \n");
            if (numfragments > 0){
                ddl.append("ROLLING (").append(numfragments).append(" FRAGMENTS) ").append(fragdetech).append(" \n");
            }
            ddl.append("STORE IN (").append(fragdbslist).append(") \n");
            for(int i=0;i<arrayList.size();i++){
                if (arrayList.get(i).getEvalpos() < 0){
                    continue;
                }
                ddl.append("PARTITION ").append(arrayList.get(i).getPartition()).append(" ").append(arrayList.get(i).getExprtext());
                ddl.append(" IN ").append(arrayList.get(i).getDbspace());
                if (i<arrayList.size()-1){
                    ddl.append(",\n");
                }
            }
        }
        return ddl.toString();
    }

    /**
     * 索引列表转字段信息
     * @param idxColsString
     * @param arrayList
     * @return
     */
    private static String getIdxCols(Connection connection,String idxColsString,ArrayList<String> colnameList, String sqlmode) throws SQLException {
        // idxColsString: <-234>(1, '2') [1], -3 [1]
        // 索引字段（函数索引字段）以，为分隔符
        // 示例中：<-234>(1, '2', '4') [1] 表示 函数号-234（内置函数），对应的字段是1，-(负值，如有)表示desc排序，'2','4'用于多值参数的函数，[1] 是读取方式（默认该值）；-3表示第三个字段desc排序。
        StringBuffer idxcols = new StringBuffer();
        String funcname = "";
        String funcparam = "";
        String sortby = ",";
        for (String cols : idxColsString.trim().split(",(?![^()]*+\\))")){      // 以逗号分割，但是不包含括号内的逗号的正则表达式
            String tmpstr = cols.trim();
            if (tmpstr.startsWith("<")){            // function index, 以"<"开头表示函数索引
                // 通过函数序号获取函数名
                int funcnum = Integer.valueOf(tmpstr.substring(1,tmpstr.indexOf(">")));
                if (funcnum < 0) {      // 内部函数
                    funcname = INNER_FUNC_NAME.get(funcnum);
                } else {                // 自定义函数
                    String sql = """
                            select procname from sysprocedures where procid = ?
                            """;
                    SqlRunner runner = new SqlRunner(connection, DEFAULT_QUERY_TIMEOUT_SECONDS);
                    String procName = runner.queryOne(sql, List.of(funcnum), resultSet -> resultSet.getString("procname"));
                    if (procName != null) {
                        funcname = procName;
                    }
                }
                if ("MySQL".equalsIgnoreCase(sqlmode)){
                    idxcols.append("(");            // mysql模式下，函数索引需多一层括号
                }
                idxcols.append(getName(funcname,sqlmode)).append("(");
                // 获取字段 及 排序方式 及多参函数参数
                String tmpstr_func = tmpstr.substring(tmpstr.indexOf("(")+1,tmpstr.indexOf(")"));
                int colno = 0;
                if (tmpstr_func.indexOf(",") > 0){  // 多值参数，有其它参数
                    colno = Integer.valueOf(tmpstr_func.substring(0,tmpstr_func.indexOf(",")));
                    funcparam = tmpstr_func.substring(tmpstr_func.indexOf(",")+1).trim();
                } else {                            // 单值
                    colno = Integer.valueOf(tmpstr_func);
                }
                sortby = (colno<0)?" DESC,":",";
                idxcols.append(getName(colnameList.get(Math.abs(colno) - 1),sqlmode));
                if ("".equals(funcparam)){
                    idxcols.append(")");
                } else {
                    idxcols.append(",").append(funcparam).append(")");
                }
                if ("MySQL".equalsIgnoreCase(sqlmode)){
                    idxcols.append(")");            // mysql模式下，函数索引需多一层括号
                }
                idxcols.append(sortby);
            } else {                                // 普通字段 -3 [1]
                int colno = Integer.valueOf(tmpstr.substring(0,tmpstr.indexOf(" ")));
                sortby = (colno<0)?" DESC,":",";
                idxcols.append(getName(colnameList.get(Math.abs(colno) - 1),sqlmode)).append(sortby);
            }
        }
        if (idxcols.length() > 0){
            return idxcols.substring(0,idxcols.length()-1);
        } else {
            return idxcols.toString();
        }     
    }

    /**
     * 返回索引字段信息，不包含函数索引
     * @param idxColsString
     * @param colnameList
     * @return
     */
    private static String getIdxCols(String idxColsString,ArrayList<String> colnameList, String sqlmode) {
        StringBuffer idxcols = new StringBuffer();
        String sortby = ",";
        for (String cols : idxColsString.trim().split(",(?![^()]*+\\))")){
            String tmpstr = cols.trim();
            // 普通字段 -3 [1]
            int colno = Integer.valueOf(tmpstr.substring(0,tmpstr.indexOf(" ")));
            sortby = (colno<0)?" DESC,":",";
            idxcols.append(getName(colnameList.get(Math.abs(colno) - 1),sqlmode)).append(sortby);
        }
        if (idxcols.length() > 0){      // 去除最后的","
            return idxcols.substring(0,idxcols.length()-1);
        } else {
            return idxcols.toString();
        }
    }

    /**
     * 通过表id，索引字段列表， 表及字段对应关系，获取键字段列表。
     * @param connection
     * @param tableId
     * @param keyCols
     * @param tableColumnArrayList
     * @return
     * @throws SQLException
     */
    private static String getKeyCols(Connection connection, int tableId, String keyCols, ArrayList<TableWithColumn> tableColumnArrayList, String sqlmode) throws SQLException {
        // keyCols: <-234>(1, '2') [1], -3 [1]
        StringBuilder keyList = new StringBuilder();
        for (String cols : keyCols.trim().split(",(?![^()]*+\\))")){      // 以逗号分割，但是不包含括号内的逗号的正则表达式            
            String tmpstr = cols.trim();
            if (tmpstr.startsWith("<")){     // function index, 以"<"开头表示函数索引
                int funcid = Integer.valueOf(tmpstr.substring(1,tmpstr.indexOf(">")));
                String funcname = "";
                String funcparam = "";
                if (funcid < 0) {      // 内部函数
                    funcname = INNER_FUNC_NAME.get(funcid);
                } else {                // 自定义函数
                    String sql = """
                            select procname from sysprocedures where procid = ?
                            """;
                    SqlRunner runner = new SqlRunner(connection, DEFAULT_QUERY_TIMEOUT_SECONDS);
                    String procName = runner.queryOne(sql, List.of(funcid), resultSet -> resultSet.getString("procname"));
                    if (procName != null) {
                        funcname = procName;
                    }
                }
                keyList.append(getName(funcname,sqlmode)).append("(");
                // 获取字段 及 排序方式 及多参函数参数
                String tmpstr_func = tmpstr.substring(tmpstr.indexOf("(")+1,tmpstr.indexOf(")"));
                int colno = 0;
                if (tmpstr_func.indexOf(",") > 0){  // 多值参数，有其它参数
                    colno = Integer.valueOf(tmpstr_func.substring(0,tmpstr_func.indexOf(",")));
                    funcparam = tmpstr_func.substring(tmpstr_func.indexOf(",")+1).trim();
                } else {                                // 单值
                    colno = Integer.valueOf(tmpstr_func);
                }
                for (TableWithColumn tableColumn : tableColumnArrayList){
                    if (tableId == tableColumn.getTableId() && Math.abs(colno) == tableColumn.getColumnNo()){
                        keyList.append(getName(tableColumn.getColumnName(),sqlmode));
                        break;
                    }
                }
                if ("".equals(funcparam)){
                    keyList.append(")");
                } else {
                    keyList.append(",").append(funcparam).append(")");
                }
                keyList.append((colno<0)?" DESC,":",");
            } else {                                // 普通字段 -3 [1]               
                int colno = Integer.valueOf(tmpstr.substring(0,tmpstr.indexOf(" ")));
                for (TableWithColumn tableColumn : tableColumnArrayList){
                    if (tableId == tableColumn.getTableId() && Math.abs(colno) == tableColumn.getColumnNo()){
                        keyList.append(getName(tableColumn.getColumnName(),sqlmode));
                        keyList.append((colno<0)?" DESC,":",");
                        break;
                    }
                }
            }
        }
        if (keyList.length() > 0) {
            keyList.deleteCharAt(keyList.length() - 1);
        }
        return keyList.toString();
    }

    /**
     * 获取指定索引所需的信息
     * @param connection
     * @param indexname
     * @return
     * @throws SQLException
     */
    private static Index getIndexInfo(Connection connection, String indexname, ArrayList<String> colnameList) throws SQLException {
        String sql = """
                SELECT i.owner idxowner,i.idxname,t.owner as tabowner, t.tabname,i.idxtype,i.clustered as idxcluster,i.indexkeys::lvarchar as indexkeys, t.flags
                FROM sysindices i,systables t
                WHERE i.idxname = ?
                AND i.tabid = t.tabid
                """;
        SqlRunner runner = new SqlRunner(connection, DEFAULT_QUERY_TIMEOUT_SECONDS);
        Index indexInfo = runner.queryOne(sql, List.of(indexname), resultSet -> {
            Index row = new Index();
            row.setName(resultSet.getString("idxname"));
            row.setIndexOwner(resultSet.getString("idxowner"));
            row.setTableName(resultSet.getString("tabname"));
            row.setTableOwner(resultSet.getString("tabowner"));
            row.setIndexType(resultSet.getString("idxtype"));
            row.setIndexCluster(resultSet.getString("idxcluster"));
            row.setIndexCols(resultSet.getString("indexkeys"));
            row.setTableSqlMode(resultSet.getInt("flags"));
            return row;
        });

        if (indexInfo == null || indexInfo.getName() == null){
            return null;
        }
        indexInfo.setIndexCols(getIdxCols(connection,indexInfo.getIndexCols(),colnameList,indexInfo.getTableSqlMode()));
        return indexInfo;
    }

    /**
     * 通过索引名获取表字段列表
     * @param connection
     * @param indexname
     * @return
     * @throws SQLException
     */
    private static ArrayList<String> getColNameListByIndexname(Connection connection, String indexname) throws SQLException {
        String sql = """
                SELECT col.colname
                FROM syscolumns col, sysindexes idx
                WHERE col.tabid = idx.tabid
                AND idx.idxname = ?
                ORDER BY col.colno
                """;
        SqlRunner runner = new SqlRunner(connection, DEFAULT_QUERY_TIMEOUT_SECONDS);
        return new ArrayList<>(runner.query(sql, List.of(indexname), resultSet -> resultSet.getString("colname")));
    }

    /**
     * 通过表名获取表字段列表
     * @param connection
     * @param tablename
     * @return
     * @throws SQLException
     */
    private static ArrayList<String> getColNameListByTablename(Connection connection, String tablename) throws SQLException {
        String sql = """
                SELECT col.colname
                FROM syscolumns col, systables t
                WHERE col.tabid = t.tabid
                AND t.tabname = ?
                ORDER BY col.colno
                """;
        SqlRunner runner = new SqlRunner(connection, DEFAULT_QUERY_TIMEOUT_SECONDS);
        return new ArrayList<>(runner.query(sql, List.of(tablename), resultSet -> resultSet.getString("colname")));
    }

    /**
     * 打印索引语句
     * @param connection
     * @param indexname
     * @return
     * @throws SQLException
     */
    @Override
    public String printIndex(Connection connection, String indexname) throws Exception {
        return Gbase8sSqlexeRepository.executeInGbaseModeEx(connection,
                () -> printIndexInternal(connection, indexname));
    }

    private String printIndexInternal(Connection connection, String indexname) throws SQLException {
        // 入参是树展示名：MySQL 模式下内部名为 table$$idxname（列表按 $$ 截取显示，见 SQL_INDEXES），先解析回内部名
        indexname = resolveIndexName(connection, indexname);
        ArrayList<String> colNameList = getColNameListByIndexname(connection, indexname);
        Index indexInfo = getIndexInfo(connection, indexname, colNameList);
        if (indexInfo == null || indexInfo.getName() == null){
            return "";
        }
        String sqlmode = indexInfo.getTableSqlMode();
        StringBuilder ddl = new StringBuilder();
        if (displaySqlMode(getDataBaseProductVersionNumber(connection))){
            ddl.append("SET ENVIRONMENT SQLMODE '").append(sqlmode).append("';\n");
        }
        ddl.append("CREATE");
        // 索引类型
        if("U".equals(indexInfo.getIndexType())) {
            ddl.append(" UNIQUE INDEX");
        } else if("C".equals(indexInfo.getIndexCluster())){
            ddl.append(" CLUSTER INDEX");
        } else {
            ddl.append(" INDEX");
        }
        // 索引名称  属主.索引名
        ddl.append(" ").append(getName(getIndexNameBySqlMode(indexInfo.getName(),sqlmode),sqlmode)).append(" ON ");
        // 表名(索引字段（函数索引字段）列表)
        ddl.append(getName(indexInfo.getTableName(),sqlmode)).append("(").append(indexInfo.getIndexCols()).append(")");
        // 索引分片规则或者存储
        ddl.append(buildFragmentString(getIndexFragmentInfo(connection, indexname), false)).append(";");
        return ddl.toString();
    }

    /**
     * 解析索引内部名：树的索引列表按 $$ 截取显示（MySQL 模式内部名为 table$$idxname），
     * 入参可能是展示名；按原名或展示名匹配（原名优先，避免不同表同名索引歧义），查不到原样返回。
     */
    private static String resolveIndexName(Connection connection, String indexname) throws SQLException {
        String sql = """
                SELECT i.idxname FROM sysindices i
                WHERE i.idxname = ?
                   OR case when instr(i.idxname,'$$') > 0 then substr(i.idxname, instr(i.idxname,'$$')+2) else i.idxname end = ?
                ORDER BY CASE WHEN i.idxname = ? THEN 0 ELSE 1 END
                """;
        SqlRunner runner = new SqlRunner(connection, DEFAULT_QUERY_TIMEOUT_SECONDS);
        String rawName = runner.queryOne(sql, List.of(indexname, indexname, indexname),
                resultSet -> resultSet.getString("idxname"));
        return rawName == null ? indexname : rawName;
    }

    /**
     * 获取触发器信息
     * @param connection
     * @param triggername
     * @return
     * @throws SQLException
     */
    private static Trigger getTriggerInfo(Connection connection, String triggername) throws SQLException {
        String sql = """
                SELECT tri.trigname,tri.mode, bdy.data as trigbody, obj.state
                FROM systriggers tri, systrigbody bdy, sysobjstate obj
                WHERE tri.trigid = bdy.trigid
                AND tri.trigname = obj.name
                AND obj.objtype = 'T'
                AND tri.trigname = ?
                AND (   bdy.datakey = CASE WHEN tri.mode = 'O' THEN 'P' ELSE 'A' END 
                     OR bdy.datakey = CASE WHEN tri.mode = 'O' THEN 'P' ELSE 'D' END
                )
                ORDER BY bdy.datakey DESC,bdy.seqno ASC;
                """;
        SqlRunner runner = new SqlRunner(connection, DEFAULT_QUERY_TIMEOUT_SECONDS);
        List<String[]> rows = runner.query(sql, List.of(triggername), rs -> new String[]{
                rs.getString("trigname"),
                rs.getString("mode"),
                rtrimascii0(rs.getString("trigbody")),
                rs.getString("state")
        });
        Trigger triggerInfo = null;
        StringBuilder triggerBody = new StringBuilder();
        for (String[] row : rows) {
            if (triggerInfo == null) {
                triggerInfo = new Trigger(row[0]);
            }
            if (row[2] != null) {
                triggerInfo.setTriggerMode(row[1]);
                triggerInfo.setIsdisabled(("D".equals(row[3]))?true:false);
                triggerBody.append(row[2]);
            }
        }
        if (triggerInfo != null) {
            triggerInfo.setTriggerBody(triggerBody.toString());
        }
        return triggerInfo;
    }

    /**
     * 打印触发器
     * @param connection
     * @param triggername
     * @return
     * @throws SQLException
     */
    @Override
    public String printTrigger(Connection connection, String triggername) throws Exception {
        return Gbase8sSqlexeRepository.executeInGbaseModeEx(connection,
                () -> printTriggerInternal(connection, triggername));
    }

    private String printTriggerInternal(Connection connection, String triggername) throws SQLException {
        Trigger triggerInfo = getTriggerInfo(connection, triggername);
        if (triggerInfo == null || triggerInfo.getName() == null){
            return "";
        }
        int dbVersion = getDataBaseProductVersionNumber(connection);
        boolean displaySqlMode = displaySqlMode(dbVersion);
        return formatTriggerDdl(triggerInfo, displaySqlMode);
    }

    /** Shared formatter for single-trigger DDL and whole-database export. */
    private static String formatTriggerDdl(Trigger triggerInfo, boolean displaySqlMode) {
        String sqlmode = triggerInfo.getTriggerSqlMode();
        StringBuilder ddl = new StringBuilder();
        if(displaySqlMode){
            ddl.append("SET ENVIRONMENT SQLMODE '").append(sqlmode).append("';\n");
        }
        if ("MySQL".equalsIgnoreCase(sqlmode)) {
            ddl.append(MysqlDdlSupport.wrapDelimiterBlock(triggerInfo.getTriggerBody())).append("\n");
        } else {
            ddl.append(triggerInfo.getTriggerBody());
            if ("Oracle".equals(sqlmode)) {
                // Oracle 模式触发器是 PL/SQL 块，需以 / 结束，否则导入解析无法判定语句边界
                ddl.append("\n/\n");
            }
        }
        if (triggerInfo.isIsdisabled()){
            ddl.append("SET TRIGGERS ").append(triggerInfo.getName()).append(" DISABLED;\n");
        }
        return ddl.toString();
    }

    /**
     * 获取序列信息
     * @param connection
     * @param sequencename
     * @param delimident
     * @return
     * @throws SQLException
     */
    private static Sequence getSequenceInfo(Connection connection, String sequencename) throws SQLException {
        String sql = """
                SELECT t.owner AS seqowner,t.tabname AS seqname,seq.start_val AS startval,
                  seq.inc_val AS incval,seq.max_val AS maxval,seq.min_val AS minval,
                  seq.cycle AS iscycle, seq.cache AS cache,seq.order AS isorder, t.flags
                FROM systables t, syssequences seq
                WHERE t.tabid = seq.tabid
                AND t.tabname = ?
                AND t.tabtype = 'Q'
                """;
        SqlRunner runner = new SqlRunner(connection, DEFAULT_QUERY_TIMEOUT_SECONDS);
        return runner.queryOne(sql, List.of(sequencename), rs -> {
            Sequence sequenceInfo = new Sequence(rs.getString("seqname"));
            sequenceInfo.setSeqOwner(rs.getString("seqowner"));
            sequenceInfo.setStartVal(rs.getLong("startval"));
            sequenceInfo.setIncVal(rs.getLong("incval"));
            sequenceInfo.setMaxVal(rs.getLong("maxval"));
            sequenceInfo.setMinVal(rs.getLong("minval"));
            sequenceInfo.setIsCycle(rs.getString("iscycle"));
            sequenceInfo.setCache(rs.getInt("cache"));
            sequenceInfo.setIsOrder(rs.getString("isorder"));
            sequenceInfo.setFlags(rs.getInt("flags"));
            sequenceInfo.setSeqSqlMode(rs.getInt("flags"));
            return sequenceInfo;
        });
    }

    /**
     * 打印序列
     * @param connection
     * @param synonymname
     * @param delimident
     * @return
     * @throws SQLException
     */
    @Override
    public String printSequence(Connection connection, String sequencename) throws Exception {
        return Gbase8sSqlexeRepository.executeInGbaseModeEx(connection,
                () -> printSequenceInternal(connection, sequencename));
    }

    private String printSequenceInternal(Connection connection, String sequencename) throws SQLException {
        Sequence sequenceInfo = getSequenceInfo(connection, sequencename);
        if (sequenceInfo == null || sequenceInfo.getName() == null){
            return "";
        }
        int dbVersion = getDataBaseProductVersionNumber(connection);
        boolean displaySqlMode = displaySqlMode(dbVersion);
        return formatSequenceDdl(sequenceInfo, displaySqlMode);
    }

    /** Shared formatter for single-sequence DDL and whole-database export. */
    private static String formatSequenceDdl(Sequence sequenceInfo, boolean displaySqlMode) {
        String sqlmode = sequenceInfo.getSequenceSqlMode();
        StringBuilder ddl = new StringBuilder();
        if(displaySqlMode){
            ddl.append("SET ENVIRONMENT SQLMODE '").append(sqlmode).append("';\n");
        }
        ddl.append("CREATE SEQUENCE ");
        // owner, 不再增加owner
        // ddl.append("\"").append(sequenceInfo.getSeqOwner().trim()).append("\".");
        // seqname
        ddl.append(getName(sequenceInfo.getName(),sqlmode));
        // start with
        if(sequenceInfo.getStartVal() > 0){
            ddl.append(" START WITH ").append(sequenceInfo.getStartVal());
        }
        // increment by
        ddl.append(" INCREMENT BY ").append(sequenceInfo.getIncVal());
        // maxvalue
        ddl.append(" MAXVALUE ").append(sequenceInfo.getMaxVal());
        // minvalue
        ddl.append(" MINVALUE ").append(sequenceInfo.getMinVal());
        // cycle
        if ("1".equals(sequenceInfo.getIsCycle())){
            ddl.append(" CYCLE");
        }
        // cache
        if (sequenceInfo.getCache() > 0){
            ddl.append(" CACHE ").append(sequenceInfo.getCache());
        } else {
            ddl.append(" NOCACHE");
        }
        // order
        if ("1".equals(sequenceInfo.getIsOrder())){
            ddl.append(" ORDER");
        } else {
            ddl.append(" NOORDER");
        }
        return ddl.append(";").toString();
    }

    /**
     * 获取同义词信息
     * @param connection
     * @param synonymname
     * @param delimident
     * @return
     * @throws SQLException
     */
    private static Synonym getSynonymInfo(Connection connection, String synonymname) throws SQLException {
        String sql = """
                select t1.tabtype AS syntype,t1.owner AS synowner,t1.tabname AS synname,
                    s.servername AS rservername,s.dbname AS rdbname,s.owner AS rowner,s.tabname AS rtabname,
                    syn.owner AS lowner,syn.tabname AS ltabname, t1.flags
                from syssyntable s
                LEFT JOIN systables syn ON s.btabid = syn.tabid, systables t1
                WHERE s.tabid = t1.tabid
                AND t1.tabname = ?
                """;
        SqlRunner runner = new SqlRunner(connection, DEFAULT_QUERY_TIMEOUT_SECONDS);
        return runner.queryOne(sql, List.of(synonymname), rs -> {
            Synonym synonymInfo = new Synonym(rs.getString("synname"));
            synonymInfo.setSynType(rs.getString("syntype"));
            synonymInfo.setSynOwner(rs.getString("synowner"));
            synonymInfo.setRServerName(rs.getString("rservername"));
            synonymInfo.setRDbName(rs.getString("rdbname"));
            synonymInfo.setROwner(rs.getString("rowner"));
            synonymInfo.setRTabName(rs.getString("rtabname"));
            synonymInfo.setLOwner(rs.getString("lowner"));
            synonymInfo.setLTabName(rs.getString("ltabname"));
            synonymInfo.setFlags(rs.getInt("flags"));
            synonymInfo.setSynonymSqlMode(rs.getInt("flags"));
            return synonymInfo;
        });
    }

    /**
     * 打印同义词
     * @param connection
     * @param synonymname
     * @param delimident
     * @return
     * @throws SQLException
     */
    @Override
    public String printSynonym(Connection connection, String synonymname) throws Exception {
        return Gbase8sSqlexeRepository.executeInGbaseModeEx(connection,
                () -> printSynonymInternal(connection, synonymname));
    }

    private String printSynonymInternal(Connection connection, String synonymname) throws SQLException {
        Synonym synonymInfo = getSynonymInfo(connection, synonymname);
        if (synonymInfo == null || synonymInfo.getName() == null){
            return "";
        }
        int dbVersion = getDataBaseProductVersionNumber(connection);
        boolean displaySqlMode = displaySqlMode(dbVersion);
        return formatSynonymDdl(synonymInfo, displaySqlMode);
    }

    /** Shared formatter for single-synonym DDL and whole-database export. */
    private static String formatSynonymDdl(Synonym synonymInfo, boolean displaySqlMode) {
        String sqlmode = synonymInfo.getSynonymSqlMode();
        StringBuilder ddl = new StringBuilder();
        if(displaySqlMode){
            ddl.append("SET ENVIRONMENT SQLMODE '").append(sqlmode).append("';\n");
        }
        ddl.append("CREATE ");
        // private or public
        if ("P".equals(synonymInfo.getSynType())){   // S = Public synonym, P = Private synonym
            ddl.append("PRIVATE ");
        }
        // owner 不再打印
        // ddl.append("SYNONYM \"").append(synonymInfo.getSynOwner().trim()).append("\".");
        // name
        ddl.append("SYNONYM ").append(getName(synonymInfo.getName(),sqlmode)).append(" FOR ");
        // 同义词指向remote
        if (synonymInfo.getRTabName() != null){      // 同义远程表
            // remote dbname
            ddl.append(synonymInfo.getRDbName().trim());
            // remote servername, can other db
            if (synonymInfo.getRServerName() != null && ! "".equals(synonymInfo.getRServerName())){
                ddl.append("@").append(synonymInfo.getRServerName().trim());
            }
            // remote table owner
            // ddl.append(":\"").append(synonymInfo.getROwner().trim()).append("\".");
            if ("Oracle".equals(sqlmode)){
                ddl.append(".");
            } else {
                ddl.append(":");
            }
            // remote table name
            ddl.append(getName(synonymInfo.getRTabName(),sqlmode));
            // 同义词指向本库
        } else {
            // owner 不再打印
            // ddl.append("\"").append(synonymInfo.getLOwner().trim()).append("\".");
            // table name
            ddl.append(getName(synonymInfo.getLTabName(),sqlmode));
        }
        return ddl.append(";").toString();
    }

    /**
     * 获取视图定义信息
     * @param connection
     * @param viewname
     * @param delimident
     * @return
     * @throws SQLException
     */
    private static View getViewInfo(Connection connection, String viewname) throws SQLException {
        String sql = """
                select v.viewtext as viewtext, t.flags
                from systables t,sysviews v
                where t.tabid = v.tabid
                and t.tabtype = 'V'
                and t.tabname = ?
                order by v.seqno
                """;
        SqlRunner runner = new SqlRunner(connection, DEFAULT_QUERY_TIMEOUT_SECONDS);
        List<String[]> rows = runner.query(sql, List.of(viewname), rs -> new String[]{
                rs.getString("viewtext"),
                String.valueOf(rs.getInt("flags"))
        });
        String viewBody = null;
        int flags = 0;
        for (String[] row : rows) {
            viewBody = appendViewTextChunk(viewBody, row[0]);
            flags = Integer.parseInt(row[1]);
        }
        if (viewBody == null || viewBody.isBlank()){
            return null;
        }
        View viewInfo = new View(viewname);
        viewInfo.setViewBody(trim(viewBody));
        viewInfo.setFlags(flags);
        viewInfo.setViewSqlMode(flags);
        return viewInfo;
    }

    /**
     * 打印视图定义
     * @param connection
     * @param viewname
     * @param delimident
     * @return
     * @throws SQLException
     */
    @Override
    public String printView(Connection connection, String viewname) throws Exception {
        return Gbase8sSqlexeRepository.executeInGbaseModeEx(connection,
                () -> printViewInternal(connection, viewname));
    }

    private String printViewInternal(Connection connection, String viewname) throws SQLException {
        View viewInfo = getViewInfo(connection, viewname);
        if (viewInfo == null || viewInfo.getName() == null){
            return "";
        }
        int dbVersion = getDataBaseProductVersionNumber(connection);
        boolean displaySqlMode = displaySqlMode(dbVersion);
        return formatViewDdl(viewInfo, displaySqlMode);
    }

    /** Shared formatter for single-view DDL and whole-database export. */
    private static String formatViewDdl(View viewInfo, boolean displaySqlMode) {
        String sqlmode = viewInfo.getViewSqlMode();
        StringBuilder ddl = new StringBuilder();
        if(displaySqlMode){
            ddl.append("SET ENVIRONMENT SQLMODE '").append(sqlmode).append("';\n");
        }
        ddl.append(viewInfo.getViewBody());
        return ddl.toString();
    }

    /**
     * 获取存储过程、函数信息定义，可能存在多个
     * @param connection
     * @param procname
     * @param delimident
     * @return
     * @throws SQLException
     */
    private static ArrayList<Procedure> getProcInfo(Connection connection, String procdefine) throws SQLException {
        ArrayList<Procedure> procedureArrayList = new ArrayList<>();
        String sql;
        StringBuilder procBody = new StringBuilder();
        String[] tmpProc = null;
        String procname = null;
        int numargs = 0;
        String paramtypes = "";
        int exists = 0;
        int procFlags = 0;
        int procId = 0;
        SqlRunner runner = new SqlRunner(connection, DEFAULT_QUERY_TIMEOUT_SECONDS);

        // procdefine: func1(integer,integer)
        tmpProc = procdefine.split("\\(");
        procname = tmpProc[0].trim();
        if (tmpProc.length == 1){
            paramtypes = "";
        } else {
            tmpProc = tmpProc[1].toLowerCase().split("\\)");
            tmpProc = tmpProc[0].split(",");
            numargs = tmpProc.length;
            for(String str : tmpProc){
                paramtypes = paramtypes + "," + str.trim();
            }
            paramtypes = paramtypes.substring(1);
        }
        sql = """
            select count(*) as isexists from sysprocedures where procname = ?
            """;
        Integer existsValue = runner.queryOne(sql, List.of(procname), rs -> rs.getInt(1));
        exists = existsValue == null ? 0 : existsValue;
        if (exists == 0){                 // 不存在
            return null;
        } else if (exists == 1 || (exists > 1 && numargs == 0)){  // 没有同名函数 或 同名函数但没输入参数时
            sql = """
                select p.procname,b.seqno,b.data procbody,p.procflags,p.procid 
                from sysprocedures p, sysprocbody b 
                where p.procid = b.procid 
                and p.procname = ? 
                and p.mode in ('O','o') 
                and b.datakey = 'T' 
                order by p.procid ASC, b.seqno ASC;
                """;
            List<String[]> rows = runner.query(sql, List.of(procname), rs -> new String[]{
                    rtrimascii0(rs.getString("procbody")),
                    String.valueOf(rs.getInt("procflags")),
                    String.valueOf(rs.getInt("procid"))                   
            });
            for (String[] row : rows) {
                if (procId > 0 && procId != Integer.parseInt(row[2])){
                    Procedure procedureInfo = new Procedure(procname);
                    procedureInfo.setProcBody(procBody.toString().trim());
                    procedureInfo.setProcFlags(procFlags);
                    procedureInfo.setProcId(procId);
                    procedureInfo.setProcSqlMode(procFlags);
                    procedureArrayList.add(procedureInfo);
                    procBody.setLength(0);
                    if (row[0] != null) {
                        procBody.append(row[0]);
                    }
                    procFlags = Integer.parseInt(row[1]);
                    procId = Integer.parseInt(row[2]);
                } else {
                    if (row[0] != null) {
                        procBody.append(row[0]);
                    }
                    procFlags = Integer.parseInt(row[1]);
                    procId = Integer.parseInt(row[2]);
                }                
            }
            if (procId > 0){
                Procedure procedureInfo = new Procedure(procname);
                procedureInfo.setProcBody(procBody.toString().trim());
                procedureInfo.setProcFlags(procFlags);
                procedureInfo.setProcId(procId);
                procedureInfo.setProcSqlMode(procFlags);
                procedureArrayList.add(procedureInfo);
            }

        } else if (exists > 1 && numargs > 0){  // 指明了函数参数               
            sql = """
                select p.procname,b.seqno,b.data procbody,p.procflags,p.procid
                from sysprocedures p, sysprocbody b
                where p.procid = b.procid
                and p.procname = ?
                and p.mode in ('O','o') 
                and p.numargs =  ?
                and rtn_param_out(paramtypes) = ?
                and b.datakey = 'T'
                order by b.seqno
                """;
            List<String[]> rows = runner.query(sql, List.of(procname, numargs, paramtypes), rs -> new String[]{
                rtrimascii0(rs.getString("procbody")),
                String.valueOf(rs.getInt("procflags")),
                String.valueOf(rs.getInt("procid"))
            });
            for (String[] row : rows) {
                if (row[0] != null) {
                    procBody.append(row[0]);
                }
                procFlags = Integer.parseInt(row[1]);
                procId = Integer.parseInt(row[2]);
                Procedure procedureInfo = new Procedure(procname);
                procedureInfo.setProcBody(procBody.toString().trim());
                procedureInfo.setProcFlags(procFlags);
                procedureInfo.setProcId(procId);
                procedureInfo.setProcSqlMode(procFlags);
                procedureArrayList.add(procedureInfo);
            }               
        }
        return procedureArrayList;
    }

    /**
     * 打印存储过程信息
     * @param connection
     * @param procdefine
     * @param delimident
     * @return
     * @throws SQLException
     */
    @Override
    public String printFunction(Connection connection, String objectName) throws Exception {
        return printProcedure(connection, objectName);
    }

    @Override
    public String printProcedure(Connection connection, String procdefine) throws Exception {
        return Gbase8sSqlexeRepository.executeInGbaseModeEx(connection,
                () -> printProcedureInternal(connection, procdefine));
    }

    private String printProcedureInternal(Connection connection, String procdefine) throws SQLException {
        ArrayList<Procedure> procedureArrayList = getProcInfo(connection, procdefine);
        int dbVersion = getDataBaseProductVersionNumber(connection);
        boolean displaySqlMode = displaySqlMode(dbVersion);
        StringBuilder ddl = new StringBuilder();
        if (procedureArrayList == null || procedureArrayList.size() == 0){
            return null;
        }
        for(Procedure procedure : procedureArrayList){
            ddl.append(formatProcedureDdl(procedure, displaySqlMode));
        }
        return ddl.toString();
    }

    /** Shared formatter for single-object DDL and whole-database export. */
    private static String formatProcedureDdl(Procedure procedure,
                                             boolean displaySqlMode) {
        StringBuilder ddl = new StringBuilder();
        String sqlmode = procedure.getProcSqlMode();
        if (displaySqlMode) {
            ddl.append("SET ENVIRONMENT SQLMODE '").append(sqlmode).append("';\n");
        }
        if ("MySQL".equalsIgnoreCase(sqlmode)) {
            ddl.append(MysqlDdlSupport.wrapDelimiterBlock(procedure.getProcBody()));
        } else {
            ddl.append(procedure.getProcBody());
        }
        if ("Oracle".equalsIgnoreCase(sqlmode)) {
            ddl.append("\n/");
        }
        return ddl.append("\n\n").toString();
    }

    /**
     * 打印整个库的结构：表 → 视图 → 序列 → 同义词 → 函数 → 存储过程 → 包，随后是 索引 → 外键 → 触发器
     * @param connection
     * @param databasename
     * @return
     * @throws SQLException
     */
    @Override
    public String printDatabase(Connection connection,String databasename) throws SQLException {
        return printDatabase(connection, databasename, null);
    }

    @Override
    public long countDatabaseExportItems(Connection connection, String databasename) throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(connection,
                () -> countDatabaseExportItemsInternal(connection, databasename));
    }

    private static final List<MetadataObjectKind> EXPORT_OBJECT_KINDS = List.of(
            MetadataObjectKind.FUNCTION, MetadataObjectKind.PROCEDURE, MetadataObjectKind.TABLE,
            MetadataObjectKind.SYNONYM, MetadataObjectKind.SEQUENCE, MetadataObjectKind.VIEW,
            MetadataObjectKind.INDEX, MetadataObjectKind.FOREIGN_KEY, MetadataObjectKind.TRIGGER,
            MetadataObjectKind.PACKAGE, MetadataObjectKind.TYPE);

    private long countDatabaseExportItemsInternal(Connection connection, String databasename) throws SQLException {
        String preDatabase = getActiveDbname(connection);
        boolean switchedDatabase = !databasename.equals(preDatabase);
        Throwable pending = null;
        try {
            if (switchedDatabase) {
                setActiveDbname(connection, databasename);
            }
            // 复用元数据树的轻量对象引用列表统计总数，替代原来十余个独立 COUNT 查询
            Gbase8sMetadataRepository metadataRepository = new Gbase8sMetadataRepository();
            long total = 0;
            for (MetadataObjectKind kind : EXPORT_OBJECT_KINDS) {
                total += metadataRepository.getObjectReferences(connection, databasename, kind).size();
            }
            log.info("Database export object count for {}: {}", databasename, total);
            return total;
        } catch (SQLException e) {
            pending = e;
            throw e;
        } catch (RuntimeException e) {
            pending = e;
            throw e;
        } catch (Error e) {
            pending = e;
            throw e;
        } finally {
            if (switchedDatabase) {
                try {
                    setActiveDbname(connection, preDatabase);
                } catch (SQLException restoreException) {
                    log.error("Exception caught and handled by fallback (no rethrow)", restoreException);
                    if (pending != null) {
                        pending.addSuppressed(restoreException);
                    } else {
                        throw restoreException;
                    }
                }
            }
        }
    }

    /**
     * 输出printDatabase的头部信息
     * @param databasename
     * @param productversion
     * @return
     */
    private String printDBAll_00_Header(String databasename,String productversion){
        StringBuilder ddl = new StringBuilder();
        SimpleDateFormat formatter = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
        String datestr = formatter.format(new Date(System.currentTimeMillis()));
        ddl.append("-- ### product version : ").append(productversion).append("\n");
        ddl.append("-- ### export database : ").append(databasename).append("\n");
        ddl.append("-- ### export datetime : ").append(datestr).append("\n\n");
        return ddl.toString();
    }

    /**
     * 输出printDatabase的函数（isproc='f'）或存储过程（isproc='t'）分节。
     * 包（mode='O' and retsize=0，与元数据包列表同口径）由 printDBAll_90_Package 输出，此处排除。
     * @param connection
     * @param isproc 'f' 函数 / 't' 存储过程
     * @param displaysqlmode
     * @return
     */
    private String printDBAll_10_Routines(Connection connection, String isproc, boolean displaysqlmode,long[] completed,LongConsumer progressCallback) throws SQLException {
        String section = "f".equals(isproc) ? DdlRepository.SECTION_FUNCTION : DdlRepository.SECTION_PROCEDURE;
        StringBuilder ddl = new StringBuilder();
        String sqlstr = """
                select p.procname,p.procid,p.procflags,b.seqno,b.data as procbody
                from sysprocedures p, sysprocbody b
                where p.procid = b.procid
                and p.mode in ('O')
                and b.datakey = 'T'
                and p.isproc = '%s'
                and not exists (select 1 from sysprocedures pk
                                where pk.mode = 'O' and pk.retsize = 0 and pk.procname = p.procname)
                order by p.procid asc,b.seqno asc
                """.formatted(isproc);
        ArrayList<Procedure> procedureInfoArrayList = new ArrayList<>();
        String procname = null;
        int procflags = 0;
        String procbody = null;
        try (PreparedStatement preparedStatement = connection.prepareStatement(sqlstr);
                ResultSet resultSet = preparedStatement.executeQuery()) {
            if (resultSet.next()){
                procname = resultSet.getString("procname");
                procflags = resultSet.getInt("procflags");
                procbody = rtrimascii0(resultSet.getString("procbody"));
            }
            while (resultSet.next()){
                if (resultSet.getInt("seqno") == 1){
                    Procedure procedureInfo = new Procedure(procname);
                    procedureInfo.setProcFlags(procflags);
                    procedureInfo.setProcBody(procbody == null ? "" : procbody.trim());
                    procedureInfo.setProcSqlMode(procflags);
                    procedureInfoArrayList.add(procedureInfo);
                    procname = resultSet.getString("procname");
                    procflags = resultSet.getInt("procflags");
                    procbody = rtrimascii0(resultSet.getString("procbody"));
                } else {
                    procbody = procbody + rtrimascii0(resultSet.getString("procbody"));
                }
            }
        }
        if (procname != null){
            Procedure procedureInfo = new Procedure(procname);
            procedureInfo.setProcFlags(procflags);
            procedureInfo.setProcBody(procbody == null ? "" : procbody.trim());
            procedureInfo.setProcSqlMode(procflags);
            procedureInfoArrayList.add(procedureInfo);
        }
        if (procedureInfoArrayList.isEmpty()){
            return "";
        }
        // 打印 函数或存储过程
        ddl.append(DdlRepository.sectionStart(section));
        for(int i=0;i<procedureInfoArrayList.size();i++){
            ddl.append(formatProcedureDdl(
                    procedureInfoArrayList.get(i), displaysqlmode));
            completed[0] = advanceDatabaseExportProgress(progressCallback, completed);
        }
        ddl.append(DdlRepository.sectionEnd(section));
        return ddl.toString();
    }

    /**
     * 输出printDatabase的包（Oracle 模式对象，与元数据包列表同口径：mode='O' and retsize=0）。
     * @param connection
     * @param displaysqlmode
     * @return
     */
    private String printDBAll_90_Package(Connection connection, boolean displaysqlmode,long[] completed,LongConsumer progressCallback) throws SQLException {
        StringBuilder ddl = new StringBuilder();
        String sqlstr = """
                select distinct p.procname
                from sysprocedures p
                where p.mode = 'O' and p.retsize = 0
                order by 1
                """;
        ArrayList<String> packageNames = new ArrayList<>();
        try (PreparedStatement preparedStatement = connection.prepareStatement(sqlstr);
             ResultSet resultSet = preparedStatement.executeQuery()) {
            while (resultSet.next()){
                packageNames.add(resultSet.getString("procname"));
            }
        }
        if (packageNames.isEmpty()){
            return "";
        }
        ddl.append(DdlRepository.sectionStart(DdlRepository.SECTION_PACKAGE));
        for (String packageName : packageNames){
            if (displaysqlmode){
                ddl.append("SET ENVIRONMENT SQLMODE 'Oracle';\n");
            }
            ddl.append(printPackageInternal(connection, packageName));
            ddl.append("\n");
            completed[0] = advanceDatabaseExportProgress(progressCallback, completed);
        }
        ddl.append(DdlRepository.sectionEnd(DdlRepository.SECTION_PACKAGE));
        return ddl.toString();
    }

    /**
     * 获取所有表注释信息，含segno和不含segno两种情况；comment原样，后续需要处理单引号问题。
     * @param connection
     * @return
     * @throws SQLException
     */
    private String[] getAllTableComment(Connection connection, int maxtabid, int commflags) throws SQLException {
        String[] tableCommentArray = new String[maxtabid + 1];
        ArrayList<Table> tableCommentList = new ArrayList<>();
        String sqlstr = "";
        if (commflags == 11){           // 含segno
            sqlstr = """
                SELECT t.tabname, t.tabid, c.segno, c.comments 
                FROM syscomms c, systables t 
                WHERE c.tabid = t.tabid 
                ORDER BY t.tabid ASC, c.segno ASC;  
                """;
        } else if (commflags == 1){     // 不含segno
            sqlstr = """
                SELECT t.tabname, t.tabid, c.comments 
                FROM syscomms c, systables t 
                WHERE c.tabid = t.tabid 
                ORDER BY t.tabid ASC;     
                """;
        }
        // 获取所有数据库表的注释信息
        try (PreparedStatement preparedStatement = connection.prepareStatement(sqlstr);
                ResultSet resultSet = preparedStatement.executeQuery()) {
            while(resultSet.next()){
                Table tableComment = new Table(resultSet.getString("tabname"));
                tableComment.setTableId(resultSet.getInt("tabid"));
                tableComment.setTableComm(trim(resultSet.getString("comments")));
                tableCommentList.add(tableComment);
            }
        }
        // 将注释信息放入数组，数组下标为tabid，合并多行注释
        int tabid = 0;
        for (int i=0;i<tableCommentList.size();i++){
            Table tableComment = tableCommentList.get(i);            
            if (tableComment.getTableId() != tabid){
                // 新表，直接放入结果数组            
                tabid = tableComment.getTableId();
                tableCommentArray[tabid] = tableComment.getTableComm();
            } else {
                // 同一表，进行注释合并
                String oldComm = tableCommentArray[tabid];
                tableCommentArray[tabid] = oldComm + tableComment.getTableComm();
            }
        }        
        return tableCommentArray;
    }

    /**
     * GBase 8s does not expose a reliable MySQL collation name through
     * {@code syscolumns.colattr}. Bit 4096 is not a collation identifier, so
     * no column-level COLLATE clause is emitted.
     */
    private static String getMySQLCollate(int colattr){
        return "";
    }

    /**
     * 从syscolumns.colattr中获取是否是Primary Key，该方法获取的结果似乎不确定，实际非使用。
     * liaosnet 2026-08-07
     * @param colattr
     * @return
     */
    private static boolean getIsPkColattr(int colattr){
        boolean tmp_ispk = false;
        if ((colattr & 128) == 128){
            tmp_ispk = true;
        }
        return tmp_ispk;
    }

    /**
     * 获取所有表的列信息，去除物化视图 "mtab$_"。每行唯一。
     * @param connection
     * @param maxtabid
     * @return
     * @throws SQLException
     */
    private ArrayList<ColumnsInfo> getAllTableColumnsInfos(Connection connection, int dbversion) throws SQLException {
        ArrayList<ColumnsInfo> columnsInfoUniqueList = new ArrayList<>();
        ArrayList<ColumnsInfo> columnsInfoList = new ArrayList<>();
        // 对于虚拟表，sysdefaultsexpr可能多行定义
        //  bitand(sc.colattr,1) = 0 用于去除隐藏列
        String sqlstr = """
                SELECT
                   t.tabid tabid
                  ,t.flags flags
                  ,sc.colno colno
                  ,sc.colname colname
                  ,sc.coltype,sc.collength
                  ,CASE WHEN bitand(sc.coltype,256) = 256 THEN 0 ELSE 1 END as isnullable
                  ,sc.colattr colattr
                  ,CASE WHEN bitand(sc.colattr,768) = 768 THEN 'G' ELSE df.type END as coldeftype
                  ,CASE
                         WHEN bitand(sc.colattr,768) = 768 THEN de.default::VARCHAR(254)
                         WHEN df.type = 'L' THEN get_default_value(sc.coltype, sc.extended_id, sc.collength, df.default::lvarchar(256))::VARCHAR(254)
                         WHEN df.type = 'C' THEN 'current year to second'::VARCHAR(254)
                         WHEN df.type = 'S' THEN 'dbservername'::VARCHAR(254)
                         WHEN df.type = 'U' THEN 'user'::VARCHAR(254)
                         WHEN df.type = 'T' THEN 'today'::VARCHAR(254)
                         WHEN df.type = 'E' THEN de.default::VARCHAR(254)
                         ELSE          NULL::VARCHAR(254)
                   END as coldef
                  ,CASE WHEN mod(sc.coltype,256) in (6,18,53) THEN 1 ELSE 0 END as ISAUTOINCREMENT
                  ,sx.name sxname
                  ,de.seqno exprseqno
                FROM systables t
                LEFT JOIN syscolumns sc ON t.tabid = sc.tabid and bitand(sc.colattr,1) = 0
                LEFT JOIN sysdefaults df ON (t.tabid = df.tabid AND sc.colno = df.colno)
                LEFT JOIN sysdefaultsexpr de ON (t.tabid = de.tabid AND sc.colno = de.colno and de.type='T')
                LEFT JOIN sysxtdtypes sx ON (sx.type in (sc.coltype,mod(sc.coltype,256)) AND sx.extended_id = sc.extended_id)
                where t.tabid > (select tabid from systables where tabname = ' VERSION') 
                and t.tabtype = 'T' 
                and t.tabname not like 'mtab$\\_%' 
                ORDER BY t.tabid ASC, sc.colno ASC, de.seqno ASC;
                """;
        // 获取数据库查询结果集arraylist，需进行可能的多行合并
        try (PreparedStatement preparedStatement = connection.prepareStatement(sqlstr);
             ResultSet resultSet = preparedStatement.executeQuery()) {
            while(resultSet.next()){
                ColumnsInfo columnsInfo = new ColumnsInfo();
                String sqlmode = getTableSqlModeByFlags(resultSet.getInt("flags"));
                String coltypename = getColTypeName(resultSet.getInt("coltype"), 
                                                        resultSet.getInt("collength"), 0, 0, 
                                                        resultSet.getString("sxname"),
                                                        sqlmode
                                                    ); 
                columnsInfo.setTabId(resultSet.getInt("tabid"));
                columnsInfo.setColNo(resultSet.getInt("colno"));
                columnsInfo.setColName(resultSet.getString("colname"));
                applyColumnTypeInfo(columnsInfo, coltypename, resultSet.getInt("collength"), dbversion);
                columnsInfo.setIsNullable((resultSet.getInt("isnullable") == 1));
                columnsInfo.setIsPK(getIsPkColattr(resultSet.getInt("colattr")));
                String colDefType = resultSet.getString("coldeftype");
                columnsInfo.setColDefType(colDefType);
                // 可能存在多行默认值定义的情况，后续进行合并
                String colDef = trimColDefChunk(
                        resultSet.getString("coldef"), colDefType);
                if ("G".equalsIgnoreCase(colDefType)) {
                    colDef = normalizeNumericTrailingDot(colDef);
                }
                columnsInfo.setColDef(colDef);
                columnsInfo.setIsAutoincrement((resultSet.getInt("isautoincrement") == 1));
                columnsInfo.setOnUpdateCurrentTimestamp(
                        (resultSet.getInt("colattr") & 65536) == 65536);
                columnsInfo.setColCollate(getMySQLCollate(resultSet.getInt("colattr")));
                columnsInfoList.add(columnsInfo);
            }
        }
        // 进行多行字段默认值的合并
        for (ColumnsInfo columnsInfo : columnsInfoList){
            int size = columnsInfoUniqueList.size();
            if (size > 0 && (columnsInfoUniqueList.get(size - 1).getTabId() == columnsInfo.getTabId()) 
                    && (columnsInfoUniqueList.get(size - 1).getColNo() == columnsInfo.getColNo())){
                // 多行默认值定义，进行合并
                ColumnsInfo lastColumnsInfo = columnsInfoUniqueList.get(size - 1);
                lastColumnsInfo.setColDef(lastColumnsInfo.getRawColDef()
                        + trimColDefChunk(
                        columnsInfo.getRawColDef(), lastColumnsInfo.getColDefType()));
                columnsInfoUniqueList.set(size - 1, lastColumnsInfo);
            } else {
                columnsInfoUniqueList.add(columnsInfo);
            }    
        }
        return columnsInfoUniqueList;
    }

    /**
     * 根据flags获取表的sqlmode
     * @param flags
     * @return
     */
    static String getTableSqlModeByFlags(int flags){
        String sqlmode = "GBase";
        if ((flags & 16384) == 16384){
            sqlmode = "Oracle";
        } else if ((flags & 65536) == 65536){
            sqlmode = "MySQL";
        }
        return sqlmode;
    }

    /**
     * 获取所有表的列注释信息。每行唯一。comment原样，后续需要处理单引号问题。
     * @param connection
     * @param maxtabid
     * @param commflags
     * @return
     * @throws SQLException
     */
    private ArrayList<ColumnsCommInfo> getAllTableColumnsComments(Connection connection,int commflags) throws SQLException {
        ArrayList<ColumnsCommInfo> columnsCommInfoUniqueList = new ArrayList<>(); 
        ArrayList<ColumnsCommInfo> columnsCommInfoList = new ArrayList<>();         // 所有的字段注释信息。
        String sqlstr = "";
        if (commflags == 11){   // 含segno
            sqlstr = """
                select cc.tabid, c.colname,cc.colno,cc.comments,cc.segno 
                from syscolcomms cc, systables t, syscolumns c 
                where cc.tabid = t.tabid  
                and t.tabid = c.tabid 
                and cc.colno = c.colno  
                order by cc.tabid asc, cc.colno asc, cc.segno asc;
                """;
        } else if (commflags == 1){ // 不含segno
            sqlstr = """
                select cc.tabid,c.colname,cc.colno,cc.comments 
                from syscolcomms cc, systables t, syscolumns c 
                where cc.tabid = t.tabid  
                and t.tabid = c.tabid 
                and cc.colno = c.colno  
                order by cc.tabid asc, cc.colno asc;   
                """;
        }
        try (PreparedStatement preparedStatement = connection.prepareStatement(sqlstr);
             ResultSet resultSet = preparedStatement.executeQuery()) {
            while(resultSet.next()){
                ColumnsCommInfo columnsCommInfo = new ColumnsCommInfo();
                columnsCommInfo.setTabId(resultSet.getInt("tabid"));
                columnsCommInfo.setColName(resultSet.getString("colname"));
                columnsCommInfo.setColNo(resultSet.getInt("colno"));
                columnsCommInfo.setColComm(resultSet.getString("comments"));
                columnsCommInfoList.add(columnsCommInfo);
            }
        }
        // 合并到数组中，同时合并多行注释
        for (ColumnsCommInfo columnsCommInfo : columnsCommInfoList){
            int size = columnsCommInfoUniqueList.size();
            if (size > 0 && (columnsCommInfoUniqueList.get(size - 1).getTabId() == columnsCommInfo.getTabId()) 
                    && (columnsCommInfoUniqueList.get(size - 1).getColNo() == columnsCommInfo.getColNo())){
                // 多行注释定义，进行合并
                ColumnsCommInfo lastColumnsCommInfo = columnsCommInfoUniqueList.get(size - 1);
                lastColumnsCommInfo.setColComm(lastColumnsCommInfo.getColComm() + columnsCommInfo.getColComm());
                columnsCommInfoUniqueList.set(size - 1, lastColumnsCommInfo);
            } else {
                columnsCommInfoUniqueList.add(columnsCommInfo);
            } 
        }
        return columnsCommInfoUniqueList;
    }

    /**
     * 获取所有表的check约束信息。每行唯一。checktext原样。
     * @param connection
     * @return
     * @throws SQLException
     */
    private ArrayList<CheckInfo> getAllTableCheckInfos(Connection connection) throws SQLException {
        ArrayList<CheckInfo> checkInfoUniqueList = new ArrayList<>();
        ArrayList<CheckInfo> checkInfoList = new ArrayList<>();
        String sqlstr = """
                SELECT t.tabid, con.constrname, chk.seqno as checkseqno, chk.checktext as checktext
                FROM sysconstraints con, syschecks chk, systables t
                WHERE con.constrid = chk.constrid
                AND con.tabid = t.tabid
                AND con.constrtype = 'C'
                AND chk.TYPE = 'T'
                ORDER BY t.tabid asc,con.constrname asc, chk.seqno asc;
                """;
        // 有checkseqno的情况，需要进行合并
        try (PreparedStatement preparedStatement = connection.prepareStatement(sqlstr);
             ResultSet resultSet = preparedStatement.executeQuery()) {
            while(resultSet.next()){
                CheckInfo checkInfo = new CheckInfo();
                checkInfo.setTableId(resultSet.getInt("tabid"));
                checkInfo.setConstrName(resultSet.getString("constrname"));
                checkInfo.setCheckText(normalizeNumericTrailingDot(
                        trim(resultSet.getString("checktext"))));
                checkInfoList.add(checkInfo);
            }
        }
        // 进行多行check的合并
        for (CheckInfo checkInfo : checkInfoList){
            int size = checkInfoUniqueList.size();
            if (size > 0 && (checkInfoUniqueList.get(size - 1).getTableId() == checkInfo.getTableId()) 
                    && (checkInfoUniqueList.get(size - 1).getConstrName().equals(checkInfo.getConstrName()))){
                // 多行check定义，进行合并
                CheckInfo lastCheckInfo = checkInfoUniqueList.get(size - 1);
                lastCheckInfo.setCheckText(lastCheckInfo.getCheckText() + checkInfo.getCheckText());
                checkInfoUniqueList.set(size - 1, lastCheckInfo);
            } else {
                checkInfoUniqueList.add(checkInfo);
            } 
        }
        return checkInfoUniqueList;
    }

    String getIndexCols(Connection connection, String idxColsString, ArrayList<ColumnsInfo> columnsInfoList, int tableId, String sqlmode) throws SQLException {
        // idxColsString: <-234>(1, '2') [1], -3 [1]
        // 索引字段（函数索引字段）以，为分隔符
        // 示例中：<-234>(1, '2', '4') [1] 表示 函数号-234（内置函数），对应的字段是1，-(负值，如有)表示desc排序，'2','4'用于多值参数的函数，[1] 是读取方式（默认该值）；-3表示第三个字段desc排序。
        StringBuilder idxCols = new StringBuilder();
        String funcname = "";
        String funcparam = "";
        String sortby = ",";
        String currcolname = "";
        int currcolno = 0;
        for (String cols : idxColsString.trim().split(",(?![^()]*+\\))")){      // 以逗号分割，但是不包含括号内的逗号的正则表达式
            String tmpstr = cols.trim();
            if (tmpstr.startsWith("<")){            // function index, 以"<"开头表示函数索引
                // 通过函数序号获取函数名
                int funcnum = Integer.valueOf(tmpstr.substring(1,tmpstr.indexOf(">")));
                if (funcnum < 0) {      // 内部函数
                    funcname = INNER_FUNC_NAME.get(funcnum);
                } else {                // 自定义函数
                    String sql = """
                            select procname from sysprocedures where procid = ?
                            """;
                    SqlRunner runner = new SqlRunner(connection, DEFAULT_QUERY_TIMEOUT_SECONDS);
                    String procName = runner.queryOne(sql, List.of(funcnum), resultSet -> resultSet.getString("procname"));
                    if (procName != null) {
                        funcname = procName;
                    }
                }
                idxCols.append(getName(funcname,sqlmode)).append("(");
                // 获取字段 及 排序方式 及多参函数参数
                String tmpstr_func = tmpstr.substring(tmpstr.indexOf("(")+1,tmpstr.indexOf(")"));
                if (tmpstr_func.indexOf(",") > 0){  // 多值参数，有其它参数
                    currcolno = Integer.valueOf(tmpstr_func.substring(0,tmpstr_func.indexOf(",")));
                    funcparam = tmpstr_func.substring(tmpstr_func.indexOf(",")+1).trim();
                } else {                            // 单值
                    currcolno = Integer.valueOf(tmpstr_func);
                }
                sortby = (currcolno<0)?" DESC,":",";
                int colno = Math.abs(currcolno);
                currcolname = columnsInfoList.stream()
                        .filter(c -> c.getTabId() == tableId && c.getColNo() == colno)
                        .map(ColumnsInfo::getColName)
                        .findFirst()
                        .orElse("");
                idxCols.append(getName(currcolname,sqlmode));
                if ("".equals(funcparam)){
                    idxCols.append(")");
                } else {
                    idxCols.append(",").append(funcparam).append(")");
                }
                idxCols.append(sortby);
            } else {                                // 普通字段 -3 [1]
                currcolno = Integer.valueOf(tmpstr.substring(0,tmpstr.indexOf(" ")));
                sortby = (currcolno<0)?" DESC,":",";
                int colno = Math.abs(currcolno);
                currcolname = columnsInfoList.stream()
                        .filter(c -> c.getTabId() == tableId && c.getColNo() == colno)
                        .map(ColumnsInfo::getColName)
                        .findFirst()
                        .orElse("");
                idxCols.append(getName(currcolname,sqlmode)).append(sortby);
            }
        }
        if (idxCols.length() > 0){
           idxCols.deleteCharAt(idxCols.length() - 1);
        } 
        return idxCols.toString();
    }

    /**
     * 获取所有表的主键信息。每行唯一。
     * @param connection
     * @return
     * @throws SQLException
     */
    private ArrayList<PrimaryKeyInfo> getAllTablePrimaryKeyInfos(Connection connection, ArrayList<ColumnsInfo> columnsInfoList) throws SQLException {
        ArrayList<PrimaryKeyInfo> primaryKeyInfoList = new ArrayList<>();
        // 增加mysql模式下表的Q和K
        String sqlstr = """
                SELECT t.tabid, t.flags, con.constrname,con.constrtype,idx.indexkeys::lvarchar as idxcols 
                FROM sysconstraints con, sysindices idx, systables t 
                WHERE con.idxname = idx.idxname 
                AND con.tabid = t.tabid 
                AND con.constrtype in ('P','U','Q','K')
                AND LEFT(con.constrname,1) != ' '
                ORDER BY t.tabid ASC;
                """;
        try (PreparedStatement preparedStatement = connection.prepareStatement(sqlstr);
             ResultSet resultSet = preparedStatement.executeQuery()) {
            while(resultSet.next()){
                PrimaryKeyInfo primaryKeyInfo = new PrimaryKeyInfo();
                primaryKeyInfo.setTableId(resultSet.getInt("tabid"));
                primaryKeyInfo.setConstrName(resultSet.getString("constrname"));
                primaryKeyInfo.setConstrType(resultSet.getString("constrtype"));
                // 这里需要将序号转换为列名。
                String sqlmode = getTableSqlModeByFlags(resultSet.getInt("flags"));
                primaryKeyInfo.setIdxCols(getIndexCols(connection, resultSet.getString("idxcols"), columnsInfoList, resultSet.getInt("tabid"), sqlmode));
                primaryKeyInfoList.add(primaryKeyInfo);
            }
        }
        return primaryKeyInfoList;
    }

    /**
     * 获取所有表的分区信息。
     * @param connection
     * @return
     * @throws SQLException
     */
    private ArrayList<FragmentInfo> getAllTableFragmentInfos(Connection connection) throws SQLException {
        ArrayList<FragmentInfo> fragmentInfoList = new ArrayList<>();
        String sqlstr = """
                SELECT tab.tabid, frag.colno, frag.strategy, frag.evalpos, frag.exprtext, frag.flags, frag.dbspace, frag.partition
                FROM sysfragments frag, systables tab
                WHERE frag.tabid = tab.tabid
                AND frag.fragtype = 'T'
                ORDER BY tab.tabid ASC,frag.evalpos ASC;
                """;
        try (PreparedStatement preparedStatement = connection.prepareStatement(sqlstr);
             ResultSet resultSet = preparedStatement.executeQuery()) {
            while(resultSet.next()){
                FragmentInfo fragmentInfo = new FragmentInfo();
                fragmentInfo.setTableId(resultSet.getInt("tabid"));
                fragmentInfo.setColNo(resultSet.getInt("colno"));
                fragmentInfo.setStrategy(resultSet.getString("strategy"));
                fragmentInfo.setEvalpos(resultSet.getInt("evalpos"));
                fragmentInfo.setExprtext(resultSet.getString("exprtext"));
                fragmentInfo.setFlags(resultSet.getInt("flags"));
                fragmentInfo.setDbspace(resultSet.getString("dbspace"));
                fragmentInfo.setPartition(resultSet.getString("partition"));
                fragmentInfoList.add(fragmentInfo);
            }
        }
        return fragmentInfoList;
    }

    /**
     * 获取所有表的外部表定义信息。
     * @param connection
     * @return
     * @throws SQLException
     */
    private ArrayList<ExtTableInfo> getAllExtTableInfos(Connection connection) throws SQLException {
        ArrayList<ExtTableInfo> extTableInfoList = new ArrayList<>();
        String sqlstr = """
                SELECT t.tabid AS tabid, t.tabname as tablename, e.fmttype as formattype, e.codeset as codeset, e.recdelim as recorddelimiter,
                e.flddelim as fielddelimiter, e.datefmt as dateformat, e.moneyfmt as moneyformat, e.maxerrors as maxerrors,
                e.rejectfile as rejectfile, e.flags as flags, e.ndfiles as numdfiles
                FROM systables t, sysexternal e
                WHERE t.tabid = e.tabid
                ORDER BY t.tabid ASC;
                """;
        try (PreparedStatement preparedStatement = connection.prepareStatement(sqlstr);
             ResultSet resultSet = preparedStatement.executeQuery()) {
            while(resultSet.next()){
                ExtTableInfo extTableInfo = new ExtTableInfo();
                extTableInfo.setTableId(resultSet.getInt("tabid"));
                extTableInfo.setTableName(resultSet.getString("tablename"));
                extTableInfo.setFormatType(resultSet.getString("formattype"));
                extTableInfo.setCodeSet(resultSet.getString("codeset"));
                extTableInfo.setRecordDelimiter(resultSet.getString("recorddelimiter"));
                extTableInfo.setFieldDelimiter(resultSet.getString("fielddelimiter"));
                extTableInfo.setDateFormat(resultSet.getString("dateformat"));
                extTableInfo.setMoneyFormat(resultSet.getString("moneyformat"));
                extTableInfo.setMaxErrors(resultSet.getInt("maxerrors"));
                extTableInfo.setRejectFile(resultSet.getString("rejectfile"));
                extTableInfo.setFlags(resultSet.getInt("flags"));
                extTableInfo.setNumDfiles(resultSet.getInt("numdfiles"));
                extTableInfoList.add(extTableInfo);
            }
        }
        return extTableInfoList;
    }

    /**
     * 获取所有表的外部表文件定义信息。
     * @param connection
     * @return
     * @throws SQLException
     */
    private ArrayList<ExtTableDfiles> getAllExtTableDfiles(Connection connection) throws SQLException {
        ArrayList<ExtTableDfiles> extTableDfilesList = new ArrayList<>();
        String sqlstr = """
                SELECT t.tabid AS tabid,t.tabname as tablename,e.dfentry as datafile, e.blobdir as blobdir, e.clobdir as clobdir
                FROM systables t, sysextdfiles e
                WHERE t.tabid = e.tabid
                ORDER BY t.tabid ASC;
                """;
        try (PreparedStatement preparedStatement = connection.prepareStatement(sqlstr);
             ResultSet resultSet = preparedStatement.executeQuery()) {
            while(resultSet.next()){
                ExtTableDfiles extTableDfiles = new ExtTableDfiles();
                extTableDfiles.setTableId(resultSet.getInt("tabid"));
                extTableDfiles.setTableName(resultSet.getString("tablename"));
                extTableDfiles.setDataFile(resultSet.getString("datafile"));
                extTableDfiles.setBlobDir(resultSet.getString("blobdir"));
                extTableDfiles.setClobDir(resultSet.getString("clobdir"));
                extTableDfilesList.add(extTableDfiles);
            }
        }
        return extTableDfilesList;
    }

    /**
     * 构建外部表定义字符串
     * @param extTableInfoList
     * @param extTableDfilesList
     * @return
     */
    private String buildExtTableDefineString(ArrayList<ExtTableInfo> extTableInfoList, ArrayList<ExtTableDfiles> extTableDfilesList) {
        StringBuilder ddl = new StringBuilder();
        if (extTableInfoList.size() > 0){
            ddl.append(";");
            return ddl.toString();
        }
        ExtTableInfo extTableInfo = extTableInfoList.get(0);
        ddl.append("\nUSING ( \n  DATAFILES(\n");
        for (int i = 0; i < extTableInfo.getNumDfiles(); i++) {
            ddl.append("    '").append(trim(extTableDfilesList.get(i).getDataFile()));
            if (extTableDfilesList.get(i).getBlobDir() != null && !"".equals(trim(extTableDfilesList.get(i).getBlobDir()))) {
                ddl.append(";BLOBDIR:").append(trim(extTableDfilesList.get(i).getBlobDir()));
            }
            if (extTableDfilesList.get(i).getClobDir() != null && !"".equals(trim(extTableDfilesList.get(i).getClobDir()))) {
                ddl.append(";CLOBDIR:").append(trim(extTableDfilesList.get(i).getClobDir()));
            }
            if (i == (extTableInfo.getNumDfiles() - 1)) {
                ddl.append("'\n  ),\n");
            } else {
                ddl.append("',\n");
            }
        }

        if ("D".equals(extTableInfo.getFormatType())) {
            ddl.append("  FORMAT 'DELIMITED',\n");
        } else if ("F".equals(extTableInfo.getFormatType())) {
            ddl.append("  FORMAT 'FIXED',\n");
        } else if ("I".equals(extTableInfo.getFormatType())) {
            ddl.append("  FORMAT 'GBASEDBT',\n");
        }
        if (extTableInfo.getFieldDelimiter() != null) {
            ddl.append("  DELIMITER '").append(extTableInfo.getFieldDelimiter()).append("',\n");
        }
        if (extTableInfo.getRecordDelimiter() != null) {
            ddl.append("  RECORDEND '").append(extTableInfo.getRecordDelimiter()).append("',\n");
        }
        if (extTableInfo.getDateFormat() != null) {
            ddl.append("  DBDATE '").append(trim(extTableInfo.getDateFormat())).append("',\n");
        }
        if (extTableInfo.getMoneyFormat() != null) {
            ddl.append("  DBMONEY '").append(trim(extTableInfo.getMoneyFormat())).append("',\n");
        }
        if (extTableInfo.getMaxErrors() != -1) {
            ddl.append("  MAXERRORS ").append(extTableInfo.getMaxErrors()).append(",\n");
        }
        if (extTableInfo.getRejectFile() != null) {
            ddl.append("  REJECTFILE '").append(trim(extTableInfo.getRejectFile())).append("',\n");
        }
        if ((extTableInfo.getFlags() & 4) == 4) {
            ddl.append("  DELUXE,\n");
        } else if ((extTableInfo.getFlags() & 8) == 8) {
            ddl.append("  EXPRESS,\n");
        }
        if ((extTableInfo.getFlags() & 2) == 2) {
            ddl.append("  ESCAPE ON\n);");
        } else {
            ddl.append("  ESCAPE OFF\n);");
        }
        return ddl.toString();
    }
    
    /**
     * 输出printDatabase的表定义（含主键及约束，不含索引） 
     * @param connection
     * @param displaysqlmode
     * @param completed
     * @param progressCallback
     * @return
     * @throws SQLException
     */
    private String printDBAll_20_Table(Connection connection, boolean displaysqlmode,long[] completed,LongConsumer progressCallback) throws SQLException {
        String patternConstraint = "^[cur]\\d+_\\d+";              // u=unique,r=reference,c=check
        StringBuilder ddl = new StringBuilder();
        int dbversion = getDataBaseProductVersionNumber(connection);
        int commflags = getCommentFlags(connection);
        ArrayList<Table> tableInfoArrayList = new ArrayList<>();
        int maxtabid = 0;
        String sqlstr = """
                select max(tabid) as maxtabid from systables;
                """;
        try (PreparedStatement preparedStatement = connection.prepareStatement(sqlstr);
             ResultSet resultSet = preparedStatement.executeQuery()) {
            while(resultSet.next()){
                maxtabid = resultSet.getInt("maxtabid");
            }
        }

        // 所有表信息，去除物化视图 "mtab$_"，每行唯一。
        sqlstr = """
                select t.tabname,dbinfo('dbname') as tablecatalog, t.owner as tableowner,t.locklevel as locktype,
                t.fextsize as firstextsize, t.nextsize as nextextsize, t.tabtype as tabletype,t.flags as tableflags, t.tabid 
                from systables t 
                where t.tabid > (select tabid from systables where tabname = ' VERSION') 
                and t.tabtype = 'T' 
                and t.tabname not like 'mtab$\\_%' 
                order by t.tabid asc;
            """;
        try (PreparedStatement preparedStatement = connection.prepareStatement(sqlstr);
             ResultSet resultSet = preparedStatement.executeQuery()) {
            while(resultSet.next()){
                Table tableInfo = new Table(resultSet.getString("tabname"));
                tableInfo.setTableCatalog(resultSet.getString("tablecatalog"));
                tableInfo.setTableOwner(trim(resultSet.getString("tableowner")));
                tableInfo.setLockType(resultSet.getString("locktype"));
                tableInfo.setFirstExtSize(resultSet.getInt("firstextsize"));
                tableInfo.setNextExtSize(resultSet.getInt("nextextsize"));
                tableInfo.setTableTypeCode(resultSet.getString("tabletype"));
                tableInfo.setFlags(resultSet.getInt("tableflags"));
                tableInfo.setTableSqlMode(resultSet.getInt("tableflags"));
                tableInfo.setDbVersion(dbversion);
                tableInfo.setTableId(resultSet.getInt("tabid"));
                tableInfoArrayList.add(tableInfo);
            }
        }
        if (tableInfoArrayList.isEmpty()){
            return "";
        }
        ddl.append(DdlRepository.sectionStart(DdlRepository.SECTION_TABLE));

        // 合并表注释到表信息中
        String[] tableCommentArray = getAllTableComment(connection,maxtabid,commflags);
        for (Table tableInfo : tableInfoArrayList){
            int tabid = tableInfo.getTableId();
            if (tableCommentArray[tabid] != null){
                tableInfo.setTableComm(tableCommentArray[tabid].replace("'", "''"));
            }
        }

        // 获取每个表的列信息。
        ArrayList<ColumnsInfo> columnsInfoList = getAllTableColumnsInfos(connection, dbversion);
        ArrayList<ColumnsCommInfo> columnsCommInfoList = getAllTableColumnsComments(connection, commflags);
        // 合并列注释到列信息中
        for (ColumnsInfo columnsInfo : columnsInfoList){
            for (ColumnsCommInfo columnsCommInfo : columnsCommInfoList){
                if (columnsInfo.getTabId() == columnsCommInfo.getTabId() 
                        && columnsInfo.getColNo() == columnsCommInfo.getColNo()){
                    columnsInfo.setColComm(columnsCommInfo.getColComm().replace("'", "''"));
                    break;
                }
            }
        }

        // 表内check
        ArrayList<CheckInfo> checkInfoList = getAllTableCheckInfos(connection);

        // 表内主键
        ArrayList<PrimaryKeyInfo> primaryKeyInfoList = getAllTablePrimaryKeyInfos(connection, columnsInfoList);

        // 表分区信息
        ArrayList<FragmentInfo> fragmentInfoList = getAllTableFragmentInfos(connection);

        // 外部表定义信息
        ArrayList<ExtTableInfo> extTableInfoList = getAllExtTableInfos(connection);
        ArrayList<ExtTableDfiles> extTableDfilesList = getAllExtTableDfiles(connection);


        // 开始生成表的DDL信息，表主体（含约束、主键），外部表定义信息（如有），区段信息。
        StringBuilder commBuilder = new StringBuilder();
        for (int i=0; i<tableInfoArrayList.size();i++){
            Table tableInfo = tableInfoArrayList.get(i);
            // 单独的表注释语句（for oracle and gbase mode）
            if (tableInfo.getTableComm() != null){
                commBuilder.append("COMMENT ON TABLE ").append(getName(tableInfo.getName(),tableInfo.getTableSqlMode()))
                .append(" IS '")
                .append(tableInfo.getTableComm()).append("';\n");
            }
            if (displaysqlmode){
                ddl.append("SET ENVIRONMENT SQLMODE '").append(tableInfo.getTableSqlMode()).append("';\n");
            }
            ddl.append("CREATE ");
            // global temporary
            if (! "".equals(tableInfo.getTableGlobalTemporary())){
                ddl.append(tableInfo.getTableGlobalTemporary()).append(" ");
            }
            // external & raw
            ddl.append(tableInfo.getTableFlag()).append("TABLE ");
            ddl.append(getName(tableInfo.getName(),tableInfo.getTableSqlMode())).append(" (\n");

            // 输出列定义。需从columnsInfoList中筛选出当前表的列信息，进行输出。
            ArrayList<ColumnsInfo> currentTableColumnsInfoList = columnsInfoList.stream()
                .filter(columnsInfo -> columnsInfo.getTabId() == tableInfo.getTableId()).collect(Collectors.toCollection(ArrayList::new));

            for (int j=0; j<currentTableColumnsInfoList.size();j++){
                ColumnsInfo columnsInfo = currentTableColumnsInfoList.get(j);
                // 字段名
                ddl.append("  ").append(getName(columnsInfo.getColName(),tableInfo.getTableSqlMode()));
                // 字段类型
                ddl.append(" ").append(getColTypeName(columnsInfo.getColType(),columnsInfo.getColLength()));
                // mysql模式增加collate
                if ("MySQL".equalsIgnoreCase(tableInfo.getTableSqlMode())
                        && !"G".equals(columnsInfo.getColDefType())){
                    if (! "".equals(columnsInfo.getColCollate())){
                        ddl.append(" collate ").append(columnsInfo.getColCollate());
                    }
                }
                // 默认值 
                if ("G".equals(columnsInfo.getColDefType())) {
                    ddl.append(" GENERATED ALWAYS AS (")
                            .append(columnsInfo.getRawColDef() == null
                                    ? "NULL" : columnsInfo.getRawColDef().trim())
                            .append(")");
                } else if (columnsInfo.getColDefType() != null){
                    ddl.append(" DEFAULT ").append(getDefaults(columnsInfo.getColType(),
                        columnsInfo.getColDefType(), columnsInfo.getRawColDef(),
                        tableInfo.getTableSqlMode()));
                }
                // 非空
                if (! columnsInfo.isIsNullable()){
                    ddl.append(" NOT NULL");
                }
                if ("MySQL".equalsIgnoreCase(tableInfo.getTableSqlMode())
                        && columnsInfo.isOnUpdateCurrentTimestamp()) {
                    ddl.append(" ON UPDATE CURRENT_TIMESTAMP");
                }
                // 注释处理（MySQL表定义内注释，Oracle和GBase表定义外注释）
                if (columnsInfo.getColComm() != null){
                    if ("MySQL".equals(tableInfo.getTableSqlMode())){
                        ddl.append(" COMMENT '").append(columnsInfo.getColComm()).append("'");
                    } else {
                        commBuilder.append("COMMENT ON COLUMN ").append(getName(tableInfo.getName(),tableInfo.getTableSqlMode()))
                        .append(".").append(getName(columnsInfo.getColName(),tableInfo.getTableSqlMode()))
                        .append(" IS '")
                        .append(columnsInfo.getColComm()).append("';\n");
                    }
                }
                if (j < currentTableColumnsInfoList.size() - 1){
                    ddl.append(",\n");
                }
            }

            // 输出check约束定义。需从checkInfoList中筛选出当前表的check信息，进行输出。
            ArrayList<CheckInfo> currentTableCheckInfoList = checkInfoList.stream()
                .filter(checkInfo -> checkInfo.getTableId() == tableInfo.getTableId()).collect(Collectors.toCollection(ArrayList::new));
            appendCheckConstraints(ddl, currentTableCheckInfoList, tableInfo.getTableSqlMode(),patternConstraint);
            // 输出主键约束定义。需从primaryKeyInfoList中筛选出当前表的主键信息，进行输出。
            ArrayList<PrimaryKeyInfo> currentTablePrimaryKeyInfoList = primaryKeyInfoList.stream()
                .filter(primaryKeyInfo -> primaryKeyInfo.getTableId() == tableInfo.getTableId()).collect(Collectors.toCollection(ArrayList::new));
            appendPrimaryConstraints(ddl, currentTablePrimaryKeyInfoList, tableInfo.getTableSqlMode(),patternConstraint);

            ddl.append("\n) ");

            // mysql 模式下表定义后追加表注释
            if ("MySQL".equals(tableInfo.getTableSqlMode()) && tableInfo.getTableComm() != null){
                ddl.append("COMMENT '").append(tableInfo.getTableComm()).append("' ");
            }
            
            // E 外部表处理，不考虑maxrows，TODO：没处理外部数据类型对应
            if ("E".equals(tableInfo.getTableTypeCode())){
                ArrayList<ExtTableInfo> extTableInfoByTabId = extTableInfoList.stream()
                    .filter(extTable -> extTable.getTableId() == tableInfo.getTableId()).collect(Collectors.toCollection(ArrayList::new));
                ArrayList<ExtTableDfiles> extTableDfilesByTabId = extTableDfilesList.stream()
                    .filter(extTableDfiles -> extTableDfiles.getTableId() == tableInfo.getTableId()).collect(Collectors.toCollection(ArrayList::new));
                buildExtTableDefineString(extTableInfoByTabId, extTableDfilesByTabId);
            } else {        // T 普通表
                ArrayList<FragmentInfo> fragmentInfo = fragmentInfoList.stream()
                    .filter(fragment -> fragment.getTableId() == tableInfo.getTableId()).collect(Collectors.toCollection(ArrayList::new));
                if (fragmentInfo.size() > 0){
                    ddl.append(buildFragmentString(fragmentInfo));
                }
                // 全局临时表级别
                if ("".equals(tableInfo.getTableGlobalTemporary())){
                    ddl.append("\n");
                } else {
                    ddl.append("\n").append(tableInfo.getTableGlobalTemporaryLevel()).append(" ");
                }

                ddl.append(";\n");
            }
            
            // 追加输出单独的注释语句，oracle和gbase模式
            ddl.append("\n");
            if ("Oracle".equals(tableInfo.getTableSqlMode()) || "GBase".equals(tableInfo.getTableSqlMode())){
                ddl.append(commBuilder.toString()).append("\n");
             }
            commBuilder.setLength(0);
            completed[0] = advanceDatabaseExportProgress(progressCallback, completed);
        }

        ddl.append(DdlRepository.sectionEnd(DdlRepository.SECTION_TABLE));
        return ddl.toString();
    }

    private static final String SQL_TYPE_DDL_BY_NAME =
            "select s.datakey, s.source from type$ t, source$ s "
                    + "where t.toid = s.objid and typ_name = ? order by s.datakey, s.seqno";

    private static final String SQL_ALL_TYPE_DDL =
            "select s.objid, s.datakey, s.source from type$ t, source$ s "
                    + "where t.toid = s.objid order by s.objid, s.datakey, s.seqno";

    /**
     * 类型 DDL：source$ 按 (datakey, seqno) 存固定 256 字符分片，datakey='13' 为类型说明、'14' 为类型体。
     * 同一 datakey 内原始拼接分片，不同 datakey 之间以 ';' 分隔，避免说明结尾无分号直接粘到类型体。
     */
    @Override
    public String printType(Connection connection, String objectName) throws Exception {
        if (objectName == null || objectName.trim().isEmpty()) {
            return "";
        }
        return Gbase8sSqlexeRepository.executeInGbaseModeEx(connection, () -> {
            List<String> parts = new ArrayList<>();
            StringBuilder partBuf = new StringBuilder();
            String currentDataKey = null;
            try (PreparedStatement ps = connection.prepareStatement(SQL_TYPE_DDL_BY_NAME)) {
                ps.setString(1, objectName.trim());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String dataKey = rs.getString(1);
                        if (currentDataKey == null) {
                            currentDataKey = dataKey;
                        } else if (!Objects.equals(currentDataKey, dataKey)) {
                            addFinishedTypePart(parts, partBuf);
                            currentDataKey = dataKey;
                        }
                        appendTypeSourceChunk(partBuf, rs.getString(2));
                    }
                }
            }
            addFinishedTypePart(parts, partBuf);
            return formatTypeDdl(parts, displaySqlMode(getDataBaseProductVersionNumber(connection)));
        });
    }

    private String printDBAll_05_Type(Connection connection, boolean displaysqlmode, long[] completed, LongConsumer progressCallback) throws SQLException {
        List<String> typeDdls = new ArrayList<>();
        List<String> parts = new ArrayList<>();
        StringBuilder partBuf = new StringBuilder();
        String currentObjId = null;
        String currentDataKey = null;
        try (PreparedStatement ps = connection.prepareStatement(SQL_ALL_TYPE_DDL);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                String objId = rs.getString(1);
                String dataKey = rs.getString(2);
                if (currentObjId == null) {
                    currentObjId = objId;
                    currentDataKey = dataKey;
                } else if (!Objects.equals(currentObjId, objId)) {
                    addFinishedTypePart(parts, partBuf);
                    String typeDdl = formatTypeDdl(parts, displaysqlmode);
                    if (!typeDdl.isEmpty()) {
                        typeDdls.add(typeDdl);
                    }
                    parts.clear();
                    completed[0] = advanceDatabaseExportProgress(progressCallback, completed);
                    currentObjId = objId;
                    currentDataKey = dataKey;
                } else if (!Objects.equals(currentDataKey, dataKey)) {
                    addFinishedTypePart(parts, partBuf);
                    currentDataKey = dataKey;
                }
                appendTypeSourceChunk(partBuf, rs.getString(3));
            }
        }
        if (currentObjId != null) {
            addFinishedTypePart(parts, partBuf);
            String typeDdl = formatTypeDdl(parts, displaysqlmode);
            if (!typeDdl.isEmpty()) {
                typeDdls.add(typeDdl);
            }
            completed[0] = advanceDatabaseExportProgress(progressCallback, completed);
        }
        if (typeDdls.isEmpty()) {
            return "";
        }
        return DdlRepository.sectionStart(DdlRepository.SECTION_TYPE)
                + String.join("\n", typeDdls)
                + DdlRepository.sectionEnd(DdlRepository.SECTION_TYPE);
    }

    static String finishTypePart(String raw) {
        if (raw == null) {
            return "";
        }
        String text = raw.trim();
        while (text.endsWith(";")) {
            text = text.substring(0, text.length() - 1).trim();
        }
        return text.isEmpty() ? "" : text + ";";
    }

    static String formatTypeDdl(List<String> parts, boolean displaysqlmode) {
        if (parts == null || parts.isEmpty()) {
            return "";
        }
        StringBuilder ddl = new StringBuilder();
        if (displaysqlmode) {
            ddl.append("SET ENVIRONMENT SQLMODE 'Oracle';\n");
        }
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) {
                ddl.append("\n/\n");
            }
            ddl.append(parts.get(i));
        }
        return ddl.append("\n/\n").toString();
    }

    private static void addFinishedTypePart(List<String> parts, StringBuilder partBuf) {
        String part = finishTypePart(partBuf.toString());
        if (!part.isEmpty()) {
            parts.add(part);
        }
        partBuf.setLength(0);
    }

    private static void appendTypeSourceChunk(StringBuilder partBuf, String chunk) {
        String clean = rtrimascii0(chunk);
        if (clean != null) {
            partBuf.append(clean);
        }
    }

    /**
     * 输出printDatabase的同义词
     * @param connection
     * @param displaysqlmode
     * @param completed
     * @param progressCallback
     * @return
     * @throws SQLException
     */
    private String printDBAll_30_Synonym(Connection connection, boolean displaysqlmode,long[] completed,LongConsumer progressCallback) throws SQLException {
        StringBuilder ddl = new StringBuilder();
        ArrayList<Synonym> synonymInfoArrayList = new ArrayList<>();
        String sqlstr = """
                select t1.tabtype AS syntype,t1.owner AS synowner,t1.tabname AS synname, 
                    s.servername AS rservername,s.dbname AS rdbname,s.owner AS rowner,s.tabname AS rtabname, 
                    syn.owner AS lowner,syn.tabname AS ltabname, t1.flags 
                from syssyntable s 
                LEFT JOIN systables syn ON s.btabid = syn.tabid, systables t1 
                WHERE s.tabid = t1.tabid;
            """;
        try (PreparedStatement preparedStatement = connection.prepareStatement(sqlstr);
             ResultSet resultSet = preparedStatement.executeQuery()) {
            while (resultSet.next()){
                Synonym synonymInfo = new Synonym(resultSet.getString("synname"));
                synonymInfo.setSynType(resultSet.getString("syntype"));
                synonymInfo.setSynOwner(trim(resultSet.getString("synowner")));
                synonymInfo.setRServerName(resultSet.getString("rservername"));
                synonymInfo.setRDbName(resultSet.getString("rdbname"));
                synonymInfo.setROwner(trim(resultSet.getString("rowner")));
                synonymInfo.setRTabName(resultSet.getString("rtabname"));
                synonymInfo.setLOwner(trim(resultSet.getString("lowner")));
                synonymInfo.setLTabName(resultSet.getString("ltabname"));
                synonymInfo.setFlags(resultSet.getInt("flags"));
                synonymInfo.setSynonymSqlMode(resultSet.getInt("flags"));
                synonymInfoArrayList.add(synonymInfo);
            }
        }
        if (synonymInfoArrayList.isEmpty()){
            return "";
        }
        ddl.append(DdlRepository.sectionStart(DdlRepository.SECTION_SYNONYM));
        for(int i=0;i<synonymInfoArrayList.size();i++){
            ddl.append(formatSynonymDdl(
                    synonymInfoArrayList.get(i), displaysqlmode)).append("\n\n");
            completed[0] = advanceDatabaseExportProgress(progressCallback, completed);
        }
        ddl.append(DdlRepository.sectionEnd(DdlRepository.SECTION_SYNONYM));
        return ddl.toString();
    }

    /**
     * 输出printDatabase的序列
     * @param connection
     * @param displaysqlmode
     * @param completed
     * @param progressCallback
     * @return
     * @throws SQLException
     */
    private String printDBAll_40_Sequence(Connection connection, boolean displaysqlmode,long[] completed,LongConsumer progressCallback) throws SQLException {
        StringBuilder ddl = new StringBuilder();
        ArrayList<Sequence> sequenceInfoArrayList = new ArrayList<>();
        String sqlstr = """
                SELECT t.owner AS seqowner,t.tabname AS seqname,seq.start_val AS startval, 
                    seq.inc_val AS incval,seq.max_val AS maxval,seq.min_val AS minval, 
                    seq.cycle AS iscycle, seq.cache AS cache,seq.order AS isorder, t.flags  
                FROM systables t, syssequences seq 
                WHERE t.tabid = seq.tabid;
            """;
        try (PreparedStatement preparedStatement = connection.prepareStatement(sqlstr);
             ResultSet resultSet = preparedStatement.executeQuery()) {
            while (resultSet.next()){
                Sequence sequenceInfo = new Sequence(resultSet.getString("seqname"));
                sequenceInfo.setSeqOwner(trim(resultSet.getString("seqowner")));
                sequenceInfo.setStartVal(resultSet.getLong("startval"));
                sequenceInfo.setIncVal(resultSet.getLong("incval"));
                sequenceInfo.setMaxVal(resultSet.getLong("maxval"));
                sequenceInfo.setMinVal(resultSet.getLong("minval"));
                sequenceInfo.setIsCycle(resultSet.getString("iscycle"));
                sequenceInfo.setCache(resultSet.getLong("cache"));
                sequenceInfo.setIsOrder(resultSet.getString("isorder"));
                sequenceInfo.setFlags(resultSet.getInt("flags"));
                sequenceInfo.setSeqSqlMode(resultSet.getInt("flags"));
                sequenceInfoArrayList.add(sequenceInfo);
            }
        }
        if (sequenceInfoArrayList.isEmpty()){
            return "";
        }
        ddl.append(DdlRepository.sectionStart(DdlRepository.SECTION_SEQUENCE));
        for (int i=0;i<sequenceInfoArrayList.size();i++){
            ddl.append(formatSequenceDdl(
                    sequenceInfoArrayList.get(i), displaysqlmode)).append("\n\n");
            completed[0] = advanceDatabaseExportProgress(progressCallback, completed);
        }
        ddl.append(DdlRepository.sectionEnd(DdlRepository.SECTION_SEQUENCE));
        return ddl.toString();
    }

    /**
     * 输出printDatabase的视图
     * @param connection
     * @param displaysqlmode
     * @param completed
     * @param progressCallback
     * @return
     * @throws SQLException
     */
    private String printDBAll_50_View(Connection connection, boolean displaysqlmode,long[] completed,LongConsumer progressCallback) throws SQLException {
        StringBuilder ddl = new StringBuilder();
        ArrayList<View> viewInfoArrayList = new ArrayList<>();
        String sqlstr = """
            select t.tabname as viewname,v.seqno,v.viewtext as viewtext, t.flags 
            from systables t,sysviews v  
            where t.tabid = v.tabid 
            AND t.tabid > (SELECT tabid FROM systables WHERE tabname = ' VERSION') 
            and t.tabtype = 'V' 
            order by t.tabid ASC, v.seqno ASC;
            """;
        String viewname = null;
        String viewtext = null;
        int viewflags = 0;
        try (PreparedStatement preparedStatement = connection.prepareStatement(sqlstr);
             ResultSet resultSet = preparedStatement.executeQuery()) {
            if (resultSet.next()){
                viewname = resultSet.getString("viewname");
                viewtext = appendViewTextChunk(null, resultSet.getString("viewtext"));
                viewflags = resultSet.getInt("flags");
            }
            while (resultSet.next()){
                if (resultSet.getInt("seqno") == 0){
                    View viewInfo = new View(viewname);
                    viewInfo.setViewBody(trim(viewtext));
                    viewInfo.setFlags(viewflags);
                    viewInfo.setViewSqlMode(viewflags);
                    viewInfoArrayList.add(viewInfo);
                    viewname = resultSet.getString("viewname");
                    viewtext = appendViewTextChunk(null, resultSet.getString("viewtext"));
                    viewflags = resultSet.getInt("flags");
                } else {
                    viewtext = appendViewTextChunk(viewtext, resultSet.getString("viewtext"));
                }
            }
        }
        if (viewname != null){
            View viewInfo = new View(viewname);
            viewInfo.setViewBody(trim(viewtext));
            viewInfo.setFlags(viewflags);
            viewInfo.setViewSqlMode(viewflags);
            viewInfoArrayList.add(viewInfo);
        }
        if (viewInfoArrayList.isEmpty()){
            return "";
        }
        ddl.append(DdlRepository.sectionStart(DdlRepository.SECTION_VIEW));
        for (int i=0;i<viewInfoArrayList.size();i++){
            ddl.append(formatViewDdl(
                    viewInfoArrayList.get(i), displaysqlmode)).append("\n");
            completed[0] = advanceDatabaseExportProgress(progressCallback, completed);
        }
        ddl.append(DdlRepository.sectionEnd(DdlRepository.SECTION_VIEW));
        return ddl.toString();
    }

    /**
     * 单独生成 tableid, tablename, columnno, columnname 列表。 索引和外键共用
     * @param connection
     * @return
     * @throws SQLException
     */
    private ArrayList<TableWithColumn> getTableWithColumns(Connection connection) throws SQLException{
        // 单独生成 tableid, tablename, columnno, columnname 列表。 索引和外键共用
        ArrayList<TableWithColumn> tableColumnArrayList = new ArrayList<>();
        String sqlstr = """
            SELECT c.tabid,t.tabname,c.colno,c.colname
            FROM syscolumns c, systables t
            WHERE c.tabid = t.tabid 
            AND c.tabid > (SELECT tabid FROM systables WHERE tabname = ' VERSION')
            ORDER BY c.tabid ASC,colno ASC;
            """;
        try (PreparedStatement preparedStatement = connection.prepareStatement(sqlstr);
             ResultSet resultSet = preparedStatement.executeQuery()) {
            while (resultSet.next()){
                TableWithColumn tableColumn = new TableWithColumn();
                tableColumn.setTableId(resultSet.getInt("tabid"));
                tableColumn.setTableName(resultSet.getString("tabname"));
                tableColumn.setColumnId(resultSet.getInt("colno"));
                tableColumn.setColumnName(resultSet.getString("colname"));
                tableColumnArrayList.add(tableColumn);
            }
        }
        return tableColumnArrayList;
    }

    /**
     * 输出printDatabase的索引
     * TODO：索引分片及存储规则
     * @param connection
     * @param tableColumnArrayList
     * @param displaysqlmode
     * @param completed
     * @param progressCallback
     * @return
     * @throws SQLException
     */
    private String printDBAll_60_Index(Connection connection, ArrayList<TableWithColumn> tableColumnArrayList,
        boolean displaysqlmode,long[] completed,LongConsumer progressCallback) throws SQLException {
        StringBuilder ddl = new StringBuilder();
        // 基于表字段
        ArrayList<Index> indexesArrayList = new ArrayList<>();
        String sqlstr = """
            SELECT i.owner idxowner,i.idxname,t.owner as tabowner, t.tabid, t.tabname, t.tabtype,
                i.idxtype,i.clustered as idxcluster,cast(i.indexkeys AS lvarchar) as indexkeys, t.flags
            FROM sysindices i,systables t
            WHERE i.tabid = t.tabid
            AND i.tabid > (SELECT tabid FROM systables WHERE tabname = ' VERSION')
            AND LEFT(i.idxname,1) != ' '
            ORDER BY i.tabid ASC;   
            """;
        try (PreparedStatement preparedStatement = connection.prepareStatement(sqlstr);
             ResultSet resultSet = preparedStatement.executeQuery()) {
            while (resultSet.next()){
                Index index = new Index(resultSet.getString("idxname"));
                index.setIndexOwner(resultSet.getString("idxowner"));
                index.setTableOwner(resultSet.getString("tabowner"));
                index.setTableName(resultSet.getString("tabname"));
                index.setTableId(resultSet.getInt("tabid"));
                index.setTableType(resultSet.getString("tabtype"));
                index.setIndexType(resultSet.getString("idxtype"));
                index.setIndexCluster(resultSet.getString("idxcluster"));
                index.setIndexCols(resultSet.getString("indexkeys"));
                index.setTableSqlMode(resultSet.getInt("flags"));
                indexesArrayList.add(index);
            }
        }
        if (indexesArrayList.isEmpty()){
            return "";
        }
        ddl.append(DdlRepository.sectionStart(DdlRepository.SECTION_INDEX));

        for (int i=0; i<indexesArrayList.size();i++){
            if(displaysqlmode){
                ddl.append("SET ENVIRONMENT SQLMODE '").append(indexesArrayList.get(i).getTableSqlMode()).append(("';\n"));
            }
            if ("U".equals(indexesArrayList.get(i).getIdxtype())){
                ddl.append("CREATE UNIQUE INDEX ");
            } else if ("C".equals(indexesArrayList.get(i).getIdxtype())){
                ddl.append("CREATE CLUSTER INDEX ");
            } else {
                ddl.append("CREATE INDEX ");
            }
            ddl.append(getName(getIndexNameBySqlMode(indexesArrayList.get(i).getName(), indexesArrayList.get(i).getTableSqlMode()),
                    indexesArrayList.get(i).getTableSqlMode())).append(" ON ");
            ddl.append(getName(indexesArrayList.get(i).getTableName(),indexesArrayList.get(i).getTableSqlMode())).append("(");
            // 索引字段列表
            ddl.append(getKeyCols(connection, 
                                indexesArrayList.get(i).getTableId(), 
                                indexesArrayList.get(i).getCols(), 
                                tableColumnArrayList,
                                indexesArrayList.get(i).getTableSqlMode()));

            ddl.append(");\n");
            completed[0] = advanceDatabaseExportProgress(progressCallback, completed);
        }
        ddl.append(DdlRepository.sectionEnd(DdlRepository.SECTION_INDEX));
        return ddl.toString();
    }

    /**
     * 输出printDatabase的外键
     * @param connection
     * @param tableColumnArrayList
     * @param displaysqlmode
     * @param completed
     * @param progressCallback
     * @return
     * @throws SQLException
     */
    private String printDBAll_70_ForeigenKey(Connection connection, ArrayList<TableWithColumn> tableColumnArrayList,
        boolean displaysqlmode,long[] completed,LongConsumer progressCallback) throws SQLException {
        StringBuilder ddl = new StringBuilder();
        String patternConstraint = "^[cur]\\d+_\\d+";
        ArrayList<ForeignKeyInfo> foreignKeyInfoArrayList = new ArrayList<>();
        String sqlstr = """
            SELECT fk_c.constrname,fk_t.owner AS fkowner, fk_t.tabid AS fktabid, fk_t.tabname AS fktabname, 
                cast(fk_i.indexkeys as lvarchar) AS fk_keys, fk_c.idxname as fkidxname, pk_t.owner AS pkowner, 
                pk_t.tabid AS pktabid, pk_t.tabname AS pktabname, cast(pk_i.indexkeys as lvarchar) AS pk_keys,
                pk_i.idxname as pkidxname, obj.state, fk_t.flags,
                fk_r.updrule, fk_r.delrule
            FROM sysconstraints fk_c, systables fk_t, sysindices fk_i,sysreferences fk_r,
                 sysconstraints pk_c, systables pk_t, sysindices pk_i,sysobjstate obj
            WHERE fk_c.tabid = fk_t.tabid
            AND fk_c.constrname = obj.name
            AND obj.objtype = 'C'
            AND fk_c.constrtype = 'R'
            AND fk_c.idxname = fk_i.idxname
            AND fk_c.constrid = fk_r.constrid
            AND fk_r.PRIMARY = pk_c.constrid
            AND pk_c.tabid = pk_t.tabid
            AND pk_c.idxname = pk_i.idxname
            ORDER BY fk_t.tabid ASC; 
            """;
        try (PreparedStatement preparedStatement = connection.prepareStatement(sqlstr);
             ResultSet resultSet = preparedStatement.executeQuery()) {
            while (resultSet.next()) {
                ForeignKeyInfo foreignKeyInfo = new ForeignKeyInfo();
                foreignKeyInfo.setFkName(normalizeForeignKeyName(resultSet.getString("constrname")));
                foreignKeyInfo.setFkOwner(resultSet.getString("fkowner"));
                foreignKeyInfo.setFkTabid(resultSet.getInt("fktabid"));
                foreignKeyInfo.setFkTabname(resultSet.getString("fktabname"));
                foreignKeyInfo.setFkCols(resultSet.getString("fk_keys"));
                foreignKeyInfo.setFkIdxName(resultSet.getString("fkidxname"));
                foreignKeyInfo.setPkOwner(resultSet.getString("pkowner"));
                foreignKeyInfo.setPkTabid(resultSet.getInt("pktabid"));
                foreignKeyInfo.setPkTabname(resultSet.getString("pktabname"));
                foreignKeyInfo.setPkCols(resultSet.getString("pk_keys"));
                foreignKeyInfo.setPkIdxName(resultSet.getString("pkidxname"));
                foreignKeyInfo.setUpdateRule(resultSet.getString("updrule"));
                foreignKeyInfo.setDeleteRule(resultSet.getString("delrule"));
                foreignKeyInfo.setIsdisabled(("D".equals(resultSet.getString("state")))?true:false);
                foreignKeyInfo.setFlags(resultSet.getInt("flags"));
                foreignKeyInfo.setForeignKeySqlMode(resultSet.getInt("flags"));
                foreignKeyInfoArrayList.add(foreignKeyInfo);
            }
        }
        if (foreignKeyInfoArrayList.isEmpty()){
            return "";
        }
        ddl.append(DdlRepository.sectionStart(DdlRepository.SECTION_FOREIGN_KEY));
        for (int i=0;i<foreignKeyInfoArrayList.size();i++){
            if (displaysqlmode){
                ddl.append("SET ENVIRONMENT SQLMODE '");
                ddl.append(foreignKeyInfoArrayList.get(i).getForeignKeyModeFunc()).append("';\n");
            }
            ddl.append("ALTER TABLE ").append(getName(foreignKeyInfoArrayList.get(i).getFkTabname()));
            ddl.append(" ADD ");
            String foreignKeySqlMode = foreignKeyInfoArrayList.get(i).getForeignKeyModeFunc();
            String foreignKeyName = foreignKeyInfoArrayList.get(i).getFkName();
            boolean internalName = Pattern.matches(patternConstraint, foreignKeyName);
            if ("Oracle".equals(foreignKeySqlMode)){
                if (!internalName){
                    ddl.append("CONSTRAINT ").append(foreignKeyName);
                }
                ddl.append(" FOREIGN KEY(");
            } else if ("MySQL".equals(foreignKeySqlMode)) {
                if (!internalName) {
                    ddl.append("CONSTRAINT ").append(getName(foreignKeyName, foreignKeySqlMode)).append(" ");
                }
                ddl.append("FOREIGN KEY(");
            } else {
                ddl.append("CONSTRAINT FOREIGN KEY(");
            }
            // 外键的字段列表
            ddl.append(getKeyCols(connection,
                                    foreignKeyInfoArrayList.get(i).getFkTabid(),
                                    foreignKeyInfoArrayList.get(i).getFkCols(),
                                    tableColumnArrayList,
                                    foreignKeyInfoArrayList.get(i).getforeignKeySqlMode()
                                ));
            
            ddl.append(") REFERENCES ").append(getName(foreignKeyInfoArrayList.get(i).getPkTabname())).append("(");
            // 参考的主键字段列表
            ddl.append(getKeyCols(connection,
                                    foreignKeyInfoArrayList.get(i).getPkTabid(),
                                    foreignKeyInfoArrayList.get(i).getPkCols(),
                                    tableColumnArrayList,
                                    foreignKeyInfoArrayList.get(i).getforeignKeySqlMode()
                                ));

            ddl.append(")");
            appendForeignKeyRules(ddl, foreignKeyInfoArrayList.get(i));
            if ("GBase".equals(foreignKeyInfoArrayList.get(i).getForeignKeyModeFunc())){
                if (!Pattern.matches(patternConstraint,foreignKeyInfoArrayList.get(i).getFkName())){
                    ddl.append(" CONSTRAINT ").append(foreignKeyInfoArrayList.get(i).getFkName());
                }
            }
            ddl.append(";\n");
            // TODO: 禁用约束的语句是否需要区分模式
            if (foreignKeyInfoArrayList.get(i).isIsdisabled()){
                ddl.append("SET CONSTRAINTS ").append(getName(foreignKeyInfoArrayList.get(i).getPkTabname()));
                ddl.append(" DISABLED;\n");
            }
            completed[0] = advanceDatabaseExportProgress(progressCallback, completed);
        }
        ddl.append(DdlRepository.sectionEnd(DdlRepository.SECTION_FOREIGN_KEY));
        return ddl.toString();
    }

    /**
     * 输出printDatabase的触发器
     * @param connection
     * @param displaysqlmode
     * @param completed
     * @param progressCallback
     * @return
     * @throws SQLException
     */
    private String printDBAll_80_Trigger(Connection connection,boolean displaysqlmode,long[] completed,LongConsumer progressCallback) throws SQLException {
        StringBuilder ddl = new StringBuilder();
        ArrayList<Trigger> trigArrayList = new ArrayList<>();
        String sqlstr = """
            SELECT tri.trigid,tri.trigname,tri.mode as trigmode,bdy.seqno as segno,bdy.data as trigbody, obj.state
            FROM systriggers tri, systrigbody bdy, sysobjstate obj
            WHERE tri.trigid = bdy.trigid
            AND tri.trigname = obj.name
            AND obj.objtype = 'T'
            AND (   bdy.datakey = CASE WHEN tri.mode = 'O' THEN 'P' ELSE 'A' END 
                 OR bdy.datakey = CASE WHEN tri.mode = 'O' THEN 'P' ELSE 'D' END
            )
            ORDER BY tri.trigid ASC, bdy.datakey DESC,bdy.seqno ASC;    
            """;
        String trigName = null;
        String trigBoday = null;
        String trigMode = null;
        boolean trigDisabled = false;
        int trigId = 0;
        try (PreparedStatement preparedStatement = connection.prepareStatement(sqlstr);
             ResultSet resultSet = preparedStatement.executeQuery()) {
            while (resultSet.next()){
                int currentTrigId = resultSet.getInt("trigid");
                String bodyPart = rtrimascii0(resultSet.getString("trigbody"));
                if (trigId == 0){
                    trigId = currentTrigId;
                    trigName = resultSet.getString("trigname");
                    trigMode = resultSet.getString("trigmode");
                    trigBoday = bodyPart == null ? "" : bodyPart;
                    trigDisabled = "D".equals(resultSet.getString("state"));
                } else if (currentTrigId == trigId){
                    if (bodyPart != null) {
                        trigBoday = trigBoday + bodyPart;
                    }
                } else {
                    Trigger trigger = new Trigger(trigName);
                    trigger.setTriggerMode(trigMode);
                    trigger.setTriggerBody(trigBoday);
                    trigger.setIsdisabled(trigDisabled);
                    trigArrayList.add(trigger);
                    trigId = currentTrigId;
                    trigName = resultSet.getString("trigname");
                    trigMode = resultSet.getString("trigmode");
                    trigBoday = bodyPart == null ? "" : bodyPart;
                    trigDisabled = "D".equals(resultSet.getString("state"));
                }
            }
        }
        if (trigId > 0){
            Trigger trigger = new Trigger(trigName);
            trigger.setTriggerMode(trigMode);
            trigger.setTriggerBody(trigBoday);
            trigger.setIsdisabled(trigDisabled);
            trigArrayList.add(trigger);
        }
        if (trigArrayList.isEmpty()){
            return "";
        }
        ddl.append(DdlRepository.sectionStart(DdlRepository.SECTION_TRIGGER));
        for (int i=0;i<trigArrayList.size();i++){
            ddl.append(formatTriggerDdl(
                    trigArrayList.get(i), displaysqlmode)).append("\n");
            completed[0] = advanceDatabaseExportProgress(progressCallback, completed);
        }
        ddl.append(DdlRepository.sectionEnd(DdlRepository.SECTION_TRIGGER));
        return ddl.toString();
    }

    @Override
    public DatabaseDdlParts exportDatabaseDdlParts(Connection connection,
                                                   String databasename,
                                                   LongConsumer progressCallback) throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(connection,
                () -> exportDatabaseDdlPartsInternal(connection, databasename, progressCallback));
    }

    private DatabaseDdlParts exportDatabaseDdlPartsInternal(Connection connection,
                                                             String databasename,
                                                             LongConsumer progressCallback) throws SQLException {
        // 数据前放 type 和建表语句（type 在建表前），数据导入后再创建其余对象。
        // 这样例程、包、视图和触发器不会进入外键拆分器。
        StringBuilder preDataDdl = new StringBuilder();
        StringBuilder postDataDdl = new StringBuilder();
        String preDatabase = getActiveDbname(connection);
        String productversion = getDataBaseProductVersion(connection);
        int dbVersion = getDataBaseProductVersionNumber(connection);
        boolean displaysqlmode = displaySqlMode(dbVersion);
        boolean switchedDatabase = ! databasename.equals(preDatabase);
        Throwable pending = null;
        long[] completed = new long[1];

        // 00，输出头部信息
        preDataDdl.append(printDBAll_00_Header(databasename,productversion));

        try {
            // 变更激活库为当前
            if (switchedDatabase){
                setActiveDbname(connection,databasename);
            }
            // 05, 导出类型，表字段可能引用自定义类型，需在建表之前创建
            preDataDdl.append(printDBAll_05_Type(connection, displaysqlmode, completed, progressCallback));

            // 20, 导出表结构（由作用域方法临时切换为 GBase 模式并恢复）
            preDataDdl.append(printDBAll_20_Table(connection, displaysqlmode, completed, progressCallback));

            // 除表以外的 DDL 全部放到数据之后，并保持“基础对象 → 视图”的依赖顺序。
            postDataDdl.append(printDBAll_40_Sequence(connection,displaysqlmode,completed,progressCallback));
            postDataDdl.append(printDBAll_30_Synonym(connection,displaysqlmode,completed,progressCallback));
            postDataDdl.append(printDBAll_10_Routines(connection,"f",displaysqlmode,completed,progressCallback));
            postDataDdl.append(printDBAll_10_Routines(connection,"t",displaysqlmode,completed,progressCallback));
            postDataDdl.append(printDBAll_90_Package(connection,displaysqlmode,completed,progressCallback));
            // 视图依赖表、序列和例程，放在它们之后。
            postDataDdl.append(printDBAll_50_View(connection,displaysqlmode,completed,progressCallback));

            // 60（索引）和70（外键）共用，字段列表。数据导入可在此之前。
            ArrayList<TableWithColumn> tableColumnArrayList = getTableWithColumns(connection);
            // 60，索引，需要字段列表
            postDataDdl.append(printDBAll_60_Index(connection,tableColumnArrayList,displaysqlmode,completed,progressCallback));
            // 70，外键，需要字段列表
            postDataDdl.append(printDBAll_70_ForeigenKey(connection,tableColumnArrayList,displaysqlmode,completed,progressCallback));
            // 80，触发器
            postDataDdl.append(printDBAll_80_Trigger(connection,displaysqlmode,completed,progressCallback));     

            return new DatabaseDdlParts(preDataDdl.toString(), postDataDdl.toString());
        } catch (SQLException e) {
            pending = e;
            throw e;
        } catch (RuntimeException e) {
            pending = e;
            throw e;
        } catch (Error e) {
            pending = e;
            throw e;
        } finally {
            if (switchedDatabase){
                try {
                    setActiveDbname(connection,preDatabase);
                } catch (SQLException restoreException) {
                    log.error("Exception caught and handled by fallback (no rethrow)", restoreException);
                    if (pending != null){
                        pending.addSuppressed(restoreException);
                    } else {
                        throw restoreException;
                    }
                }
            }
        }
    }

    @Override
    public String printDatabase(Connection connection,String databasename, LongConsumer progressCallback) throws SQLException {
        DatabaseDdlParts ddlParts = exportDatabaseDdlParts(connection, databasename, progressCallback);
        return ddlParts.getPreDataSql() + ddlParts.getPostDataSql();
    }

    private static long queryCount(SqlRunner runner, String sql) throws SQLException {
        Long value = runner.queryOne(sql, List.of(), rs -> rs.getLong(1));
        return value == null ? 0 : value;
    }

    private static long advanceDatabaseExportProgress(LongConsumer progressCallback, long[] completed) {
        throwIfCancelled();
        long next = completed[0] + 1;
        if (progressCallback != null) {
            progressCallback.accept(next);
        }
        throwIfCancelled();
        return next;
    }

    private static void throwIfCancelled() {
        if (Thread.currentThread().isInterrupted()) {
            throw new CancellationException("Database DDL export cancelled");
        }
    }

    /**
     * 生成建表语句的extent块信息
     * @param connection
     * @param tableInfo
     * @return
     * @throws SQLException
     */
    @Deprecated
    private static String buildTableSqlExtent(Connection connection,Table tableInfo) throws SQLException {
        StringBuilder ddl = new StringBuilder();
        ArrayList<FragmentInfo> tableFragmentInfoArrayList = getTableFragmentInfo(connection,tableInfo.getName());
        // 分片规则，Exprtext 的结果可能不对。
        if (tableFragmentInfoArrayList.size() > 0) {
            ddl.append(buildFragmentString(tableFragmentInfoArrayList));
        }

        // 全局临时表级别
        if ("".equals(tableInfo.getTableGlobalTemporary())){
            ddl.append("\n");
        } else {
            ddl.append("\n").append(tableInfo.getTableGlobalTemporaryLevel()).append(" ");
        }
        ddl.append(";\n");

        return ddl.toString();
    }

    /**
     * 生成外部表的存储定义部分
     * @param connection
     * @param tableInfo
     * @return
     * @throws SQLException
     */
    @Deprecated
    private static String buildExtTableSql(Connection connection, Table tableInfo) throws SQLException {
        ExtTableInfo extTableInfo = getExtTableInfo(connection,tableInfo.getName());
        ArrayList<ExtTableDfiles> extTableDfilesArrayList = getExtTableDfiles(connection,tableInfo.getName());
        if (extTableInfo==null){
            return ";";
        }
        StringBuilder ddl = new StringBuilder();
        ddl.append("\nUSING ( \n  DATAFILES(\n");
        // DATAFILE
        for(int i=0;i<extTableInfo.getNumDfiles();i++){
            ddl.append("    '").append(trim(extTableDfilesArrayList.get(i).getDataFile()));
            if (extTableDfilesArrayList.get(i).getBlobDir() != null && ! "".equals(trim(extTableDfilesArrayList.get(i).getBlobDir()))){
                ddl.append(";BLOBDIR:").append(trim(extTableDfilesArrayList.get(i).getBlobDir()));
            }
            if (extTableDfilesArrayList.get(i).getClobDir() != null && ! "".equals(trim(extTableDfilesArrayList.get(i).getClobDir()))){
                ddl.append(";CLOBDIR:").append(trim(extTableDfilesArrayList.get(i).getClobDir()));
            }
            // 是否最后一行
            if(i==(extTableInfo.getNumDfiles()-1)){
                ddl.append("'\n  ),\n");
            } else {
                ddl.append("',\n");
            }
        }

        // FORMAT
        if ("D".equals(extTableInfo.getFormatType())){
            ddl.append("  FORMAT 'DELIMITED',\n");
        } else if ("F".equals(extTableInfo.getFormatType())){
            ddl.append("  FORMAT 'FIXED',\n");
        } else if ("I".equals(extTableInfo.getFormatType())){
            ddl.append("  FORMAT 'GBASEDBT',\n");           // gbasedbt or informix
        }
        // DELIMITER
        if (extTableInfo.getFieldDelimiter() != null){
            ddl.append("  DELIMITER '").append(extTableInfo.getFieldDelimiter()).append("',\n");
        }
        // RECORDEND
        if (extTableInfo.getRecordDelimiter() != null){
            ddl.append("  RECORDEND '").append(extTableInfo.getRecordDelimiter()).append("',\n");
        }
        // DBDATE
        if (extTableInfo.getDateFormat() != null){
            ddl.append("  DBDATE '").append(trim(extTableInfo.getDateFormat())).append("',\n");
        }
        // DBMONEY
        if (extTableInfo.getMoneyFormat() != null){
            ddl.append("  DBMONEY '").append(trim(extTableInfo.getMoneyFormat())).append("',\n");
        }
        // MAXERRORS
        if (extTableInfo.getMaxErrors() != -1 ){
            ddl.append("  MAXERRORS ").append(extTableInfo.getMaxErrors()).append(",\n");
        }
        // REJECTFILE
        if (extTableInfo.getRejectFile() != null){
            ddl.append("  REJECTFILE '").append(trim(extTableInfo.getRejectFile())).append("',\n");
        }
        // flags
        if ((extTableInfo.getFlags() & 4) == 4){
            ddl.append("  DELUXE,\n");
        } else if((extTableInfo.getFlags() & 8) == 8){
            ddl.append("  EXPRESS,\n");
        }
        if ((extTableInfo.getFlags() & 2) == 2){
            ddl.append("  ESCAPE ON\n);");
        } else {
            ddl.append("  ESCAPE OFF\n);");
        }

        return ddl.toString();
    }

    /**
     * 生成建表语句的 create table 字段部分
     * @param connection
     * @param tableInfo
     * @return
     * @throws SQLException
     */
    @Deprecated
    private static String buildTableSql(Connection connection, Table tableInfo, boolean displaysqlmode) throws SQLException {
        String parttern_constraint = "^[cur]\\d+_\\d+";              // u=unique,r=reference,c=check
        String sqlmode = tableInfo.getTableSqlMode();
        StringBuilder ddl = new StringBuilder();
        if (displaysqlmode){
            ddl.append("SET ENVIRONMENT SQLMODE '").append(sqlmode).append("';\n");
        }
        ddl.append("CREATE ");
        // global temporary
        if (! "".equals(tableInfo.getTableGlobalTemporary())){
            ddl.append(tableInfo.getTableGlobalTemporary()).append(" ");
        }
        // external & raw
        ddl.append(tableInfo.getTableFlag()).append("TABLE ");

        ddl.append(getName(tableInfo.getName(),sqlmode)).append(" (\n");

        ArrayList<CheckInfo> checkInfoArrayList = getCheck(connection,tableInfo.getName());
        ArrayList<ColumnsInfo> columnsInfoArrayList = getColInfo(connection,tableInfo);
        ArrayList<PrimaryKeyInfo> primaryKeyInfoArrayList = getPrimarykey(connection,columnsInfoArrayList,tableInfo.getName(),sqlmode);

        // 按顺序处理各个类型
        for (int i=0;i<columnsInfoArrayList.size();i++){
            // 字段名
            ddl.append("  ").append(getName(columnsInfoArrayList.get(i).getColName(),sqlmode));
            // 字段类型
            ddl.append(" ").append(getColTypeName(columnsInfoArrayList.get(i).getColType(),
                columnsInfoArrayList.get(i).getColLength()));            
            // 默认值，依据ColDefType处理
            if ("G".equals(columnsInfoArrayList.get(i).getColDefType())) {
                ddl.append(" GENERATED ALWAYS AS (")
                        .append(columnsInfoArrayList.get(i).getRawColDef() == null
                                ? "NULL"
                                : columnsInfoArrayList.get(i).getRawColDef().trim())
                        .append(")");
            } else if (columnsInfoArrayList.get(i).getColDefType() != null){
                ddl.append(" DEFAULT ").append(getDefaults(columnsInfoArrayList.get(i).getColType(),
                    columnsInfoArrayList.get(i).getColDefType(),
                    columnsInfoArrayList.get(i).getRawColDef(), sqlmode));
            }
            // 是否为 NOT NULL
            if (! columnsInfoArrayList.get(i).isIsNullable()){
                ddl.append(" NOT NULL");
            }
            if ("MySQL".equalsIgnoreCase(sqlmode)
                    && columnsInfoArrayList.get(i).isOnUpdateCurrentTimestamp()) {
                ddl.append(" ON UPDATE CURRENT_TIMESTAMP");
            }
            // 非最后一个字段，后面加上 ,\n
            if (i<columnsInfoArrayList.size()-1){
                ddl.append(",\n");
            }
        }
        // 检查约束
        if (checkInfoArrayList.size() > 0){
            String tmp_keyName = "";
            for(int i=0;i<checkInfoArrayList.size();i++){  
                ddl.append(",\n ");
                tmp_keyName = checkInfoArrayList.get(i).getConstrName();  
                if ("Oracle".equalsIgnoreCase(sqlmode)){
                    if (!Pattern.matches(parttern_constraint,tmp_keyName)){
                        ddl.append(" CONSTRAINT ").append(getName(tmp_keyName,sqlmode));
                    }
                    ddl.append(" CHECK ").append(checkInfoArrayList.get(i).getCheckText());
                } else if ("MySQL".equalsIgnoreCase(sqlmode)){
                    if (!Pattern.matches(parttern_constraint,tmp_keyName)){
                        ddl.append(" CONSTRAINT ").append(getName(getIndexNameBySqlMode(tmp_keyName,sqlmode),sqlmode));
                    }
                    ddl.append(" CHECK ").append(checkInfoArrayList.get(i).getCheckText());
                } else {                                            // default GBase模式
                    ddl.append(" CHECK ").append(checkInfoArrayList.get(i).getCheckText());
                    if (!Pattern.matches(parttern_constraint, tmp_keyName)) {
                        ddl.append(" CONSTRAINT ").append(getName(tmp_keyName,sqlmode));
                    }
                }
            }
        }
        // 主键约束及唯一约束
        if (primaryKeyInfoArrayList.size() > 0){
            String tmp_keyName = "";
            for(int i=0;i<primaryKeyInfoArrayList.size();i++){  
                tmp_keyName =  primaryKeyInfoArrayList.get(i).getConstrName();
                ddl.append(",\n ");         
                if ("Oracle".equalsIgnoreCase(sqlmode)){            // Oracle模式下，constraint在前
                    if (!Pattern.matches(parttern_constraint, tmp_keyName)) {
                        ddl.append(" CONSTRAINT ").append(getName(tmp_keyName,sqlmode));
                    }
                    if ("P".equals(primaryKeyInfoArrayList.get(i).getConstrType())) {
                        ddl.append(" PRIMARY KEY(");
                    } else if ("U".equals(primaryKeyInfoArrayList.get(i).getConstrType())) {
                        ddl.append(" UNIQUE(");
                    }
                    ddl.append(primaryKeyInfoArrayList.get(i).getIdxCols()).append(")");
                } else if ("MySQL".equalsIgnoreCase(sqlmode)) {     // MySQL模式下，不需要constraint :  primary key CONS_NAME () 
                    if ("P".equals(primaryKeyInfoArrayList.get(i).getConstrType())) {
                        ddl.append(" PRIMARY KEY ");
                    } else if ("K".equals(primaryKeyInfoArrayList.get(i).getConstrType())) {
                        ddl.append(" KEY ");
                    } else if ("Q".equals(primaryKeyInfoArrayList.get(i).getConstrType())) {
                        ddl.append(" UNIQUE KEY ");
                    }
                    if (!Pattern.matches(parttern_constraint, tmp_keyName)){
                        ddl.append(getName(getIndexNameBySqlMode(tmp_keyName,sqlmode),sqlmode));
                    }
                    ddl.append(" (").append(primaryKeyInfoArrayList.get(i).getIdxCols()).append(")");
                } else {                                            // default GBase模式
                    if ("P".equals(primaryKeyInfoArrayList.get(i).getConstrType())) {
                        ddl.append(" PRIMARY KEY(");
                    } else if ("U".equals(primaryKeyInfoArrayList.get(i).getConstrType())) {
                        ddl.append(" UNIQUE(");
                    }
                    ddl.append(primaryKeyInfoArrayList.get(i).getIdxCols()).append(")");
                    if (!Pattern.matches(parttern_constraint,tmp_keyName)) {
                        ddl.append(" CONSTRAINT ").append(getName(tmp_keyName,sqlmode));
                    }
                }
            }
        }
        ddl.append("\n) ");
        return ddl.toString();
    }

    /**
     * 获取主键索引信息
     * @param connection
     * @param arrayList
     * @param tablename
     * @param delimident
     * @return
     * @throws SQLException
     */
    @Deprecated
    private static ArrayList<PrimaryKeyInfo> getPrimarykey(Connection connection,ArrayList<ColumnsInfo> arrayList,String tablename, String sqlmode) throws SQLException {
        ArrayList<PrimaryKeyInfo> primaryKeyArrayList = new ArrayList<>();
        String sqlstr = """
            SELECT con.constrname,con.constrtype,idx.indexkeys::lvarchar as idxcols 
            FROM sysconstraints con, sysindices idx, systables t 
            WHERE con.idxname = idx.idxname 
            AND con.tabid = t.tabid 
            AND t.tabname = ? 
            AND con.constrtype in ('P','U')
            AND LEFT(con.constrname,1) != ' ';
            """;
        try (PreparedStatement preparedStatement = connection.prepareStatement(sqlstr)) {
            preparedStatement.setString(1,tablename);
            try (ResultSet resultSet = preparedStatement.executeQuery()) {
                while (resultSet.next()){
                    PrimaryKeyInfo primaryKeyInfo = new PrimaryKeyInfo();
                    primaryKeyInfo.setIdxCols(getIdxCols(connection, resultSet.getString("idxcols"),getColNameListByColumnsInfo(arrayList),sqlmode));
                    primaryKeyInfo.setConstrName(resultSet.getString("constrname"));
                    primaryKeyInfo.setConstrType(resultSet.getString("constrtype"));
                    primaryKeyArrayList.add(primaryKeyInfo);
                }
            }
        }
        return primaryKeyArrayList;
    }

    //added by L3 20260124
    @Override
    public String printPackage(Connection connection, String procname) throws Exception {
        return Gbase8sSqlexeRepository.executeInGbaseModeEx(connection,
                () -> printPackageInternal(connection, procname));
    }

    private String printPackageInternal(Connection connection, String procname) throws SQLException {
        StringBuilder packageString = new StringBuilder();
        SqlRunner runner = new SqlRunner(connection, DEFAULT_QUERY_TIMEOUT_SECONDS);

        //data字段是nchar(256),可能存在空白区域没有空格填充，导致查询出来的数据无法正常解析，使用substr截取目前看没有问题
        //preparedStatement = connection.prepareStatement("select b.procid,substr(b.data,0,length(b.data)) from sysprocedures p, sysprocbody b where p.procid = b.procid and p.mode='O' and retsize=0 and datakey='T' and p.procname=? order by b.procid,b.seqno");
        List<String[]> rows = runner.query(
                """
                select b.procid,b.data
                from sysprocedures p, sysprocbody b
                where p.procid = b.procid
                and p.mode='O'
                and retsize=0
                and datakey='T'
                and p.procname=?
                order by b.procid,b.seqno
                """,
                List.of(procname),
                rs -> new String[]{String.valueOf(rs.getInt(1)), rs.getString(2)}
        );
        int lastProcId = 0;
        int prevProcId = 0;
        for (String[] row : rows){
            lastProcId = Integer.parseInt(row[0]);
            if (prevProcId == 0) {
                prevProcId = lastProcId;
            }
            if (prevProcId != lastProcId) {  //包头与包体之间增加执行
                packageString.append("\n/\n");
            }
            packageString.append(row[1].replaceAll("\u0000", ""));
            prevProcId = lastProcId;
        }
        packageString.append("\n/\n");

        return packageString.toString();
    }

}
