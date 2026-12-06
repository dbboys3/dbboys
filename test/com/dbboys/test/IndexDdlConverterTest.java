package com.dbboys.test;

import com.dbboys.model.Index;
import com.dbboys.service.migration.IndexDdlConverter;

/**
 * 跨库迁移和粘贴时的索引 DDL 方言转换。
 */
public class IndexDdlConverterTest {

    private static Index index(String name, String type, boolean unique, String cluster) {
        Index index = new Index(name);
        index.setIdxtype(type);
        index.setUnique(unique);
        index.setIndexCluster(cluster);
        return index;
    }

    @Test
    public void oracleIndexToPostgresql() {
        Index source = index("IDX_USER_NAME", "NORMAL", true, "");
        String sql = IndexDdlConverter.convert(
                source, "IDX_USER_NAME", "T_USER", "USER_NAME DESC", "POSTGRESQL");

        Assert.assertContains(sql,
                "CREATE UNIQUE INDEX \"idx_user_name\" ON \"t_user\" (USER_NAME DESC);",
                "PostgreSQL 标识符和唯一索引语法");
        Assert.assertNotContains(sql, "CLUSTERED", "PostgreSQL 不输出聚集关键字");
    }

    @Test
    public void oracleIndexToSqlServerPreservesCluster() {
        Index source = index("IDX_USER_NAME", "NORMAL", true, "CLUSTERED");
        String sql = IndexDdlConverter.convert(
                source, "IDX_USER_NAME", "T_USER", "USER_NAME", "SQLSERVER");

        Assert.assertContains(sql,
                "CREATE UNIQUE CLUSTERED INDEX [IDX_USER_NAME] ON [T_USER] (USER_NAME);",
                "SQL Server 聚集唯一索引");
    }

    @Test
    public void oracleIndexToMysqlUsesBackticksAndBtree() {
        Index source = index("IDX_USER_NAME", "UNIQUE", true, "");
        String sql = IndexDdlConverter.convert(
                source, "IDX_USER_NAME", "T_USER", "USER_NAME", "MYSQL");

        Assert.assertContains(sql,
                "CREATE UNIQUE INDEX `idx_user_name` ON `t_user` (USER_NAME) USING BTREE;",
                "MySQL 反引号和 BTREE");
    }

    @Test
    public void oracleIndexToGbaseAndDb2() {
        Index source = index("IDX_USER_NAME", "NONUNIQUE", false, "C");
        String gbase = IndexDdlConverter.convert(
                source, "IDX_USER_NAME", "T_USER", "USER_NAME", "GBASE 8S");
        Assert.assertContains(gbase,
                "CREATE CLUSTER INDEX IDX_USER_NAME ON T_USER (USER_NAME);",
                "GBase 聚集索引语法");

        String db2 = IndexDdlConverter.convert(
                source, "IDX_USER_NAME", "T_USER", "USER_NAME", "DB2");
        Assert.assertContains(db2,
                "CREATE INDEX \"IDX_USER_NAME\" ON \"T_USER\" (USER_NAME);",
                "Db2 标识符和非聚集索引语法");
    }

    @Test
    public void sqlserverIndexToOracle() {
        Index source = index("IX_ORDER_NO", "UNIQUE", true, "NONCLUSTERED");
        String sql = IndexDdlConverter.convert(
                source, "IX_ORDER_NO", "ORDER_TABLE", "ORDER_NO", "ORACLE");

        Assert.assertContains(sql,
                "CREATE UNIQUE INDEX \"IX_ORDER_NO\" ON \"ORDER_TABLE\" (\"ORDER_NO\");",
                "Oracle 唯一索引名称大写并加双引号");
        Assert.assertNotContains(sql, "NONCLUSTERED", "Oracle 忽略 SQL Server 聚集属性");
    }

    @Test
    public void primaryIndexIsDetected() {
        Assert.assertTrue(IndexDdlConverter.isPrimary(index("SYS_C001", "PRIMARY", true, "")),
                "按类型识别主键索引");
        Assert.assertTrue(IndexDdlConverter.isPrimary(index("PRIMARY", "NONUNIQUE", false, "")),
                "按名称识别主键索引");
        Assert.assertTrue(!IndexDdlConverter.isPrimary(index("IX_A", "UNIQUE", true, "")),
                "普通唯一索引不是主键");
    }

    @Test
    public void postgresIndexDdlDropsSchemaAndUsingBtree() {
        String source = "CREATE INDEX idx_test ON public.new_table_2 USING btree (column1)";

        String oracle = IndexDdlConverter.convertDdl(
                source, null, null, "ORACLE");
        Assert.assertContains(oracle,
                "CREATE INDEX \"IDX_TEST\" ON \"NEW_TABLE_2\" (\"COLUMN1\");",
                "PostgreSQL DDL 转 Oracle 时去掉 schema/USING btree，标识符大写加双引号");
        Assert.assertNotContains(oracle, "public.", "源模式限定被去掉");
        Assert.assertNotContains(oracle, "USING btree", "索引访问方法被去掉");

        String mysql = IndexDdlConverter.convertDdl(
                source, null, "target_table_2", "MYSQL");
        Assert.assertContains(mysql,
                "CREATE INDEX `idx_test` ON `target_table_2` (column1) USING BTREE;",
                "PostgreSQL DDL 转 MySQL 并使用目标表名");
    }
}
