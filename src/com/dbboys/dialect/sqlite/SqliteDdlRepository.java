package com.dbboys.dialect.sqlite;

import com.dbboys.core.DdlRepository;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.function.LongConsumer;

public final class SqliteDdlRepository implements DdlRepository {

    private String printObjectDdl(Connection conn, String type, String name) throws Exception {
        try (var stmt = conn.createStatement();
             var rs = stmt.executeQuery(
                     "SELECT sql FROM sqlite_master WHERE type='" + type + "' AND name='" + name.replace("'", "''") + "'")) {
            return rs.next() ? rs.getString("sql") : "-- " + type + " " + name;
        }
    }

    @Override
    public String printTable(Connection conn, String objectName) throws Exception {
        return printObjectDdl(conn, "table", objectName);
    }

    @Override
    public String printTableWithDependencies(Connection conn, String objectName) throws Exception {
        StringBuilder ddl = new StringBuilder(printTable(conn, objectName));
        for (String indexSql : printDependencyDdl(conn, "index", objectName)) {
            ddl.append(";\n\n").append(indexSql);
        }
        for (String triggerSql : printDependencyDdl(conn, "trigger", objectName)) {
            ddl.append(";\n\n").append(triggerSql);
        }
        return ddl.toString();
    }

    /** 单表导出 SQL 脚本：外键保持内联（SQLite 不支持 ADD FOREIGN KEY），独立索引与触发器放到数据后。 */
    @Override
    public TableDdlParts printTableDdlParts(Connection conn, String objectName) throws Exception {
        String pre = printTable(conn, objectName);
        List<String> postItems = new ArrayList<>();
        for (String indexSql : printDependencyDdl(conn, "index", objectName)) {
            if (indexSql != null && !indexSql.isBlank()) {
                postItems.add(withSemicolon(indexSql));
            }
        }
        for (String triggerSql : printDependencyDdl(conn, "trigger", objectName)) {
            if (triggerSql != null && !triggerSql.isBlank()) {
                postItems.add(withSemicolon(triggerSql));
            }
        }
        return new TableDdlParts(pre, String.join("\n\n", postItems));
    }

    private static String withSemicolon(String sql) {
        String text = sql.strip();
        return text.endsWith(";") ? text : text + ";";
    }

    @Override
    public String printView(Connection conn, String objectName) throws Exception {
        return printObjectDdl(conn, "view", objectName);
    }

    @Override
    public String printIndex(Connection conn, String objectName) throws Exception {
        return printObjectDdl(conn, "index", objectName);
    }

    @Override
    public String printTrigger(Connection conn, String objectName) throws Exception {
        return printObjectDdl(conn, "trigger", objectName);
    }

    @Override public String printSequence(Connection conn, String objectName) throws Exception { return "--"; }
    @Override public String printSynonym(Connection conn, String objectName) throws Exception { return "--"; }
    @Override public String printFunction(Connection conn, String objectName) throws Exception { return "--"; }
    @Override public String printProcedure(Connection conn, String objectName) throws Exception { return "--"; }
    @Override public String printPackage(Connection conn, String objectName) throws Exception { return "--"; }

    @Override
    public String printDatabase(Connection conn, String databaseName) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (var stmt = conn.createStatement();
             var rs = stmt.executeQuery(
                 "SELECT sql FROM sqlite_master WHERE sql IS NOT NULL AND name NOT LIKE 'sqlite_%' " +
                 "ORDER BY CASE type WHEN 'table' THEN 1 WHEN 'view' THEN 2 " +
                 "WHEN 'index' THEN 3 WHEN 'trigger' THEN 4 ELSE 5 END, name")) {
            while (rs.next()) {
                String sql = rs.getString("sql");
                if (sql != null && !sql.isBlank()) {
                    sb.append(sql).append(";\n\n");
                }
            }
        }
        return sb.toString();
    }

    @Override
    public DdlRepository.DatabaseDdlParts exportDatabaseDdlParts(Connection conn,
            String databaseName, LongConsumer progressCallback) throws Exception {
        StringBuilder pre = new StringBuilder();
        StringBuilder post = new StringBuilder();
        streamDatabaseDdlParts(conn, databaseName,
                com.dbboys.core.DdlSink.of(pre), com.dbboys.core.DdlSink.of(post), progressCallback);
        return new DatabaseDdlParts(pre.toString(), post.toString());
    }

    /** 流式版：pre 段为表/视图，post 段为索引/触发器。 */
    @Override
    public void streamDatabaseDdlParts(Connection conn, String databaseName,
            com.dbboys.core.DdlSink pre, com.dbboys.core.DdlSink post,
            LongConsumer progressCallback) throws Exception {
        buildDdl(conn, "'table'", DdlRepository.SECTION_TABLE, pre);
        buildDdl(conn, "'view'", DdlRepository.SECTION_VIEW, pre);
        buildDdl(conn, "'index'", DdlRepository.SECTION_INDEX, post);
        buildDdl(conn, "'trigger'", DdlRepository.SECTION_TRIGGER, post);
    }

    private void buildDdl(Connection conn, String typeFilter, String section, com.dbboys.core.DdlSink sink) throws Exception {
        List<String> ddls = new ArrayList<>();
        try (var stmt = conn.createStatement();
             var rs = stmt.executeQuery(
                 "SELECT sql FROM sqlite_master WHERE sql IS NOT NULL " +
                 "AND name NOT LIKE 'sqlite_%' AND type IN (" + typeFilter + ") " +
                 "ORDER BY type, name")) {
            while (rs.next()) {
                String sql = rs.getString("sql");
                if (sql != null && !sql.isBlank()) {
                    ddls.add(sql);
                }
            }
        }
        if (ddls.isEmpty()) {
            return;
        }
        sink.append(DdlRepository.sectionStart(section));
        for (String sql : ddls) {
            sink.append(sql);
            sink.append(";\n\n");
        }
        sink.append(DdlRepository.sectionEnd(section));
    }

    private List<String> printDependencyDdl(Connection conn, String type, String tableName) throws Exception {
        List<String> result = new ArrayList<>();
        String sql = """
                SELECT sql
                FROM sqlite_master
                WHERE type = ?
                  AND tbl_name = ?
                  AND sql IS NOT NULL
                  AND name NOT LIKE 'sqlite_%'
                ORDER BY name
                """;
        try (var stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, type);
            stmt.setString(2, tableName);
            try (var rs = stmt.executeQuery()) {
                while (rs.next()) {
                    result.add(rs.getString(1));
                }
            }
        }
        return result;
    }
}
