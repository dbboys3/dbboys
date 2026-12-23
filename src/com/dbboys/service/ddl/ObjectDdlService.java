package com.dbboys.service.ddl;

import com.dbboys.core.DdlRepository;
import com.dbboys.model.MigrationObjectRef;

import java.sql.Connection;

/**
 * 按对象类型取 DDL 的统一入口：树"查看 DDL"、复制粘贴、迁移共用同一套
 * {@link ObjectKind} → {@link DdlRepository#printXxx} 分发。
 * <p>
 * 有特殊取数逻辑的类型不走这里：树视图表用
 * {@link DdlRepository#printTableWithDependencies}，迁移表用
 * {@link DdlRepository#printTableForMigration}，迁移的序列/索引/外键有各自转换。
 */
public final class ObjectDdlService {

    private ObjectDdlService() {
    }

    public enum ObjectKind {
        TABLE, VIEW, INDEX, SEQUENCE, SYNONYM, TRIGGER,
        FUNCTION, PROCEDURE, PACKAGE, TYPE, QUEUE, SCHEDULER_JOB
    }

    /** 方言不支持导出该对象 DDL（{@link DdlRepository} 返回 null/空白/"--" 占位）时抛出。 */
    public static class DdlUnsupportedException extends Exception {
        public DdlUnsupportedException(ObjectKind kind, String objectName) {
            super("DDL export not supported for " + kind + " " + objectName);
        }
    }

    /** 按类型调用方言的 printXxx；不做占位检查，方言返回什么就是什么。 */
    public static String printDdl(Connection conn, DdlRepository ddl,
                                  ObjectKind kind, String objectName) throws Exception {
        return switch (kind) {
            case TABLE -> ddl.printTable(conn, objectName);
            case VIEW -> ddl.printView(conn, objectName);
            case INDEX -> ddl.printIndex(conn, objectName);
            case SEQUENCE -> ddl.printSequence(conn, objectName);
            case SYNONYM -> ddl.printSynonym(conn, objectName);
            case TRIGGER -> ddl.printTrigger(conn, objectName);
            case FUNCTION -> ddl.printFunction(conn, objectName);
            case PROCEDURE -> ddl.printProcedure(conn, objectName);
            case PACKAGE -> ddl.printPackage(conn, objectName);
            case TYPE -> ddl.printType(conn, objectName);
            case QUEUE -> ddl.printQueue(conn, objectName);
            case SCHEDULER_JOB -> ddl.printSchedulerJob(conn, objectName);
        };
    }

    /** {@link #printDdl} + 占位检查：null/空白/"--" 视为方言不支持，抛 {@link DdlUnsupportedException}。 */
    public static String requireDdl(Connection conn, DdlRepository ddl,
                                    ObjectKind kind, String objectName) throws Exception {
        String ddlText = printDdl(conn, ddl, kind, objectName);
        if (isUnsupportedDdl(ddlText)) {
            throw new DdlUnsupportedException(kind, objectName);
        }
        return ddlText;
    }

    /** 方言不支持导出该对象 DDL 时的占位返回值（如 SQLite 的序列）。 */
    public static boolean isUnsupportedDdl(String ddlText) {
        return ddlText == null || ddlText.isBlank() || ddlText.trim().equals("--");
    }

    /**
     * 迁移对象类型 → 可直接 {@link #printDdl} 分发的类型；
     * 有特殊转换逻辑的（TABLE 拆外键 / SEQUENCE / INDEX / FOREIGN_KEY / ALL）返回 null。
     */
    public static ObjectKind plainKindOf(MigrationObjectRef.Kind kind) {
        return switch (kind) {
            case VIEW -> ObjectKind.VIEW;
            case SYNONYM -> ObjectKind.SYNONYM;
            case TRIGGER -> ObjectKind.TRIGGER;
            case FUNCTION -> ObjectKind.FUNCTION;
            case PROCEDURE -> ObjectKind.PROCEDURE;
            case PACKAGE -> ObjectKind.PACKAGE;
            case TYPE -> ObjectKind.TYPE;
            case QUEUE -> ObjectKind.QUEUE;
            case JOB -> ObjectKind.SCHEDULER_JOB;
            default -> null;
        };
    }
}
