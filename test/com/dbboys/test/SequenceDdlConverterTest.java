package com.dbboys.test;

import com.dbboys.service.migration.SequenceDdlConverter;

/**
 * 不同数据库序列 DDL 到目标方言的转换。
 */
public class SequenceDdlConverterTest {

    private static final String ORACLE_DDL = """
            CREATE SEQUENCE "SCOTT"."ORDER_SEQ"
              MINVALUE 1
              MAXVALUE 999999
              INCREMENT BY 2
              START WITH 101
              CACHE 20
              NOORDER
              NOCYCLE
              NOKEEP
              NOSCALE
              GLOBAL
            """;

    private static final String POSTGRES_DDL = """
            CREATE SEQUENCE public.order_seq
                START WITH 10
                INCREMENT BY 3
                NO MINVALUE
                NO MAXVALUE
                CACHE 1
                NO CYCLE
            """;

    private static final String SQLSERVER_DDL = """
            CREATE SEQUENCE [sales].[OrderSeq]
                START WITH 50
                INCREMENT BY 5
                MINVALUE 1
                MAXVALUE 10000
                NO CACHE
                NO CYCLE
            """;

    private static final String GBASE_DDL = """
            CREATE SEQUENCE order_seq
              START WITH 7
              INCREMENT BY 2
              MAXVALUE 9999
              MINVALUE 1
              CYCLE
              CACHE 10
              NOORDER;
            """;

    private static final String DB2_DDL = """
            CREATE SEQUENCE "SALES"."DB2_SEQ"
              AS BIGINT
              START WITH 20
              INCREMENT BY 4
              MINVALUE 1
              MAXVALUE 5000
              NO CACHE
              NO CYCLE
            """;

    @Test
    public void oracleSequenceToPostgresql() {
        String sql = SequenceDdlConverter.convert(ORACLE_DDL, "ORDER_SEQ", "POSTGRESQL");

        Assert.assertContains(sql, "CREATE SEQUENCE \"ORDER_SEQ\"", "去掉 Oracle schema 并引用标识符");
        Assert.assertContains(sql, "START WITH 101", "起始值保留");
        Assert.assertContains(sql, "INCREMENT BY 2", "步长保留");
        Assert.assertContains(sql, "MINVALUE 1", "最小值保留");
        Assert.assertContains(sql, "MAXVALUE 999999", "最大值保留");
        Assert.assertContains(sql, "CACHE 20", "缓存保留");
        Assert.assertContains(sql, "NO CYCLE", "PostgreSQL 循环语法");
        Assert.assertNotContains(sql, "NOORDER", "PostgreSQL 不支持 Oracle NOORDER");
        Assert.assertNotContains(sql, "GLOBAL", "Oracle GLOBAL 不输出");
    }

    @Test
    public void oracleSequenceToSqlServerAndDb2() {
        String sqlServer = SequenceDdlConverter.convert(ORACLE_DDL, "ORDER_SEQ", "SQLSERVER");
        Assert.assertContains(sqlServer, "CREATE SEQUENCE [ORDER_SEQ]", "SQL Server 标识符");
        Assert.assertContains(sqlServer, "NO CYCLE", "SQL Server 循环语法");
        Assert.assertNotContains(sqlServer, "NOORDER", "SQL Server 不输出 NOORDER");

        String db2 = SequenceDdlConverter.convert(ORACLE_DDL, "ORDER_SEQ", "DB2");
        Assert.assertContains(db2, "CREATE SEQUENCE \"ORDER_SEQ\"", "Db2 标识符");
        Assert.assertContains(db2, "AS BIGINT", "Db2 序列类型");
        Assert.assertContains(db2, "NO CYCLE", "Db2 循环语法");
    }

    @Test
    public void oracleSequenceToGbase8sUsesInformixSpelling() {
        String noCacheDdl = ORACLE_DDL.replace("CACHE 20", "NOCACHE").replace("NOORDER", "ORDER");
        String sql = SequenceDdlConverter.convert(noCacheDdl, "ORDER_SEQ", "GBASE 8S");

        Assert.assertContains(sql, "CREATE SEQUENCE ORDER_SEQ", "GBase 序列名");
        Assert.assertContains(sql, "NOCACHE", "Informix 系无缓存语法");
        Assert.assertContains(sql, " ORDER;", "Informix 系保留 ORDER");
        Assert.assertContains(sql, "NOCYCLE", "Informix 系无循环语法");
    }

    @Test
    public void postgresqlSequenceToOracle() {
        String sql = SequenceDdlConverter.convert(POSTGRES_DDL, "order_seq", "ORACLE");

        Assert.assertContains(sql, "CREATE SEQUENCE \"ORDER_SEQ\"", "Oracle 序列名转大写并加双引号");
        Assert.assertContains(sql, "START WITH 10", "起始值转换");
        Assert.assertContains(sql, "INCREMENT BY 3", "步长转换");
        Assert.assertContains(sql, "NOMINVALUE", "PostgreSQL NO MINVALUE 转 Oracle");
        Assert.assertContains(sql, "NOMAXVALUE", "PostgreSQL NO MAXVALUE 转 Oracle");
        Assert.assertContains(sql, "NOCACHE", "CACHE 1 在 Oracle 非法（ORA-04010），转 NOCACHE");
        Assert.assertContains(sql, "NOORDER", "Oracle 排序语法");
        Assert.assertContains(sql, "NOCYCLE", "Oracle 循环语法");
    }

    @Test
    public void sqlserverSequenceToGbase8s() {
        String sql = SequenceDdlConverter.convert(SQLSERVER_DDL, "OrderSeq", "GBASE 8S");

        Assert.assertContains(sql, "CREATE SEQUENCE OrderSeq", "SQL Server 源序列转 GBase");
        Assert.assertContains(sql, "START WITH 50", "起始值转换");
        Assert.assertContains(sql, "NOCACHE", "NO CACHE 转 Informix 语法");
        Assert.assertContains(sql, "NOCYCLE", "NO CYCLE 转 Informix 语法");
        Assert.assertContains(sql, " NOORDER;", "GBase 排序语法");
    }

    @Test
    public void gbaseSequenceToPostgresql() {
        String sql = SequenceDdlConverter.convert(GBASE_DDL, "order_seq", "POSTGRESQL");

        Assert.assertContains(sql, "CREATE SEQUENCE \"order_seq\"", "GBase 源序列转 PostgreSQL");
        Assert.assertContains(sql, "CYCLE", "循环属性转换");
        Assert.assertContains(sql, "CACHE 10", "缓存属性转换");
        Assert.assertNotContains(sql, "NOORDER", "PostgreSQL 忽略排序属性");
    }

    @Test
    public void db2SequenceToSqlServer() {
        String sql = SequenceDdlConverter.convert(DB2_DDL, "DB2_SEQ", "SQLSERVER");

        Assert.assertContains(sql, "CREATE SEQUENCE [DB2_SEQ]", "Db2 源序列转 SQL Server");
        Assert.assertContains(sql, "START WITH 20", "起始值转换");
        Assert.assertContains(sql, "NO CACHE", "Db2 无缓存转 SQL Server");
        Assert.assertContains(sql, "NO CYCLE", "Db2 循环语法转 SQL Server");
    }
}
