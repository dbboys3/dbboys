package com.dbboys.core;

import java.sql.Connection;
import java.util.function.LongConsumer;

/**
 * 按数据库方言提供对象 DDL 导出能力。
 */
public interface DdlRepository {

    class DatabaseDdlParts {
        private final String preDataSql;
        private final String postDataSql;

        public DatabaseDdlParts(String preDataSql, String postDataSql) {
            this.preDataSql = preDataSql == null ? "" : preDataSql;
            this.postDataSql = postDataSql == null ? "" : postDataSql;
        }

        public String getPreDataSql() {
            return preDataSql;
        }

        public String getPostDataSql() {
            return postDataSql;
        }
    }

    /** 单表导出 SQL 脚本的分段 DDL：preDataSql（表主体，主键/唯一/CHECK 内联，SQLite/MySQL 等保留原生内联子句）在 INSERT 前写出；postDataSql（独立索引、外键、触发器，含原生终止符）在 INSERT 后原样写出。 */
    record TableDdlParts(String preDataSql, String postDataSql) {
        public TableDdlParts {
            preDataSql = preDataSql == null ? "" : preDataSql;
            postDataSql = postDataSql == null ? "" : postDataSql;
        }
    }

    default long countDatabaseExportItems(Connection conn, String databaseName) throws Exception {
        return -1;
    }

    default String printDatabase(Connection conn, String databaseName) throws Exception {
        throw new UnsupportedOperationException("Database DDL export not supported");
    }

    default String printDatabase(Connection conn, String databaseName, LongConsumer progressCallback) throws Exception {
        return printDatabase(conn, databaseName);
    }

    default DatabaseDdlParts exportDatabaseDdlParts(Connection conn,
                                                    String databaseName,
                                                    LongConsumer progressCallback) throws Exception {
        return new DatabaseDdlParts(printDatabase(conn, databaseName, progressCallback), "");
    }

    /**
     * 流式导出：pre/post 片段逐段写入 sink；全程复用传入的同一个连接，不随对象数新增连接。
     * 默认实现仍走 {@link #exportDatabaseDdlParts} 整段输出；方言可覆盖为逐节/逐对象写出，
     * 使内存峰值从整库 DDL 降为单个导出块。
     */
    default void streamDatabaseDdlParts(Connection conn, String databaseName,
                                        DdlSink preDataSink, DdlSink postDataSink,
                                        LongConsumer progressCallback) throws Exception {
        DatabaseDdlParts parts = exportDatabaseDdlParts(conn, databaseName, progressCallback);
        if (preDataSink != null) {
            preDataSink.append(parts.getPreDataSql());
        }
        if (postDataSink != null) {
            postDataSink.append(parts.getPostDataSql());
        }
    }

    String printTable(Connection conn, String objectName) throws Exception;

    // ------------------------------------------------------------------
    // 库/模式导出分节说明信息（统一格式），空节或不支持的对象类型不输出。
    // 第一个 SQL（数据前）：type → table → sequence → synonym → function →
    // procedure → package → view（之后才是方言特有对象，如 queue/scheduler job）。
    // 第二个 SQL（数据后）：index → foreign key → trigger。
    // ------------------------------------------------------------------

    String SECTION_TYPE = "type";
    String SECTION_TABLE = "table";
    String SECTION_VIEW = "view";
    String SECTION_SEQUENCE = "sequence";
    String SECTION_SYNONYM = "synonym";
    String SECTION_FUNCTION = "function";
    String SECTION_PROCEDURE = "procedure";
    String SECTION_PACKAGE = "package";
    String SECTION_QUEUE = "queue";
    String SECTION_SCHEDULER_JOB = "scheduler job";
    String SECTION_INDEX = "index";
    String SECTION_FOREIGN_KEY = "foreign key";
    String SECTION_TRIGGER = "trigger";

    /** 分节开始说明：{@code -- ### START: output <section>.} */
    static String sectionStart(String section) {
        return "-- ### START: output " + section + ".\n";
    }

    /** 分节结束说明：{@code -- ### FINISH: output <section>.} */
    static String sectionEnd(String section) {
        return "-- ### FINISH: output " + section + ".\n\n";
    }

    /** 单表完整 DDL：默认与 {@link #printTable} 相同；Oracle 等方言会追加索引、约束、触发器。 */
    default String printTableWithDependencies(Connection conn, String objectName) throws Exception {
        return printTable(conn, objectName);
    }

    /** 单表导出 SQL 脚本的 pre/post DDL：默认实现不拆分、全部放在数据前；主流方言覆写为前段表主体、后段索引/外键/触发器。 */
    default TableDdlParts printTableDdlParts(Connection conn, String objectName) throws Exception {
        return new TableDdlParts(printTableWithDependencies(conn, objectName), "");
    }

    /** 迁移用建表 DDL：默认同 {@link #printTable}；Informix 族覆盖为不带索引和约束的版本
     *  （索引/外键作为独立迁移对象，在全部表数据迁移完成后才创建）。 */
    default String printTableForMigration(Connection conn, String objectName) throws Exception {
        return printTable(conn, objectName);
    }

    String printView(Connection conn, String objectName) throws Exception;

    String printIndex(Connection conn, String objectName) throws Exception;

    String printSequence(Connection conn, String objectName) throws Exception;

    String printSynonym(Connection conn, String objectName) throws Exception;

    String printFunction(Connection conn, String objectName) throws Exception;

    String printProcedure(Connection conn, String objectName) throws Exception;

    String printTrigger(Connection conn, String objectName) throws Exception;

    String printPackage(Connection conn, String objectName) throws Exception;

    /** Object / collection types (e.g. Oracle {@code TYPE} / {@code TYPE_BODY}). */
    default String printType(Connection conn, String objectName) throws Exception {
        return "--";
    }

    /** Queues (e.g. Oracle Advanced Queuing {@code QUEUE}). */
    default String printQueue(Connection conn, String objectName) throws Exception {
        return "--";
    }

    /** Scheduler jobs (e.g. Oracle DBMS_SCHEDULER jobs). */
    default String printSchedulerJob(Connection conn, String objectName) throws Exception {
        return "--";
    }
}
