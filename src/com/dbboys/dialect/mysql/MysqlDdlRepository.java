package com.dbboys.dialect.mysql;

import com.dbboys.core.DdlRepository;
import com.dbboys.dialect.common.MysqlDdlSupport;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.function.LongConsumer;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


public final class MysqlDdlRepository implements DdlRepository {
    private static final Logger log = LogManager.getLogger(MysqlDdlRepository.class);

    @Override
    public long countDatabaseExportItems(Connection conn, String databaseName) throws SQLException {
        String db = currentDatabase(conn, databaseName);
        return count(conn, "select count(*) from information_schema.tables where table_schema = ?", db)
                + count(conn, "select count(*) from information_schema.routines where routine_schema = ?", db)
                + count(conn, "select count(*) from information_schema.triggers where trigger_schema = ?", db);
    }

    @Override
    public String printDatabase(Connection conn, String databaseName) throws SQLException {
        return printDatabase(conn, databaseName, null);
    }

    @Override
    public String printDatabase(Connection conn, String databaseName, LongConsumer progressCallback) throws SQLException {
        DdlRepository.DatabaseDdlParts parts = exportDatabaseDdlParts(conn, databaseName, progressCallback);
        if (parts.getPostDataSql().isBlank()) {
            return parts.getPreDataSql();
        }
        return parts.getPreDataSql() + "\n\n" + parts.getPostDataSql();
    }

    /** 表/视图/例程在数据前；外键由公共拆分器后移，触发器直接写入 post-data。 */
    @Override
    public DdlRepository.DatabaseDdlParts exportDatabaseDdlParts(
            Connection conn, String databaseName, LongConsumer progressCallback) throws SQLException {
        StringBuilder pre = new StringBuilder();
        StringBuilder post = new StringBuilder();
        streamDatabaseDdlParts(conn, databaseName,
                com.dbboys.core.DdlSink.of(pre), com.dbboys.core.DdlSink.of(post), progressCallback);
        return new DdlRepository.DatabaseDdlParts(pre.toString(), post.toString());
    }

    /** 流式版：逐对象写 sink，内存峰值降为单对象 DDL；全程复用传入的同一个连接。 */
    @Override
    public void streamDatabaseDdlParts(Connection conn, String databaseName,
                                       com.dbboys.core.DdlSink pre, com.dbboys.core.DdlSink post,
                                       LongConsumer progressCallback) throws SQLException {
        String db = currentDatabase(conn, databaseName);
        long completed = 0;

        // 第一个 SQL：表 → 视图 → 函数 → 存储过程
        // （MySQL 无类型/序列/同义词/包，不输出对应分节）
        List<String> tables = objectNames(conn, db, "BASE TABLE");
        if (!tables.isEmpty()) {
            pre.append(DdlRepository.sectionStart(DdlRepository.SECTION_TABLE));
            pre.append("\n");
            for (String table : tables) {
                pre.append(printTable(conn, qualified(db, table)));
                pre.append("\n\n");
                completed = notifyProgress(progressCallback, completed);
            }
            pre.append(DdlRepository.sectionEnd(DdlRepository.SECTION_TABLE));
        }
        List<String> functions = routineNames(conn, db, "FUNCTION");
        if (!functions.isEmpty()) {
            pre.append(DdlRepository.sectionStart(DdlRepository.SECTION_FUNCTION));
            pre.append("\n");
            for (String routine : functions) {
                pre.append(printFunction(conn, qualified(db, routine)));
                pre.append("\n\n");
                completed = notifyProgress(progressCallback, completed);
            }
            pre.append(DdlRepository.sectionEnd(DdlRepository.SECTION_FUNCTION));
        }
        List<String> procedures = routineNames(conn, db, "PROCEDURE");
        if (!procedures.isEmpty()) {
            pre.append(DdlRepository.sectionStart(DdlRepository.SECTION_PROCEDURE));
            pre.append("\n");
            for (String routine : procedures) {
                pre.append(printProcedure(conn, qualified(db, routine)));
                pre.append("\n\n");
                completed = notifyProgress(progressCallback, completed);
            }
            pre.append(DdlRepository.sectionEnd(DdlRepository.SECTION_PROCEDURE));
        }
        List<String> views = objectNames(conn, db, "VIEW");
        if (!views.isEmpty()) {
            pre.append(DdlRepository.sectionStart(DdlRepository.SECTION_VIEW));
            pre.append("\n");
            for (String view : views) {
                pre.append(printView(conn, qualified(db, view)));
                pre.append("\n\n");
                completed = notifyProgress(progressCallback, completed);
            }
            pre.append(DdlRepository.sectionEnd(DdlRepository.SECTION_VIEW));
        }

        // 第二个 SQL：外键（由外键拆分器从建表语句剥离）→ 触发器
        // MySQL 索引内嵌于 SHOW CREATE TABLE，无独立索引分节
        List<String> triggers = triggerNames(conn, db);
        if (!triggers.isEmpty()) {
            post.append(DdlRepository.sectionStart(DdlRepository.SECTION_TRIGGER));
            post.append("\n");
            for (String trigger : triggers) {
                post.append(printTrigger(conn, qualified(db, trigger)));
                post.append("\n\n");
                completed = notifyProgress(progressCallback, completed);
            }
            post.append(DdlRepository.sectionEnd(DdlRepository.SECTION_TRIGGER));
        }
    }

    @Override
    public String printTable(Connection conn, String objectName) throws SQLException {
        String ddl = showCreate(conn, "SHOW CREATE TABLE " + qualifiedIdentifier(conn, objectName), "Create Table");
        return withSemicolon(ddl);
    }

    @Override
    public String printTableWithDependencies(Connection conn, String objectName) throws SQLException {
        List<String> parts = splitName(objectName);
        String db;
        String table;
        if (parts.size() >= 2) {
            db = normalizeIdentifier(parts.get(parts.size() - 2));
            table = normalizeIdentifier(parts.get(parts.size() - 1));
        } else {
            db = currentDatabase(conn, null);
            table = normalizeIdentifier(objectName);
        }
        StringBuilder ddl = new StringBuilder(printTable(conn, objectName));
        List<String> triggers = triggerNamesForTable(conn, db, table);
        if (!triggers.isEmpty()) {
            ddl.append("\n\n");
            for (String trigger : triggers) {
                ddl.append(printTrigger(conn, qualified(db, trigger))).append("\n\n");
            }
        }
        return ddl.toString();
    }

    /** 单表导出 SQL 脚本：索引/外键保留在建表语句内联，触发器延后到 INSERT 后并复位 DELIMITER。 */
    @Override
    public TableDdlParts printTableDdlParts(Connection conn, String objectName) throws SQLException {
        List<String> parts = splitName(objectName);
        String db;
        String table;
        if (parts.size() >= 2) {
            db = normalizeIdentifier(parts.get(parts.size() - 2));
            table = normalizeIdentifier(parts.get(parts.size() - 1));
        } else {
            db = currentDatabase(conn, null);
            table = normalizeIdentifier(objectName);
        }
        String pre = printTable(conn, objectName);
        List<String> triggerNames = triggerNamesForTable(conn, db, table);
        if (triggerNames.isEmpty()) {
            return new TableDdlParts(pre, "");
        }
        StringBuilder post = new StringBuilder();
        for (String trigger : triggerNames) {
            if (post.length() > 0) {
                post.append("\n\n");
            }
            post.append(printTrigger(conn, qualified(db, trigger)).stripTrailing());
        }
        post.append("\nDELIMITER ;");
        return new TableDdlParts(pre, post.toString());
    }

    @Override
    public String printView(Connection conn, String objectName) throws SQLException {
        String ddl = showCreate(conn, "SHOW CREATE VIEW " + qualifiedIdentifier(conn, objectName), "Create View");
        return withSemicolon(ddl);
    }

    @Override
    public String printIndex(Connection conn, String objectName) throws SQLException {
        MysqlMetadataRepository metadata = new MysqlMetadataRepository();
        var index = metadata.getIndex(conn, currentDatabase(conn, null), objectName);
        if (index.getTabname() == null || index.getTabname().isBlank()) {
            return "-- Index DDL requires table name: " + objectName;
        }
        return printTable(conn, qualified(index.getDatabase(), index.getTabname()));
    }

    @Override
    public String printSequence(Connection conn, String objectName) {
        return "-- MySQL does not support standalone sequences in this dialect.";
    }

    @Override
    public String printSynonym(Connection conn, String objectName) {
        return "-- MySQL does not support synonyms.";
    }

    @Override
    public String printFunction(Connection conn, String objectName) throws SQLException {
        String ddl = showCreate(conn, "SHOW CREATE FUNCTION " + qualifiedIdentifier(conn, objectName), "Create Function");
        return MysqlDdlSupport.wrapDelimiterBlock(MysqlDdlSupport.removeDefiner(ddl));
    }

    @Override
    public String printProcedure(Connection conn, String objectName) throws SQLException {
        String ddl = showCreate(conn, "SHOW CREATE PROCEDURE " + qualifiedIdentifier(conn, objectName), "Create Procedure");
        return MysqlDdlSupport.wrapDelimiterBlock(MysqlDdlSupport.removeDefiner(ddl));
    }

    @Override
    public String printTrigger(Connection conn, String objectName) throws SQLException {
        String ddl = showCreate(conn, "SHOW CREATE TRIGGER " + qualifiedIdentifier(conn, objectName), "SQL Original Statement");
        return MysqlDdlSupport.wrapDelimiterBlock(MysqlDdlSupport.removeDefiner(ddl));
    }

    @Override
    public String printPackage(Connection conn, String objectName) {
        return "-- MySQL does not support packages.";
    }

    private static String showCreate(Connection conn, String sql, String ddlColumn) throws SQLException {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            if (rs.next()) {
                try {
                    return rs.getString(ddlColumn);
                } catch (SQLException ignored) {
                    log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                    return rs.getString(2);
                }
            }
        }
        return "--";
    }

    private static List<String> objectNames(Connection conn, String db, String tableType) throws SQLException {
        String sql = """
                select table_name
                from information_schema.tables
                where table_schema = ? and table_type = ?
                order by table_name
                """;
        List<String> names = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, db);
            ps.setString(2, tableType);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    names.add(rs.getString(1));
                }
            }
        }
        return names;
    }

    private static List<String> routineNames(Connection conn, String db, String routineType) throws SQLException {
        String sql = """
                select routine_name
                from information_schema.routines
                where routine_schema = ? and routine_type = ?
                order by routine_name
                """;
        List<String> names = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, db);
            ps.setString(2, routineType);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    names.add(rs.getString(1));
                }
            }
        }
        return names;
    }

    private static List<String> triggerNames(Connection conn, String db) throws SQLException {
        String sql = "select trigger_name from information_schema.triggers where trigger_schema = ? order by trigger_name";
        List<String> names = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, db);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    names.add(rs.getString(1));
                }
            }
        }
        return names;
    }

    private static List<String> triggerNamesForTable(Connection conn, String db, String table) throws SQLException {
        String sql = """
                select trigger_name
                from information_schema.triggers
                where trigger_schema = ?
                  and event_object_table = ?
                order by trigger_name
                """;
        List<String> names = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, db);
            ps.setString(2, table);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    names.add(rs.getString(1));
                }
            }
        }
        return names;
    }

    private static long count(Connection conn, String sql, String db) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, db);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0;
            }
        }
    }

    private static long notifyProgress(LongConsumer callback, long completed) {
        long next = completed + 1;
        if (callback != null) {
            callback.accept(next);
        }
        return next;
    }

    private static String withSemicolon(String ddl) {
        if (ddl == null || ddl.isBlank()) {
            return "--";
        }
        return stripSemicolon(ddl) + ";";
    }

    private static String stripSemicolon(String ddl) {
        String value = ddl == null ? "" : ddl.trim();
        while (value.endsWith(";")) {
            value = value.substring(0, value.length() - 1).trim();
        }
        return value;
    }

    private static String qualifiedIdentifier(Connection conn, String rawName) throws SQLException {
        List<String> parts = splitName(rawName);
        if (parts.size() >= 2) {
            return quoteIdentifier(parts.get(parts.size() - 2)) + "." + quoteIdentifier(parts.get(parts.size() - 1));
        }
        return quoteIdentifier(currentDatabase(conn, null)) + "." + quoteIdentifier(rawName);
    }

    private static String qualified(String db, String object) {
        return quoteIdentifier(db) + "." + quoteIdentifier(object);
    }

    private static String currentDatabase(Connection conn, String fallback) throws SQLException {
        if (fallback != null && !fallback.isBlank()) {
            return normalizeIdentifier(fallback);
        }
        String catalog = conn == null ? "" : conn.getCatalog();
        return catalog == null ? "" : catalog.trim();
    }

    private static String quoteIdentifier(String identifier) {
        String value = normalizeIdentifier(identifier);
        if (value.isEmpty()) {
            return "``";
        }
        return "`" + value.replace("`", "``") + "`";
    }

    private static List<String> splitName(String rawName) {
        List<String> parts = new ArrayList<>();
        if (rawName == null) {
            return parts;
        }
        StringBuilder current = new StringBuilder();
        boolean inBacktick = false;
        for (int i = 0; i < rawName.length(); i++) {
            char ch = rawName.charAt(i);
            if (ch == '`') {
                inBacktick = !inBacktick;
                current.append(ch);
            } else if (ch == '.' && !inBacktick) {
                parts.add(current.toString());
                current.setLength(0);
            } else {
                current.append(ch);
            }
        }
        if (!current.isEmpty()) {
            parts.add(current.toString());
        }
        return parts;
    }

    private static String normalizeIdentifier(String identifier) {
        String value = identifier == null ? "" : identifier.trim();
        if (value.startsWith("`") && value.endsWith("`") && value.length() >= 2) {
            value = value.substring(1, value.length() - 1).replace("``", "`");
        }
        return value;
    }
}
