package com.dbboys.test;

import com.dbboys.model.ColumnsInfo;
import com.dbboys.model.TableConstraint;
import com.dbboys.service.migration.type.TypeMapper;
import com.dbboys.service.migration.type.TypeMapper.GenericType;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Tests for {@link TypeMapper}: 类型归一化、目标平台类型映射与建表脚本生成。
 */
public class TypeMapperTest {

    /** 构造测试列：类型名 + 长度/精度/小数位。 */
    private static ColumnsInfo col(String name, String type, int length, int p, int s) {
        ColumnsInfo c = new ColumnsInfo();
        c.setColName(name);
        c.setColType(type);
        c.setColLength(length);
        c.setTypeP(p);
        c.setTypeS(s);
        c.setIsNullable(true);
        return c;
    }

    /** 断言 warnings 中存在包含指定片段的条目。 */
    private static void assertWarningContains(List<String> warnings, String fragment,
            String message) {
        for (String w : warnings) {
            if (w.contains(fragment)) {
                return;
            }
        }
        Assert.fail(message + "，warnings 中没有包含 <" + fragment + "> 的条目，实际=" + warnings);
    }

    // ------------------------------------------------------------------
    // normalize
    // ------------------------------------------------------------------

    @Test
    public void oracleNumberPrecisionNormalization() {
        // typeS>0 -> DECIMAL
        Assert.assertEquals(GenericType.DECIMAL,
                TypeMapper.normalize("ORACLE", col("c", "NUMBER", 0, 10, 2)), "NUMBER(10,2)");
        // 整数按精度分级
        Assert.assertEquals(GenericType.SMALLINT,
                TypeMapper.normalize("ORACLE", col("c", "NUMBER(4)", 0, 4, 0)), "NUMBER(4)");
        Assert.assertEquals(GenericType.INTEGER,
                TypeMapper.normalize("ORACLE", col("c", "NUMBER(9)", 0, 9, 0)), "NUMBER(9)");
        Assert.assertEquals(GenericType.BIGINT,
                TypeMapper.normalize("DAMENG", col("c", "NUMBER(18)", 0, 18, 0)), "NUMBER(18)");
        // 更大或精度未知 -> DECIMAL
        Assert.assertEquals(GenericType.DECIMAL,
                TypeMapper.normalize("ORACLE", col("c", "NUMBER(38)", 0, 38, 0)), "NUMBER(38)");
        Assert.assertEquals(GenericType.DECIMAL,
                TypeMapper.normalize("ORACLE", col("c", "NUMBER", 0, 0, 0)), "NUMBER 无精度");
    }

    @Test
    public void mysqlIntegerFamilyNormalization() {
        Assert.assertEquals(GenericType.TINYINT,
                TypeMapper.normalize("MYSQL", col("c", "tinyint(4)", 4, 0, 0)), "tinyint(4)");
        Assert.assertEquals(GenericType.SMALLINT,
                TypeMapper.normalize("MYSQL", col("c", "SMALLINT", 6, 0, 0)), "SMALLINT");
        Assert.assertEquals(GenericType.INTEGER,
                TypeMapper.normalize("MYSQL", col("c", "MEDIUMINT", 9, 0, 0)), "MEDIUMINT");
        Assert.assertEquals(GenericType.INTEGER,
                TypeMapper.normalize("MYSQL", col("c", "INT(11)", 11, 0, 0)), "INT(11)");
        Assert.assertEquals(GenericType.INTEGER,
                TypeMapper.normalize("MYSQL", col("c", "int unsigned", 10, 0, 0)), "int unsigned");
        Assert.assertEquals(GenericType.BIGINT,
                TypeMapper.normalize("MYSQL", col("c", "BIGINT(20)", 20, 0, 0)), "BIGINT(20)");
        // BIT(1) -> BOOLEAN，BIT(n>1) -> BINARY
        Assert.assertEquals(GenericType.BOOLEAN,
                TypeMapper.normalize("MYSQL", col("c", "BIT(1)", 1, 0, 0)), "BIT(1)");
        Assert.assertEquals(GenericType.BINARY,
                TypeMapper.normalize("MYSQL", col("c", "BIT(8)", 8, 0, 0)), "BIT(8)");
    }

    @Test
    public void informixDatetimeQualifierNormalization() {
        Assert.assertEquals(GenericType.DATETIME,
                TypeMapper.normalize("INFORMIX", col("c", "DATETIME YEAR TO FRACTION(3)", 0, 0, 0)),
                "DATETIME YEAR TO FRACTION(3)");
        Assert.assertEquals(GenericType.DATETIME,
                TypeMapper.normalize("GBASE 8S", col("c", "datetime hour to second", 0, 0, 0)),
                "datetime hour to second");
        // Informix BYTE/TEXT 大对象
        Assert.assertEquals(GenericType.BLOB,
                TypeMapper.normalize("INFORMIX", col("c", "BYTE", 0, 0, 0)), "BYTE");
        Assert.assertEquals(GenericType.TEXT,
                TypeMapper.normalize("INFORMIX", col("c", "TEXT", 0, 0, 0)), "TEXT");
    }

    @Test
    public void postgresqlTypeNormalization() {
        Assert.assertEquals(GenericType.DECIMAL,
                TypeMapper.normalize("POSTGRESQL", col("c", "numeric(10,2)", 0, 10, 2)),
                "numeric(10,2)");
        Assert.assertEquals(GenericType.TIMESTAMP,
                TypeMapper.normalize("POSTGRESQL", col("c", "timestamptz", 0, 0, 0)), "timestamptz");
        Assert.assertEquals(GenericType.TIMESTAMP,
                TypeMapper.normalize("POSTGRESQL", col("c", "timestamp with time zone", 0, 0, 0)),
                "timestamp with time zone");
        Assert.assertEquals(GenericType.BLOB,
                TypeMapper.normalize("POSTGRESQL", col("c", "bytea", 0, 0, 0)), "bytea");
        Assert.assertEquals(GenericType.DOUBLE,
                TypeMapper.normalize("POSTGRESQL", col("c", "float8", 0, 0, 0)), "float8");
    }

    @Test
    public void sqliteAndOracleDateNormalization() {
        Assert.assertEquals(GenericType.TEXT,
                TypeMapper.normalize("SQLITE", col("c", "TEXT", 0, 0, 0)), "SQLite TEXT");
        // Oracle/Dameng 的 DATE 含时分秒 -> DATETIME；其他平台 DATE -> DATE
        Assert.assertEquals(GenericType.DATETIME,
                TypeMapper.normalize("ORACLE", col("c", "DATE", 0, 0, 0)), "Oracle DATE");
        Assert.assertEquals(GenericType.DATE,
                TypeMapper.normalize("MYSQL", col("c", "DATE", 0, 0, 0)), "MySQL DATE");
    }

    // ------------------------------------------------------------------
    // toTargetType
    // ------------------------------------------------------------------

    @Test
    public void oracleToGbase8sTargetTypes() {
        List<String> warnings = new ArrayList<>();
        Assert.assertEquals("DECIMAL(10,2)",
                TypeMapper.toTargetType("GBASE 8S", GenericType.DECIMAL,
                        col("c", "NUMBER", 0, 10, 2), warnings), "DECIMAL(10,2)");
        Assert.assertEquals("VARCHAR(200)",
                TypeMapper.toTargetType("GBASE 8S", GenericType.VARCHAR,
                        col("c", "VARCHAR2", 0, 200, 0), warnings), "VARCHAR(200)");
        Assert.assertEquals("VARCHAR(300)",
                TypeMapper.toTargetType("GBASE 8S", GenericType.VARCHAR,
                        col("c", "VARCHAR2", 0, 300, 0), warnings),
                "VARCHAR(300) 按长度映射，LVARCHAR 由长度规则处理");
        Assert.assertEquals("TEXT",
                TypeMapper.toTargetType("GBASE 8S", GenericType.CLOB,
                        col("c", "CLOB", 0, 0, 0), warnings), "CLOB->TEXT");
        Assert.assertEquals("DATETIME YEAR TO SECOND",
                TypeMapper.toTargetType("GBASE 8S", GenericType.DATETIME,
                        col("c", "DATE", 0, 0, 0), warnings), "DATETIME");
        Assert.assertEquals("DATETIME YEAR TO FRACTION(3)",
                TypeMapper.toTargetType("GBASE 8S", GenericType.TIMESTAMP,
                        col("c", "TIMESTAMP", 0, 0, 0), warnings), "TIMESTAMP");
        Assert.assertTrue(warnings.isEmpty(), "上述映射均精确，不应有 warning");
    }

    @Test
    public void decimalScaleZeroIsPreservedAcrossTargets() {
        ColumnsInfo amount = col("amount", "NUMBER", 0, 10, 0);
        List<String> warnings = new ArrayList<>();

        Assert.assertEquals("DECIMAL(10,0)",
                TypeMapper.toTargetType("GBASE 8S", GenericType.DECIMAL, amount, warnings),
                "GBase 8s must keep the explicit zero scale");
        Assert.assertEquals("NUMBER(10,0)",
                TypeMapper.toTargetType("ORACLE", GenericType.DECIMAL, amount, warnings),
                "Oracle target must keep the explicit zero scale");
        Assert.assertEquals("DECIMAL(10,0)",
                TypeMapper.toTargetType("MYSQL", GenericType.DECIMAL, amount, warnings),
                "MySQL target must keep the explicit zero scale");
        Assert.assertEquals("NUMERIC(10,0)",
                TypeMapper.toTargetType("POSTGRESQL", GenericType.DECIMAL, amount, warnings),
                "PostgreSQL target must keep the explicit zero scale");
        Assert.assertEquals("DECIMAL(10,0)",
                TypeMapper.toTargetType("SQLSERVER", GenericType.DECIMAL, amount, warnings),
                "SQL Server target must keep the explicit zero scale");
        Assert.assertEquals("DECIMAL(10,0)",
                TypeMapper.toTargetType("GENERAL JDBC", GenericType.DECIMAL, amount, warnings),
                "ANSI fallback must keep the explicit zero scale");
        Assert.assertEquals("BIGINT",
                TypeMapper.mapDefaultType("ORACLE", "ORACLE", "ORACLE", "GBASE 8S",
                        amount, warnings),
                "GBase 8s Oracle mode must normalize NUMBER(10,0) to BIGINT");
        Assert.assertEquals("BIGINT",
                TypeMapper.mapDefaultType("ORACLE", "ORACLE", "ORACLE", "INFORMIX",
                        amount, warnings),
                "Informix must normalize NUMBER(10,0) to BIGINT");
        Assert.assertEquals("SMALLINT",
                TypeMapper.mapDefaultType("ORACLE", "ORACLE", "ORACLE", "GBASE 8S",
                        col("c", "NUMBER", 0, 4, 0), warnings),
                "NUMBER(4,0) must normalize to SMALLINT");
        Assert.assertEquals("INTEGER",
                TypeMapper.mapDefaultType("ORACLE", "ORACLE", "ORACLE", "GBASE 8S",
                        col("c", "NUMBER", 0, 9, 0), warnings),
                "NUMBER(9,0) must normalize to INTEGER");
        Assert.assertEquals("DECIMAL(19,0)",
                TypeMapper.mapDefaultType("ORACLE", "ORACLE", "ORACLE", "GBASE 8S",
                        col("c", "NUMBER", 0, 19, 0), warnings),
                "NUMBER(19,0) must fall back to DECIMAL(19,0)");

        ColumnsInfo declaredDecimal = col("amount", "DECIMAL", 0, 10, 0);
        Assert.assertEquals("DECIMAL(10,0)",
                TypeMapper.mapDefaultType("MYSQL", "MYSQL", "MYSQL", "GBASE 8S",
                        declaredDecimal, warnings),
                "GBase 8s must append zero scale to DECIMAL(10)");
        Assert.assertEquals("DECIMAL(10,0)",
                TypeMapper.mapDefaultType("MYSQL", "INFORMIX", "MYSQL", "INFORMIX",
                        declaredDecimal, warnings),
                "Informix must append zero scale to DECIMAL(10)");
        Assert.assertTrue(warnings.isEmpty(), "zero scale preservation should not warn");
    }

    @Test
    public void oracleNumberWithoutScaleNormalizesToIntegersAcrossTargets() {
        List<String> warnings = new ArrayList<>();
        ColumnsInfo number4 = col("c", "NUMBER", 0, 4, 0);
        ColumnsInfo number9 = col("c", "NUMBER", 0, 9, 0);
        ColumnsInfo number10 = col("c", "NUMBER", 0, 10, 0);
        ColumnsInfo number19 = col("c", "NUMBER", 0, 19, 0);

        Assert.assertEquals("SMALLINT",
                TypeMapper.mapDefaultType("ORACLE", "MYSQL", "ORACLE", "MYSQL",
                        number4, warnings), "NUMBER(4,0) -> MySQL SMALLINT");
        Assert.assertEquals("INT",
                TypeMapper.mapDefaultType("ORACLE", "MYSQL", "ORACLE", "MYSQL",
                        number9, warnings), "NUMBER(9,0) -> MySQL INT");
        Assert.assertEquals("BIGINT",
                TypeMapper.mapDefaultType("ORACLE", "MYSQL", "ORACLE", "MYSQL",
                        number10, warnings), "NUMBER(10,0) -> MySQL BIGINT");
        Assert.assertEquals("DECIMAL(19,0)",
                TypeMapper.mapDefaultType("ORACLE", "MYSQL", "ORACLE", "MYSQL",
                        number19, warnings), "NUMBER(19,0) -> MySQL DECIMAL(19,0)");

        Assert.assertEquals("SMALLINT",
                TypeMapper.mapDefaultType("ORACLE", "POSTGRESQL", "ORACLE", "POSTGRESQL",
                        number4, warnings), "NUMBER(4,0) -> PostgreSQL SMALLINT");
        Assert.assertEquals("INTEGER",
                TypeMapper.mapDefaultType("ORACLE", "POSTGRESQL", "ORACLE", "POSTGRESQL",
                        number9, warnings), "NUMBER(9,0) -> PostgreSQL INTEGER");
        Assert.assertEquals("BIGINT",
                TypeMapper.mapDefaultType("ORACLE", "POSTGRESQL", "ORACLE", "POSTGRESQL",
                        number10, warnings), "NUMBER(10,0) -> PostgreSQL BIGINT");
        Assert.assertEquals("NUMERIC(19,0)",
                TypeMapper.mapDefaultType("ORACLE", "POSTGRESQL", "ORACLE", "POSTGRESQL",
                        number19, warnings), "NUMBER(19,0) -> PostgreSQL NUMERIC(19,0)");

        Assert.assertEquals("SMALLINT",
                TypeMapper.mapDefaultType("ORACLE", "SQLSERVER", "ORACLE", "SQLSERVER",
                        number4, warnings), "NUMBER(4,0) -> SQL Server SMALLINT");
        Assert.assertEquals("INT",
                TypeMapper.mapDefaultType("ORACLE", "SQLSERVER", "ORACLE", "SQLSERVER",
                        number9, warnings), "NUMBER(9,0) -> SQL Server INT");
        Assert.assertEquals("BIGINT",
                TypeMapper.mapDefaultType("ORACLE", "SQLSERVER", "ORACLE", "SQLSERVER",
                        number10, warnings), "NUMBER(10,0) -> SQL Server BIGINT");
        Assert.assertEquals("DECIMAL(19,0)",
                TypeMapper.mapDefaultType("ORACLE", "SQLSERVER", "ORACLE", "SQLSERVER",
                        number19, warnings), "NUMBER(19,0) -> SQL Server DECIMAL(19,0)");

        Assert.assertEquals("INTEGER",
                TypeMapper.mapDefaultType("ORACLE", "SQLITE", "ORACLE", "SQLITE",
                        number10, warnings), "NUMBER(10,0) -> SQLite INTEGER");
        Assert.assertEquals("NUMERIC",
                TypeMapper.mapDefaultType("ORACLE", "SQLITE", "ORACLE", "SQLITE",
                        number19, warnings), "NUMBER(19,0) -> SQLite NUMERIC");

        Assert.assertEquals("SMALLINT",
                TypeMapper.mapDefaultType("ORACLE", "INFORMIX", "ORACLE", "INFORMIX",
                        number4, warnings), "NUMBER(4,0) -> Informix SMALLINT");
        Assert.assertEquals("INTEGER",
                TypeMapper.mapDefaultType("ORACLE", "INFORMIX", "ORACLE", "INFORMIX",
                        number9, warnings), "NUMBER(9,0) -> Informix INTEGER");
        Assert.assertEquals("BIGINT",
                TypeMapper.mapDefaultType("ORACLE", "INFORMIX", "ORACLE", "INFORMIX",
                        number10, warnings), "NUMBER(10,0) -> Informix BIGINT");
        Assert.assertTrue(warnings.isEmpty(), "integer normalization should not warn");
    }

    @Test
    public void mysqlToPostgresqlTargetTypes() {
        List<String> warnings = new ArrayList<>();
        Assert.assertEquals("SMALLINT",
                TypeMapper.toTargetType("POSTGRESQL", GenericType.TINYINT,
                        col("c", "TINYINT", 0, 0, 0), warnings), "TINYINT->SMALLINT");
        Assert.assertEquals("BIGINT",
                TypeMapper.toTargetType("POSTGRESQL", GenericType.BIGINT,
                        col("c", "BIGINT", 0, 0, 0), warnings), "BIGINT");
        Assert.assertEquals("VARCHAR(100)",
                TypeMapper.toTargetType("POSTGRESQL", GenericType.VARCHAR,
                        col("c", "VARCHAR", 0, 100, 0), warnings), "VARCHAR(100)");
        Assert.assertEquals("TEXT",
                TypeMapper.toTargetType("POSTGRESQL", GenericType.TEXT,
                        col("c", "TEXT", 0, 0, 0), warnings), "TEXT");
        Assert.assertEquals("TIMESTAMP",
                TypeMapper.toTargetType("POSTGRESQL", GenericType.DATETIME,
                        col("c", "DATETIME", 0, 0, 0), warnings), "DATETIME->TIMESTAMP");
        Assert.assertEquals("BYTEA",
                TypeMapper.toTargetType("POSTGRESQL", GenericType.BLOB,
                        col("c", "LONGBLOB", 0, 0, 0), warnings), "BLOB->BYTEA");
        Assert.assertTrue(warnings.isEmpty(), "上述映射均精确，不应有 warning");
    }

    @Test
    public void oracleToMysqlTargetTypes() {
        List<String> warnings = new ArrayList<>();
        Assert.assertEquals("DECIMAL(10,2)",
                TypeMapper.toTargetType("MYSQL", GenericType.DECIMAL,
                        col("c", "NUMBER", 0, 10, 2), warnings), "DECIMAL(10,2)");
        Assert.assertEquals("VARCHAR(5000)",
                TypeMapper.toTargetType("MYSQL", GenericType.VARCHAR,
                        col("c", "VARCHAR2", 0, 5000, 0), warnings), "VARCHAR(5000)");
        Assert.assertEquals("DATETIME",
                TypeMapper.toTargetType("MYSQL", GenericType.DATETIME,
                        col("c", "DATE", 0, 0, 0), warnings), "Oracle DATE->DATETIME");
        Assert.assertEquals("LONGTEXT",
                TypeMapper.toTargetType("MYSQL", GenericType.CLOB,
                        col("c", "CLOB", 0, 0, 0), warnings), "CLOB->LONGTEXT");
        // 渲染器只按长度输出 VARCHAR，超限转 TEXT 由长度规则处理
        Assert.assertEquals("VARCHAR(20000)",
                TypeMapper.toTargetType("MYSQL", GenericType.VARCHAR,
                        col("vc", "VARCHAR2", 0, 20000, 0), warnings), "VARCHAR(20000)");
    }

    // ------------------------------------------------------------------
    // buildCreateTableScript
    // ------------------------------------------------------------------

    @Test
    public void buildCreateTableForMysql() {
        ColumnsInfo id = col("id", "INT", 11, 0, 0);
        id.setIsNullable(false);
        id.setIsAutoincrement(true);
        ColumnsInfo name = col("name", "VARCHAR", 0, 100, 0);
        name.setIsNullable(false);
        name.setColDef("'anonymous'");
        name.setColComm("姓名");
        ColumnsInfo status = col("status", "TINYINT", 0, 0, 0);
        status.setColDef("1");

        List<String> warnings = new ArrayList<>();
        String sql = TypeMapper.buildCreateTableScript("MYSQL", "t_user",
                Arrays.asList(id, name, status), Collections.singletonList("id"), "用户表",
                warnings);

        Assert.assertContains(sql, "CREATE TABLE t_user (", "MySQL 建表开头");
        Assert.assertContains(sql, "id INT NOT NULL AUTO_INCREMENT", "自增主键列");
        Assert.assertContains(sql, "name VARCHAR(100) DEFAULT 'anonymous' NOT NULL COMMENT '姓名'",
                "带默认值与内联注释的列");
        Assert.assertContains(sql, "status TINYINT DEFAULT 1", "数字默认值列");
        Assert.assertContains(sql, "PRIMARY KEY (id)", "内联主键");
        Assert.assertContains(sql, "COMMENT='用户表'", "MySQL 表注释");
        Assert.assertTrue(sql.endsWith(";"), "脚本以分号结尾");
        Assert.assertTrue(warnings.isEmpty(), "MySQL 全特性支持，不应有 warning");
    }

    @Test
    public void buildCreateTableForMysqlWithQuoteIdentifiers() {
        ColumnsInfo id = col("USER_ID", "INT", 11, 0, 0);
        id.setIsNullable(false);
        id.setIsAutoincrement(true);
        ColumnsInfo name = col("USER_NAME", "VARCHAR", 0, 100, 0);
        name.setIsNullable(false);

        List<String> warnings = new ArrayList<>();
        String sql = TypeMapper.buildCreateTableScript("ORACLE", "MYSQL", "T_USER",
                Arrays.asList(id, name), Collections.singletonList("USER_ID"), null,
                warnings, null, true);

        Assert.assertContains(sql, "CREATE TABLE `t_user` (", "MySQL 表名小写反引号");
        Assert.assertContains(sql, "`user_id` INT NOT NULL AUTO_INCREMENT", "列名小写反引号");
        Assert.assertContains(sql, "`user_name` VARCHAR(100) NOT NULL", "列名小写反引号");
        Assert.assertContains(sql, "PRIMARY KEY (`user_id`)", "主键列小写反引号");
        Assert.assertTrue(warnings.isEmpty(), "MySQL 全特性支持，不应有 warning");
    }

    @Test
    public void buildCreateTableForPostgresql() {
        ColumnsInfo id = col("id", "BIGINT", 0, 0, 0);
        id.setIsNullable(false);
        id.setIsAutoincrement(true);
        ColumnsInfo active = col("active", "BOOLEAN", 0, 0, 0);
        active.setColDef("true");
        active.setColComm("是否有效");
        // INTERVAL 归一为 OTHER，PG 兜底 TEXT 并产生 warning
        ColumnsInfo duration = col("duration", "INTERVAL DAY TO SECOND", 0, 0, 0);

        List<String> warnings = new ArrayList<>();
        String sql = TypeMapper.buildCreateTableScript("POSTGRESQL", "t_job",
                Arrays.asList(id, active, duration), Collections.singletonList("id"), "作业表",
                warnings);

        Assert.assertContains(sql, "id BIGSERIAL NOT NULL", "BIGINT 自增改 BIGSERIAL");
        Assert.assertContains(sql, "active BOOLEAN DEFAULT TRUE", "布尔默认值保留 TRUE");
        Assert.assertContains(sql, "duration TEXT", "OTHER 兜底 TEXT");
        Assert.assertContains(sql, "COMMENT ON TABLE t_job IS '作业表'", "表注释语句");
        Assert.assertContains(sql, "COMMENT ON COLUMN t_job.active IS '是否有效'", "列注释语句");
        Assert.assertContains(sql, ";\nCOMMENT ON", "多语句以 ;换行 分隔");
        Assert.assertTrue(sql.endsWith(";"), "脚本以分号结尾");
        assertWarningContains(warnings, "duration", "OTHER 列应有 warning");
    }

    @Test
    public void buildCreateTableForOracle() {
        ColumnsInfo id = col("id", "NUMBER", 0, 9, 0);
        id.setIsNullable(false);
        id.setIsAutoincrement(true);
        ColumnsInfo created = col("created", "DATE", 0, 0, 0);
        created.setColDef("sysdate");
        ColumnsInfo nickname = col("nickname", "VARCHAR2", 0, 5000, 0);

        List<String> warnings = new ArrayList<>();
        String sql = TypeMapper.buildCreateTableScript("ORACLE", "t_order",
                Arrays.asList(id, created, nickname), Collections.singletonList("id"), null,
                warnings);

        Assert.assertContains(sql,
                "\"ID\" NUMBER(10) GENERATED BY DEFAULT ON NULL AS IDENTITY NOT NULL",
                "Oracle 自增列");
        Assert.assertContains(sql, "\"CREATED\" DATE DEFAULT SYSDATE", "Oracle 保留 SYSDATE 默认值");
        Assert.assertContains(sql, "\"NICKNAME\" VARCHAR2(5000)",
                "VARCHAR2 长度超限不在渲染器中自动转 CLOB");
        Assert.assertContains(sql, "PRIMARY KEY (\"ID\")", "内联主键");
        Assert.assertTrue(!warnings.toString().contains("CLOB"),
                "渲染器不再产生超长转 CLOB 警告");
    }

    @Test
    public void buildCreateTableForSqliteSkipsUnsupportedMetadata() {
        ColumnsInfo id = col("id", "INT", 0, 0, 0);
        id.setIsNullable(false);
        id.setIsAutoincrement(true);
        ColumnsInfo note = col("note", "VARCHAR", 0, 50, 0);
        note.setColComm("备注");
        // 函数默认值应保留，并按 SQLite 语法加括号
        note.setColDef("upper('x')");

        List<String> warnings = new ArrayList<>();
        String sql = TypeMapper.buildCreateTableScript("SQLITE", "t_note",
                Arrays.asList(id, note), Collections.singletonList("id"), "便签表", warnings);

        Assert.assertContains(sql, "id INTEGER NOT NULL", "SQLite 整数亲和性");
        Assert.assertContains(sql, "note TEXT", "SQLite 文本亲和性");
        Assert.assertNotContains(sql, "COMMENT", "SQLite 不输出注释");
        Assert.assertContains(sql, "note TEXT DEFAULT (upper('x'))",
                "SQLite 函数默认值需要括号包裹");
        assertWarningContains(warnings, "自增", "SQLite 自增应有 warning");
        assertWarningContains(warnings, "注释", "SQLite 注释应有 warning");
    }

    @Test
    public void sqliteAndMysqlTemporalBooleanDefaultsAreSafe() {
        Assert.assertEquals("INTEGER",
                TypeMapper.toTargetType("SQLITE", GenericType.BOOLEAN,
                        col("flag", "BOOLEAN", 0, 0, 0), new ArrayList<>()),
                "SQLite BOOLEAN should use INTEGER affinity");
        Assert.assertEquals("DATETIME",
                TypeMapper.toTargetType("MYSQL", GenericType.TIMESTAMP,
                        col("ts", "TIMESTAMP", 0, 0, 0), new ArrayList<>()),
                "MySQL TIMESTAMP should use DATETIME to avoid the 2038 range");
    }

    @Test
    public void buildCreateTableEscapesQuotesAndJoinsStatements() {
        ColumnsInfo name = col("name", "VARCHAR", 0, 50, 0);
        name.setColDef("'o''clock'");
        name.setColComm("it's");

        List<String> warnings = new ArrayList<>();
        String sql = TypeMapper.buildCreateTableScript("ORACLE", "t_q",
                Collections.singletonList(name), null, "it's a table", warnings);

        Assert.assertContains(sql, "DEFAULT 'o''clock'", "默认值单引号转义");
        Assert.assertContains(sql, "COMMENT ON TABLE \"T_Q\" IS 'it''s a table'",
                "表注释单引号转义");
        Assert.assertContains(sql, "COMMENT ON COLUMN \"T_Q\".\"NAME\" IS 'it''s'",
                "列注释单引号转义");
    }

    // ------------------------------------------------------------------
    // buildCreateTableScript + task type overrides
    // ------------------------------------------------------------------

    @Test
    public void mappingOverrideTypeUsedVerbatim() {
        ColumnsInfo amount = col("amount", "NUMBER", 0, 10, 2);

        List<String> warnings = new ArrayList<>();
        String sql = TypeMapper.buildCreateTableScript("ORACLE", "MYSQL", "t_pay",
                Collections.singletonList(amount), null, null, warnings,
                Map.of("NUMBER", "DECIMAL(19,4)"));

        Assert.assertContains(sql, "amount DECIMAL(19,4)", "global type override is used verbatim");
    }

    @Test
    public void nullMappingBehavesLikeBefore() {
        ColumnsInfo id = col("id", "INT", 11, 0, 0);
        id.setIsNullable(false);

        List<String> warnings = new ArrayList<>();
        String sql = TypeMapper.buildCreateTableScript("MYSQL", "MYSQL", "t_u",
                Collections.singletonList(id), Collections.singletonList("id"), null,
                warnings, (Map<String, String>) null);

        Assert.assertContains(sql, "id INT NOT NULL", "null 映射列正常生成");
        Assert.assertContains(sql, "PRIMARY KEY (id)", "null 映射主键正常生成");
    }

    @Test
    public void oracleConstraintsBecomeLowercaseBacktickedForMysql() {
        ColumnsInfo id = col("ID", "NUMBER", 0, 10, 0);
        ColumnsInfo code = col("CODE", "VARCHAR2", 0, 20, 0);
        List<TableConstraint> constraints = List.of(
                new TableConstraint("UK_T_CODE", List.of("CODE"), "UNIQUE (CODE)"),
                new TableConstraint("CK_T_ID", List.of(),
                        "CHECK (ID > 0 AND CODE IS NOT NULL)"),
                new TableConstraint("CK_T_LENGTH", List.of(),
                        "CHECK (LENGTH(CODE) > 0)"));

        String sql = TypeMapper.buildCreateTableScript(
                "ORACLE", "MYSQL", "T_EMP", List.of(id, code), null, null,
                new ArrayList<>(), null, true, false, constraints,
                "ORACLE", "MYSQL");

        Assert.assertContains(sql, "UNIQUE (`code`)",
                "UNIQUE column identifiers must be quoted");
        Assert.assertContains(sql,
                "CHECK (`id` > 0 AND `code` IS NOT NULL)",
                "CHECK identifiers must be lower-case and backticked");
        Assert.assertContains(sql, "LENGTH(`code`)",
                "function names must not be quoted");
        Assert.assertNotContains(sql, "CONSTRAINT `uk_t_code`",
                "constraint names must not be emitted");
    }

    @Test
    public void mysqlConstraintsNormalizeForOtherSourceProducts() {
        ColumnsInfo code = col("CODE", "VARCHAR", 0, 20, 0);
        List<TableConstraint> postgresConstraints = List.of(
                new TableConstraint("UK_CODE", List.of("CODE"), "UNIQUE (CODE)"),
                new TableConstraint("CK_CODE", List.of(),
                        "CHECK (CODE IS NOT NULL)"));
        String postgres = TypeMapper.buildCreateTableScript(
                "POSTGRESQL", "MYSQL", "T_CODE", List.of(code), null, null,
                new ArrayList<>(), null, true, false, postgresConstraints,
                "POSTGRESQL", "MYSQL");
        Assert.assertContains(postgres,
                "UNIQUE (`code`)",
                "PostgreSQL identifiers must be normalized for MySQL");
        Assert.assertContains(postgres,
                "CHECK (`code` IS NOT NULL)",
                "PostgreSQL CHECK identifiers must be normalized for MySQL");

        List<TableConstraint> sqlServerConstraints = List.of(
                new TableConstraint("CK_CODE_SQLSERVER", List.of(),
                        "CHECK ([CODE] IS NOT NULL)"));
        String sqlServer = TypeMapper.buildCreateTableScript(
                "SQLSERVER", "MYSQL", "T_CODE", List.of(code), null, null,
                new ArrayList<>(), null, true, false, sqlServerConstraints,
                "SQLSERVER", "MYSQL");
        Assert.assertContains(sqlServer,
                "CHECK (`code` IS NOT NULL)",
                "SQL Server bracket identifiers must be normalized for MySQL");
    }

    @Test
    public void oracleConstraintsUseQuotedIdentifiers() {
        ColumnsInfo id = col("ID", "NUMBER", 0, 10, 0);
        ColumnsInfo code = col("CODE", "VARCHAR2", 0, 20, 0);
        List<TableConstraint> constraints = List.of(
                new TableConstraint("UK_T_CODE", List.of("CODE"), "UNIQUE (CODE)"),
                new TableConstraint("CK_T_ID", List.of(),
                        "CHECK (ID > 0 AND CODE IS NOT NULL)"),
                new TableConstraint("CK_T_LENGTH", List.of(),
                        "CHECK (LENGTH(CODE) > 0)"));

        String sql = TypeMapper.buildCreateTableScript(
                "ORACLE", "ORACLE", "T_EMP", List.of(id, code), List.of("ID"), null,
                new ArrayList<>(), null, false, true, constraints,
                "ORACLE", "ORACLE");

        Assert.assertContains(sql, "PRIMARY KEY (\"ID\")",
                "primary key identifier must be quoted");
        Assert.assertContains(sql, "UNIQUE (\"CODE\")",
                "UNIQUE identifier must be quoted");
        Assert.assertContains(sql,
                "CHECK (\"ID\" > 0 AND \"CODE\" IS NOT NULL)",
                "CHECK identifiers must be quoted");
        Assert.assertContains(sql, "LENGTH(\"CODE\")",
                "function names must not be quoted");
    }

    @Test
    public void emptyMappingPreservesSourceTypesButBuildsTargetDdl() {
        List<ColumnsInfo> columns = List.of(
                col("num", "NUMBER", 0, 10, 0),
                col("code", "VARCHAR2", 0, 64, 0),
                col("created_at", "DATE", 0, 0, 0));

        String sql = TypeMapper.buildCreateTableScript(
                "ORACLE", "MYSQL", "t_source_types", columns, null, null,
                new ArrayList<>(), null, true, false, List.of(),
                "ORACLE", "MYSQL", true);

        Assert.assertContains(sql, "`num` NUMBER(10,0)",
                "empty mapping must preserve NUMBER source type");
        Assert.assertContains(sql, "`code` VARCHAR2(64)",
                "empty mapping must preserve VARCHAR2 source type");
        Assert.assertContains(sql, "`created_at` DATE",
                "empty mapping must preserve DATE source type");
        Assert.assertNotContains(sql, "BIGINT",
                "empty mapping must not apply default type conversion");
        Assert.assertNotContains(sql, "`code` VARCHAR(64)",
                "empty mapping must not convert VARCHAR2 to VARCHAR");
    }

    @Test
    public void nonEmptyMappingOnlyConvertsListedSourceTypes() {
        List<ColumnsInfo> columns = List.of(
                col("num", "NUMBER", 0, 10, 0),
                col("code", "VARCHAR2", 0, 64, 0),
                col("created_at", "DATE", 0, 0, 0));

        String sql = TypeMapper.buildCreateTableScript(
                "ORACLE", "MYSQL", "t_whitelist", columns, null, null,
                new ArrayList<>(), Map.of("varchar2", "VARCHAR(100)"),
                true, false, List.of(), "ORACLE", "MYSQL");

        Assert.assertContains(sql, "`code` VARCHAR(100)",
                "listed source type must use the user mapping");
        Assert.assertContains(sql, "`num` NUMBER(10,0)",
                "unlisted NUMBER must preserve its source type");
        Assert.assertContains(sql, "`created_at` DATE",
                "unlisted DATE must preserve its source type");
        Assert.assertNotContains(sql, "BIGINT",
                "unlisted NUMBER must not use the default target mapping");
    }

    // ------------------------------------------------------------------
    // 主键列防御性过滤（元数据异常时剔除不存在的列）
    // ------------------------------------------------------------------

    @Test
    public void unknownPrimaryKeyColumnsAreDropped() {
        ColumnsInfo id = col("id", "INT", 11, 0, 0);
        id.setIsNullable(false);

        List<String> warnings = new ArrayList<>();
        String sql = TypeMapper.buildCreateTableScript("GBASE 8S", "t_employee",
                Collections.singletonList(id), Arrays.asList("aggfnoid", "attnum"), null,
                warnings);

        Assert.assertNotContains(sql, "PRIMARY KEY", "主键列全部不存在时不生成 PRIMARY KEY");
        Assert.assertNotContains(sql, "aggfnoid", "不存在的主键列不输出");
    }

    @Test
    public void primaryKeyColumnsMatchedCaseInsensitively() {
        ColumnsInfo id = col("id", "INT", 11, 0, 0);
        id.setIsNullable(false);

        List<String> warnings = new ArrayList<>();
        String sql = TypeMapper.buildCreateTableScript("MYSQL", "t_user",
                Collections.singletonList(id), Arrays.asList("\"ID\"", "ghost_col"), null,
                warnings);

        Assert.assertContains(sql, "PRIMARY KEY (id)", "存在的主键列保留并以列清单原名输出");
        Assert.assertNotContains(sql, "ghost_col", "不存在的主键列被剔除");
    }

    // ------------------------------------------------------------------
    // SQLSERVER / DAMENG / GBASE 8S 目标平台
    // ------------------------------------------------------------------

    @Test
    public void oracleToSqlserverTargetTypes() {
        List<String> warnings = new ArrayList<>();
        Assert.assertEquals("SMALLINT",
                TypeMapper.toTargetType("SQLSERVER", GenericType.TINYINT,
                        col("c", "NUMBER", 0, 3, 0), warnings),
                "TINYINT must use SMALLINT to avoid SQL Server unsigned range");
        Assert.assertEquals("INT",
                TypeMapper.toTargetType("SQLSERVER", GenericType.INTEGER,
                        col("c", "NUMBER", 0, 9, 0), warnings), "INTEGER->INT");
        Assert.assertEquals("DECIMAL(10,2)",
                TypeMapper.toTargetType("SQLSERVER", GenericType.DECIMAL,
                        col("c", "NUMBER", 0, 10, 2), warnings), "DECIMAL(10,2)");
        Assert.assertEquals("NVARCHAR(100)",
                TypeMapper.toTargetType("SQLSERVER", GenericType.VARCHAR,
                        col("c", "VARCHAR2", 0, 100, 0), warnings), "VARCHAR->NVARCHAR");
        Assert.assertEquals("NVARCHAR(5000)",
                TypeMapper.toTargetType("SQLSERVER", GenericType.VARCHAR,
                        col("c", "VARCHAR2", 0, 5000, 0), warnings),
                "渲染器只按长度映射 NVARCHAR，超出目标上限的类型转换由长度规则处理");
        Assert.assertEquals("NVARCHAR(MAX)",
                TypeMapper.toTargetType("SQLSERVER", GenericType.CLOB,
                        col("c", "CLOB", 0, 0, 0), warnings), "CLOB->NVARCHAR(MAX)");
        Assert.assertEquals("DATETIME2",
                TypeMapper.toTargetType("SQLSERVER", GenericType.TIMESTAMP,
                        col("c", "TIMESTAMP", 0, 0, 0), warnings),
                "TIMESTAMP->DATETIME2");
        Assert.assertEquals("VARBINARY(MAX)",
                TypeMapper.toTargetType("SQLSERVER", GenericType.BLOB,
                        col("c", "BLOB", 0, 0, 0), warnings), "BLOB->VARBINARY(MAX)");
        Assert.assertEquals("BIT",
                TypeMapper.toTargetType("SQLSERVER", GenericType.BOOLEAN,
                        col("c", "NUMBER", 0, 1, 0), warnings), "BOOLEAN->BIT");
        Assert.assertTrue(warnings.isEmpty(), "上述映射均精确，不应有 warning");
    }

    @Test
    public void sqlserverDecimalWithoutPrecisionFallsBackWithWarning() {
        List<String> warnings = new ArrayList<>();
        Assert.assertEquals("DECIMAL(38,10)",
                TypeMapper.toTargetType("SQLSERVER", GenericType.DECIMAL,
                        col("money", "NUMBER", 0, 0, 0), warnings), "无精度 DECIMAL 兜底");
        assertWarningContains(warnings, "DECIMAL(38,10)", "无精度 DECIMAL 应有 warning");
    }

    @Test
    public void decimalPrecisionIsCappedPerTarget() {
        ColumnsInfo wide = col("amount", "DECIMAL", 0, 100, 40);
        List<String> sqlserverWarnings = new ArrayList<>();
        Assert.assertEquals("DECIMAL(38,38)",
                TypeMapper.toTargetType("SQLSERVER", GenericType.DECIMAL,
                        wide, sqlserverWarnings), "SQL Server DECIMAL cap");
        assertWarningContains(sqlserverWarnings, "超限", "SQL Server cap warning");

        List<String> mysqlWarnings = new ArrayList<>();
        Assert.assertEquals("DECIMAL(65,30)",
                TypeMapper.toTargetType("MYSQL", GenericType.DECIMAL,
                        wide, mysqlWarnings), "MySQL DECIMAL cap");
        assertWarningContains(mysqlWarnings, "超限", "MySQL cap warning");

        List<String> oracleWarnings = new ArrayList<>();
        Assert.assertEquals("NUMBER(38,40)",
                TypeMapper.toTargetType("ORACLE", GenericType.DECIMAL,
                        col("amount", "DECIMAL", 0, 100, 40), oracleWarnings),
                "Oracle NUMBER precision cap");
        assertWarningContains(oracleWarnings, "超限", "Oracle cap warning");

        List<String> informixWarnings = new ArrayList<>();
        Assert.assertEquals("DECIMAL(32,32)",
                TypeMapper.toTargetType("INFORMIX", GenericType.DECIMAL,
                        wide, informixWarnings), "Informix DECIMAL cap");
        assertWarningContains(informixWarnings, "超限", "Informix cap warning");

        List<String> gbaseWarnings = new ArrayList<>();
        Assert.assertEquals("DECIMAL(100,30)",
                TypeMapper.toTargetType("GBASE 8S", GenericType.DECIMAL,
                        wide, gbaseWarnings), "GBase 8s scale cap is 30");
        assertWarningContains(gbaseWarnings, "超限", "GBase 8s scale warning");

        List<String> gbaseOverflowWarnings = new ArrayList<>();
        Assert.assertEquals("DECIMAL(126,30)",
                TypeMapper.toTargetType("GBASE 8S", GenericType.DECIMAL,
                        col("amount", "DECIMAL", 0, 200, 150), gbaseOverflowWarnings),
                "GBase 8s DECIMAL cap");
        assertWarningContains(gbaseOverflowWarnings, "超限", "GBase 8s cap warning");

        Assert.assertEquals("DECIMAL(100,20)",
                TypeMapper.toTargetType("GBASE 8S", GenericType.DECIMAL,
                        col("amount", "DECIMAL", 0, 100, 20), new ArrayList<>()),
                "GBase 8s valid DECIMAL(100,20) must stay unchanged");

        Assert.assertEquals("DECIMAL(100,30)",
                TypeMapper.mapDefaultType("MYSQL", "MYSQL", "MYSQL", "GBASE 8S",
                        col("amount", "DECIMAL", 0, 100, 40), new ArrayList<>()),
                "GBase 8s MySQL mode caps DECIMAL scale at 30");
        Assert.assertEquals("DECIMAL(100,30)",
                TypeMapper.mapDefaultType("MYSQL", "GBASE 8S", "MYSQL", "GBASE 8S",
                        col("amount", "DECIMAL", 0, 100, 40), new ArrayList<>()),
                "GBase 8s native mode caps DECIMAL scale at 30");
    }

    @Test
    public void sqlserverUnmappableTypeFallsBackWithWarning() {
        List<String> warnings = new ArrayList<>();
        Assert.assertEquals("NVARCHAR(255)",
                TypeMapper.toTargetType("SQLSERVER", GenericType.OTHER,
                        col("c", "INTERVAL DAY TO SECOND", 0, 0, 0), warnings), "OTHER 兜底");
        assertWarningContains(warnings, "NVARCHAR(255)", "OTHER 列应有 warning");
    }

    @Test
    public void buildCreateTableForDamengUsesOracleFamilySyntax() {
        ColumnsInfo id = col("id", "NUMBER", 0, 9, 0);
        id.setIsNullable(false);
        id.setIsAutoincrement(true);
        ColumnsInfo created = col("created", "DATE", 0, 0, 0);
        created.setColDef("sysdate");
        created.setColComm("创建时间");

        List<String> warnings = new ArrayList<>();
        String sql = TypeMapper.buildCreateTableScript("DAMENG", "t_order",
                Arrays.asList(id, created), Collections.singletonList("id"), "订单表", warnings);

        Assert.assertContains(sql,
                "id INT IDENTITY(1,1) NOT NULL", "Dameng 自增列");
        Assert.assertContains(sql, "created DATE DEFAULT SYSDATE", "Dameng 保留 SYSDATE");
        Assert.assertContains(sql, "COMMENT ON TABLE t_order IS '订单表'", "Dameng 表注释语句");
        Assert.assertContains(sql, "COMMENT ON COLUMN t_order.created IS '创建时间'", "Dameng 列注释语句");
    }

    @Test
    public void buildCreateTableForGbase8sUsesSerialAndEmitsComments() {
        ColumnsInfo id = col("id", "INT", 0, 0, 0);
        id.setIsNullable(false);
        id.setIsAutoincrement(true);
        ColumnsInfo name = col("name", "VARCHAR", 0, 300, 0);
        name.setColComm("姓名");

        List<String> warnings = new ArrayList<>();
        String sql = TypeMapper.buildCreateTableScript("GBASE 8S", "t_user",
                Arrays.asList(id, name), Collections.singletonList("id"), "用户表", warnings);

        Assert.assertContains(sql, "id SERIAL NOT NULL", "GBase 自增改 SERIAL");
        Assert.assertContains(sql, "name VARCHAR(300)",
                "渲染器直接输出 VARCHAR(n)，LVARCHAR 由长度规则处理");
        Assert.assertContains(sql, "COMMENT ON TABLE t_user IS '用户表'", "GBase 8S 表注释语句");
        Assert.assertContains(sql, "COMMENT ON COLUMN t_user.name IS '姓名'", "GBase 8S 列注释语句");
        Assert.assertNotContains(sql, "注释已跳过", "GBase 8S 不应跳过注释");
    }

    @Test
    public void gbase8sMappingTableUsesEffectiveSqlModeRulesWithoutGbaseLengths() {
        ColumnsInfo date = col("c", "DATE", 0, 0, 0);
        ColumnsInfo blob = col("c", "BLOB", 0, 0, 0);
        ColumnsInfo clob = col("c", "CLOB", 0, 0, 0);
        ColumnsInfo fixed = col("c", "CHAR", 0, 0, 0);
        ColumnsInfo variable = col("c", "VARCHAR2", 0, 0, 0);
        ColumnsInfo nationalFixed = col("c", "NCHAR", 0, 10, 0);
        ColumnsInfo nationalVariable = col("c", "NVARCHAR2", 0, 20, 0);
        ColumnsInfo json = col("c", "JSON", 0, 0, 0);

        Assert.assertEquals("DATETIME YEAR TO SECOND",
                TypeMapper.mapDefaultTypeForMappingTable(
                        "ORACLE", "ORACLE", "GBASE 8S", date, new ArrayList<>()),
                "GBase Oracle mode table uses GBase Oracle rules");
        Assert.assertEquals("BYTE",
                TypeMapper.mapDefaultTypeForMappingTable(
                        "ORACLE", "ORACLE", "GBASE 8S", blob, new ArrayList<>()),
                "GBase Oracle mode table maps BLOB to BYTE");

        Assert.assertEquals("DATETIME",
                TypeMapper.mapDefaultTypeForMappingTable(
                        "ORACLE", "MYSQL", "GBASE 8S", date, new ArrayList<>()),
                "GBase mysql mode table uses Oracle -> MySQL date rule");
        Assert.assertEquals("LONGBLOB",
                TypeMapper.mapDefaultTypeForMappingTable(
                        "ORACLE", "MYSQL", "GBASE 8S", blob, new ArrayList<>()),
                "GBase mysql mode table uses Oracle -> MySQL BLOB rule");
        Assert.assertEquals("LONGTEXT",
                TypeMapper.mapDefaultTypeForMappingTable(
                        "ORACLE", "MYSQL", "GBASE 8S", clob, new ArrayList<>()),
                "GBase mysql mode table uses Oracle -> MySQL CLOB rule");
        Assert.assertEquals("CHAR",
                TypeMapper.mapDefaultTypeForMappingTable(
                        "ORACLE", "MYSQL", "GBASE 8S", fixed, new ArrayList<>()),
                "GBase mysql mode mapping table omits CHAR length");
        Assert.assertEquals("VARCHAR",
                TypeMapper.mapDefaultTypeForMappingTable(
                        "ORACLE", "MYSQL", "GBASE 8S", variable, new ArrayList<>()),
                "GBase mysql mode mapping table omits VARCHAR length");
        Assert.assertEquals("CHAR",
                TypeMapper.mapDefaultTypeForMappingTable(
                        "ORACLE", "MYSQL", "GBASE 8S", nationalFixed, new ArrayList<>()),
                "NCHAR maps to CHAR in GBase MySQL mode");
        Assert.assertEquals("VARCHAR",
                TypeMapper.mapDefaultTypeForMappingTable(
                        "ORACLE", "MYSQL", "GBASE 8S", nationalVariable, new ArrayList<>()),
                "NVARCHAR2 maps to VARCHAR in GBase MySQL mode");
        Assert.assertEquals("JSON",
                TypeMapper.mapDefaultTypeForMappingTable(
                        "ORACLE", "MYSQL", "GBASE 8S", json, new ArrayList<>()),
                "JSON maps to JSON in GBase mysql mode");

        Assert.assertEquals("CHAR",
                TypeMapper.mapDefaultTypeForMappingTable(
                        "ORACLE", "GBASE 8S", "GBASE 8S", fixed, new ArrayList<>()),
                "GBase mode mapping table omits CHAR length");
        Assert.assertEquals("VARCHAR",
                TypeMapper.mapDefaultTypeForMappingTable(
                        "ORACLE", "GBASE 8S", "GBASE 8S", variable, new ArrayList<>()),
                "GBase mode mapping table omits VARCHAR length");
        Assert.assertEquals("CHAR",
                TypeMapper.mapDefaultTypeForMappingTable(
                        "ORACLE", "GBASE 8S", "GBASE 8S", nationalFixed, new ArrayList<>()),
                "NCHAR maps to CHAR in Oracle -> GBase rules");
        Assert.assertEquals("VARCHAR",
                TypeMapper.mapDefaultTypeForMappingTable(
                        "ORACLE", "GBASE 8S", "GBASE 8S", nationalVariable, new ArrayList<>()),
                "NVARCHAR2 maps to VARCHAR in Oracle -> GBase rules");
        Assert.assertEquals("TEXT",
                TypeMapper.mapDefaultTypeForMappingTable(
                        "ORACLE", "GBASE 8S", "GBASE 8S", json, new ArrayList<>()),
                "JSON maps to GBase TEXT in Oracle -> GBase rules");

        String mysqlModeDdl = TypeMapper.buildCreateTableScript(
                "ORACLE", "MYSQL", "t_mysql_mode",
                List.of(col("created_at", "DATE", 0, 0, 0),
                        col("payload", "BLOB", 0, 0, 0),
                        col("content", "CLOB", 0, 0, 0),
                        col("name", "VARCHAR2", 0, 64, 0),
                        col("national_name", "NCHAR", 0, 10, 0),
                        col("national_variable_name", "NVARCHAR2", 0, 20, 0),
                        col("config", "JSON", 0, 0, 0)),
                null, null, new ArrayList<>(), null,
                false, false, List.of(), "GBASE 8S");
        Assert.assertContains(mysqlModeDdl, "created_at DATETIME",
                "GBase mysql mode DDL uses MySQL DATE rule");
        Assert.assertContains(mysqlModeDdl, "payload LONGBLOB",
                "GBase mysql mode DDL uses MySQL BLOB rule");
        Assert.assertContains(mysqlModeDdl, "content LONGTEXT",
                "GBase mysql mode DDL uses MySQL CLOB rule");
        Assert.assertContains(mysqlModeDdl, "name VARCHAR(64)",
                "GBase mysql mode DDL converts VARCHAR2 to VARCHAR");
        Assert.assertContains(mysqlModeDdl, "national_name CHAR(10)",
                "GBase mysql mode converts NCHAR to CHAR");
        Assert.assertContains(mysqlModeDdl, "national_variable_name VARCHAR(20)",
                "GBase mysql mode converts NVARCHAR2 to VARCHAR");
        Assert.assertContains(mysqlModeDdl, "config JSON",
                "GBase mysql mode keeps JSON");
        Assert.assertNotContains(mysqlModeDdl, "VARCHAR2",
                "VARCHAR2 must not leak into GBase mysql mode");
        Assert.assertNotContains(mysqlModeDdl, "NVARCHAR2",
                "NVARCHAR2 must not leak into GBase mysql mode");

        String gbaseModeDdl = TypeMapper.buildCreateTableScript(
                "ORACLE", "GBASE 8S", "t_gbase_mode",
                List.of(col("national_name", "NCHAR", 0, 10, 0),
                        col("national_variable_name", "NVARCHAR2", 0, 20, 0),
                        col("config", "JSON", 0, 0, 0)),
                null, null, new ArrayList<>(), null,
                false, false, List.of(), "GBASE 8S");
        Assert.assertContains(gbaseModeDdl, "national_name CHAR(10)",
                "GBase mode converts NCHAR to CHAR");
        Assert.assertContains(gbaseModeDdl, "national_variable_name VARCHAR(20)",
                "GBase mode converts NVARCHAR2 to VARCHAR");
        Assert.assertContains(gbaseModeDdl, "config TEXT",
                "GBase mode converts JSON to TEXT");
    }

    @Test
    public void oracleToGbase8sOracleModePreservesOracleTypes() {
        List<ColumnsInfo> columns = List.of(
                col("num4", "NUMBER", 0, 4, 0),
                col("amount", "NUMBER", 0, 18, 4),
                col("name", "VARCHAR2", 0, 64, 0),
                col("national_name", "NCHAR", 0, 10, 0),
                col("national_variable_name", "NVARCHAR2", 0, 20, 0),
                col("raw_value", "RAW", 32, 0, 0),
                col("float_value", "FLOAT", 0, 126, 0),
                col("binary_float_value", "BINARY_FLOAT", 0, 0, 0),
                col("binary_double_value", "BINARY_DOUBLE", 0, 0, 0),
                col("created_at", "DATE", 0, 0, 0),
                col("ts_value", "TIMESTAMP", 0, 0, 6),
                col("row_id", "ROWID", 0, 0, 0));

        String sql = TypeMapper.buildCreateTableScript(
                "ORACLE", "ORACLE", "t_oracle_passthrough", columns, null, null,
                new ArrayList<>(), null, false, false, List.of(), "GBASE 8S");

        Assert.assertContains(sql, "NUM4 SMALLINT",
                "GBase 8s Oracle mode must normalize NUMBER(4) to SMALLINT");
        Assert.assertContains(sql, "AMOUNT NUMBER(18,4)", "NUMBER scale must be preserved");
        Assert.assertContains(sql, "NAME VARCHAR2(64)", "VARCHAR2 must be preserved");
        Assert.assertContains(sql, "NATIONAL_NAME NCHAR(10)", "NCHAR must be preserved");
        Assert.assertContains(sql, "NATIONAL_VARIABLE_NAME NVARCHAR2(20)",
                "NVARCHAR2 must be preserved");
        Assert.assertContains(sql, "RAW_VALUE VARBINARY(32)",
                "RAW maps to VARBINARY on GBase 8s (GBase RAW uses hex text semantics)");
        Assert.assertContains(sql, "FLOAT_VALUE FLOAT(126)", "FLOAT precision must be preserved");
        Assert.assertContains(sql, "BINARY_FLOAT_VALUE FLOAT", "BINARY_FLOAT -> FLOAT");
        Assert.assertContains(sql, "BINARY_DOUBLE_VALUE DOUBLE PRECISION",
                "BINARY_DOUBLE -> DOUBLE PRECISION");
        Assert.assertContains(sql, "CREATED_AT DATETIME YEAR TO SECOND",
                "Oracle DATE -> DATETIME YEAR TO SECOND");
        Assert.assertContains(sql, "TS_VALUE TIMESTAMP(6)", "TIMESTAMP precision must be preserved");
        Assert.assertContains(sql, "ROW_ID ROWID", "unsupported metadata types pass through");
    }

    @Test
    public void damengDoubleMapsToGbase8sOracleDoublePrecision() {
        Assert.assertEquals("DOUBLE PRECISION",
                TypeMapper.mapDefaultType("ORACLE", "ORACLE", "DAMENG", "GBASE 8S",
                        col("t_double", "DOUBLE", 0, 0, 0), new ArrayList<>()),
                "Dameng DOUBLE must not pass through as bare DOUBLE");

        String sql = TypeMapper.buildCreateTableScript(
                "ORACLE", "ORACLE", "t_dameng_double",
                List.of(col("t_double", "DOUBLE", 0, 0, 0)), null, null,
                new ArrayList<>(), null, false, false, List.of(), "DAMENG", "GBASE 8S");
        Assert.assertContains(sql, "T_DOUBLE DOUBLE PRECISION",
                "GBase 8s Oracle mode requires DOUBLE PRECISION");
    }

    @Test
    public void oracleToKingbaseOracleModePreservesOracleTypes() {
        List<ColumnsInfo> columns = List.of(
                col("num", "NUMBER", 0, 10, 0),
                col("name", "VARCHAR2", 0, 64, 0),
                col("binary_float_value", "BINARY_FLOAT", 0, 0, 0),
                col("float_value", "FLOAT", 0, 126, 0),
                col("ts_value", "TIMESTAMP", 0, 0, 6),
                col("payload", "BLOB", 0, 0, 0),
                col("content", "CLOB", 0, 0, 0),
                col("row_id", "ROWID", 0, 0, 0));

        String sql = TypeMapper.buildCreateTableScript(
                "ORACLE", "ORACLE", "t_kingbase_oracle", columns, null, null,
                new ArrayList<>(), null, false, false, List.of(), "KINGBASE");

        Assert.assertContains(sql, "NUM NUMBER(10,0)", "NUMBER must remain Oracle original");
        Assert.assertContains(sql, "NAME VARCHAR2(64)", "VARCHAR2 must remain Oracle original");
        Assert.assertContains(sql, "BINARY_FLOAT_VALUE REAL",
                "BINARY_FLOAT must use the Kingbase default mapping");
        Assert.assertContains(sql, "FLOAT_VALUE DOUBLE PRECISION",
                "Oracle FLOAT(126) must become DOUBLE PRECISION on Kingbase");
        Assert.assertContains(sql, "TS_VALUE TIMESTAMP(6)",
                "TIMESTAMP precision must remain Oracle original");
        Assert.assertContains(sql, "PAYLOAD BLOB",
                "BLOB must remain Oracle original in Kingbase Oracle mode");
        Assert.assertContains(sql, "CONTENT CLOB",
                "CLOB must remain Oracle original in Kingbase Oracle mode");
        Assert.assertContains(sql, "ROW_ID ROWID", "ROWID must remain Oracle original");
        Assert.assertEquals("BLOB",
                TypeMapper.mapDefaultTypeForMappingTable(
                        "ORACLE", "ORACLE", "ORACLE", "KINGBASE",
                        col("c", "BLOB", 0, 0, 0), new ArrayList<>()),
                "Oracle -> Kingbase Oracle must not create a default BLOB mapping");
        Assert.assertEquals("CLOB",
                TypeMapper.mapDefaultTypeForMappingTable(
                        "ORACLE", "ORACLE", "ORACLE", "KINGBASE",
                        col("c", "CLOB", 0, 0, 0), new ArrayList<>()),
                "Oracle -> Kingbase Oracle must not create a default CLOB mapping");
    }

    @Test
    public void oracleFloatPrecisionMapsForKingbaseOracle() {
        Assert.assertEquals("DOUBLE PRECISION",
                TypeMapper.mapDefaultType("ORACLE", "ORACLE", "ORACLE", "KINGBASE",
                        col("c", "FLOAT", 0, 126, 0), new ArrayList<>()),
                "Oracle FLOAT(126) must not be emitted to Kingbase");
        Assert.assertEquals("REAL",
                TypeMapper.mapDefaultType("ORACLE", "ORACLE", "ORACLE", "KINGBASE",
                        col("c", "FLOAT", 0, 10, 0), new ArrayList<>()),
                "small Oracle FLOAT precision maps to REAL on Kingbase");
        Assert.assertEquals("FLOAT(126)",
                TypeMapper.mapDefaultType("ORACLE", "ORACLE", "ORACLE", "ORACLE",
                        col("c", "FLOAT", 0, 126, 0), new ArrayList<>()),
                "real Oracle target keeps FLOAT(126)");
    }

    @Test
    public void oracleToDamengOracleModeHasNoDefaultTypeChanges() {
        List<String> types = List.of(
                "NUMBER", "INTEGER", "DECIMAL", "NUMERIC", "FLOAT",
                "BINARY_FLOAT", "BINARY_DOUBLE", "CHAR", "VARCHAR2",
                "NCHAR", "NVARCHAR2", "DATE", "TIMESTAMP",
                "TIMESTAMP WITH TIME ZONE", "INTERVAL DAY TO SECOND",
                "RAW", "LONG", "CLOB", "NCLOB", "BLOB", "JSON");
        for (String type : types) {
            Assert.assertEquals(type,
                    TypeMapper.mapDefaultTypeForMappingTable(
                            "ORACLE", "ORACLE", "ORACLE", "DAMENG",
                            col("c", type, 0, 0, 0), new ArrayList<>()),
                    "Oracle -> Dameng Oracle must not change " + type);
        }
        Assert.assertEquals("BLOB",
                TypeMapper.mapDefaultTypeForMappingTable(
                        "ORACLE", "ORACLE", "ORACLE", "DAMENG",
                        col("c", "LONG RAW", 0, 0, 0), new ArrayList<>()),
                "Dameng rejects LONG RAW keyword on live DM8; map to lossless BLOB");
        Assert.assertEquals("TIMESTAMP(6)",
                TypeMapper.mapDefaultType("ORACLE", "ORACLE", "ORACLE", "DAMENG",
                        col("c", "TIMESTAMP", 0, 0, 9), new ArrayList<>()),
                "Dameng max TIMESTAMP fractional scale is 6; clamp TIMESTAMP(9)");
    }

    @Test
    public void migrationInsertIdentifiersMatchTargetDdlRules() {
        Assert.assertEquals("`my_col`",
                TypeMapper.targetIdentifier("My_Col", "MYSQL", true, false),
                "MySQL target INSERT identifiers are lower-case backticks");
        Assert.assertEquals("\"MY_COL\"",
                TypeMapper.targetIdentifier("my_col", "ORACLE", false, true),
                "real Oracle target INSERT identifiers are upper-case double quotes");
        Assert.assertEquals("My_Col",
                TypeMapper.targetIdentifier("My_Col", "ORACLE", false, false),
                "Oracle compatibility targets keep unquoted DDL form");
        Assert.assertEquals("My_Col",
                TypeMapper.targetIdentifier("My_Col", "KINGBASE", false, false),
                "other targets keep unquoted DDL form");
    }

    @Test
    public void gbase8sSourceDatetimeMapsToKingbaseTimestamp() {
        ColumnsInfo dateTime = col("created_at", "DATETIME YEAR TO SECOND", 0, 0, 0);
        ColumnsInfo fraction = col("created_at", "DATETIME YEAR TO FRACTION(5)", 0, 0, 0);

        Assert.assertEquals("TIMESTAMP",
                TypeMapper.mapDefaultType("ORACLE", "ORACLE", "GBASE 8S", "KINGBASE",
                        dateTime, new ArrayList<>()),
                "GBase 8s DATETIME YEAR TO SECOND is date-time and must not leak to Kingbase");
        Assert.assertEquals("TIMESTAMP",
                TypeMapper.mapDefaultType("ORACLE", "ORACLE", "GBASE 8S", "KINGBASE",
                        fraction, new ArrayList<>()),
                "GBase 8s DATETIME YEAR TO FRACTION is date-time and must not leak to Kingbase");
        Assert.assertEquals("TIMESTAMP",
                TypeMapper.mapDefaultTypeForMappingTable(
                        "ORACLE", "ORACLE", "GBASE 8S", "KINGBASE",
                        dateTime, new ArrayList<>()),
                "the mapping table must also show TIMESTAMP for GBase 8s DATETIME");
        Assert.assertEquals("DATE",
                TypeMapper.mapDefaultType("ORACLE", "ORACLE", "GBASE 8S", "ORACLE",
                        dateTime, new ArrayList<>()),
                "Oracle target must use DATE for a GBase 8s date-time");
        Assert.assertEquals("DATETIME",
                TypeMapper.mapDefaultType("ORACLE", "MYSQL", "GBASE 8S", "MYSQL",
                        dateTime, new ArrayList<>()),
                "MySQL target must use DATETIME for a GBase 8s date-time");
        Assert.assertEquals("DATETIME YEAR TO SECOND",
                TypeMapper.mapDefaultType("ORACLE", "ORACLE", "GBASE 8S", "GBASE 8S",
                        dateTime, new ArrayList<>()),
                "GBase 8s target keeps its physical DATETIME qualifier");
        Assert.assertEquals("VARCHAR(100)",
                TypeMapper.mapDefaultType("ORACLE", "ORACLE", "GBASE 8S", "KINGBASE",
                        col("c", "LVARCHAR", 100, 0, 0), new ArrayList<>()),
                "GBase 8s physical LVARCHAR must use the target product type");
        Assert.assertEquals("BYTEA",
                TypeMapper.mapDefaultType("ORACLE", "ORACLE", "GBASE 8S", "KINGBASE",
                        col("c", "BYTE", 0, 0, 0), new ArrayList<>()),
                "GBase 8s physical BYTE must use the target product type");
        Assert.assertEquals("REAL",
                TypeMapper.mapDefaultType("ORACLE", "ORACLE", "GBASE 8S", "KINGBASE",
                        col("c", "SMALLFLOAT", 0, 0, 0), new ArrayList<>()),
                "GBase 8s physical SMALLFLOAT must use the target product type");
        Assert.assertEquals("VARCHAR2(100)",
                TypeMapper.mapDefaultType("ORACLE", "ORACLE", "GBASE 8S", "KINGBASE",
                        col("c", "VARCHAR2", 0, 100, 0), new ArrayList<>()),
                "Oracle names must still use Oracle passthrough");

        String sql = TypeMapper.buildCreateTableScript(
                "ORACLE", "ORACLE", "T_DATETIME", List.of(dateTime), null, null,
                new ArrayList<>(), Map.of(), false, true, List.of(), "GBASE 8S", "KINGBASE");
        Assert.assertContains(sql, "\"CREATED_AT\" TIMESTAMP",
                "GBase 8s DATETIME source must become Kingbase TIMESTAMP");
    }

    @Test
    public void gbase8sMysqlModeTimestampCurrentDefaultMigratesToOracle() {
        ColumnsInfo ts = col("t_timestamp", "TIMESTAMP", 0, 0, 0);
        ts.setColDef("current year to second");
        ts.setColDefType("C");
        ColumnsInfo tsTz = col("t_timestamp_tz", "TIMESTAMP", 0, 0, 0);
        tsTz.setColDef("current year to second");
        tsTz.setColDefType("C");
        ColumnsInfo dt = col("t_date", "DATETIME", 0, 0, 0);
        dt.setColDef("current year to second");
        dt.setColDefType("C");

        Assert.assertEquals("CURRENT_TIMESTAMP", ts.getColDef(),
                "TIMESTAMP 列的 current 默认值必须归一化为 CURRENT_TIMESTAMP");

        String oracle = TypeMapper.buildCreateTableScript(
                "MYSQL", "ORACLE", "TEST_ALL_TYPE", List.of(dt, ts, tsTz),
                null, null, new ArrayList<>(), Map.of(), false, true,
                List.of(), "GBASE 8S", "ORACLE");
        Assert.assertNotContains(oracle, "'TIMESTAMP'",
                "TIMESTAMP 默认值不能被误加单引号导致 Oracle ORA-01858");
        Assert.assertContains(oracle, "\"T_TIMESTAMP\" TIMESTAMP DEFAULT CURRENT_TIMESTAMP",
                "GBase MySQL 模式 TIMESTAMP DEFAULT CURRENT_TIMESTAMP 迁移 Oracle");
        Assert.assertContains(oracle, "\"T_TIMESTAMP_TZ\" TIMESTAMP DEFAULT CURRENT_TIMESTAMP",
                "同表第二个 TIMESTAMP 默认值也应正确转换");
    }

    @Test
    public void gbase8sCurrentDatetimeDefaultsTranslateForTarget() {
        ColumnsInfo dateTime = col("created_at", "DATETIME YEAR TO SECOND", 0, 0, 0);
        dateTime.setColDef("CURRENT YEAR TO SECOND");

        String kingbase = TypeMapper.buildCreateTableScript(
                "ORACLE", "ORACLE", "T_DATETIME_DEFAULT", List.of(dateTime),
                null, null, new ArrayList<>(), Map.of(), false, true,
                List.of(), "GBASE 8S", "KINGBASE");
        Assert.assertContains(kingbase,
                "\"CREATED_AT\" TIMESTAMP DEFAULT CURRENT_TIMESTAMP",
                "GBase CURRENT YEAR TO SECOND must become CURRENT_TIMESTAMP");

        String oracle = TypeMapper.buildCreateTableScript(
                "ORACLE", "ORACLE", "T_DATETIME_DEFAULT", List.of(dateTime),
                null, null, new ArrayList<>(), Map.of(), false, true,
                List.of(), "GBASE 8S", "ORACLE");
        Assert.assertContains(oracle,
                "\"CREATED_AT\" DATE DEFAULT CURRENT_TIMESTAMP",
                "Oracle target must use CURRENT_TIMESTAMP for date-time defaults");

        String gbaseOracle = TypeMapper.buildCreateTableScript(
                "ORACLE", "ORACLE", "T_DATETIME_DEFAULT", List.of(dateTime),
                null, null, new ArrayList<>(), Map.of(), false, false,
                List.of(), "GBASE 8S", "GBASE 8S");
        Assert.assertContains(gbaseOracle,
                "CREATED_AT DATETIME YEAR TO SECOND DEFAULT SYSDATE",
                "GBase Oracle mode must use SYSDATE for a current datetime default");

        String mysql = TypeMapper.buildCreateTableScript(
                "ORACLE", "MYSQL", "t_datetime_default", List.of(dateTime),
                null, null, new ArrayList<>(), Map.of(), false, false,
                List.of(), "GBASE 8S", "MYSQL");
        Assert.assertContains(mysql,
                "created_at DATETIME DEFAULT CURRENT_TIMESTAMP",
                "MySQL target must use CURRENT_TIMESTAMP for date-time defaults");

        String gbase = TypeMapper.buildCreateTableScript(
                "ORACLE", "GBASE 8S", "t_datetime_default", List.of(dateTime),
                null, null, new ArrayList<>(), Map.of(), false, false,
                List.of(), "GBASE 8S", "GBASE 8S");
        Assert.assertContains(gbase,
                "created_at DATETIME YEAR TO SECOND DEFAULT CURRENT YEAR TO SECOND",
                "GBase target must keep the qualified CURRENT default");

        ColumnsInfo today = col("created_day", "DATETIME YEAR TO DAY", 0, 0, 0);
        today.setColDef("TODAY");
        String todaySql = TypeMapper.buildCreateTableScript(
                "ORACLE", "ORACLE", "T_TODAY", List.of(today),
                null, null, new ArrayList<>(), Map.of(), false, true,
                List.of(), "GBASE 8S", "KINGBASE");
        Assert.assertContains(todaySql,
                "\"CREATED_DAY\" TIMESTAMP DEFAULT CURRENT_DATE",
                "GBase TODAY must become CURRENT_DATE");
    }

    @Test
    public void gbase8sQualifiedSysdateDefaultSurvivesOracleMigration() {
        ColumnsInfo dateTime = col(
                "col1", "DATETIME YEAR TO FRACTION(5)", 0, 0, 0);
        dateTime.setColDef("SYSDATE year to second");
        List<String> warnings = new ArrayList<>();

        String sql = TypeMapper.buildCreateTableScript(
                "ORACLE", "ORACLE", "testdefault", List.of(dateTime),
                null, null, warnings, Map.of(), false, true, List.of(),
                "GBASE 8S", "ORACLE", false);

        Assert.assertContains(sql, "\"COL1\" TIMESTAMP(5) DEFAULT SYSDATE",
                "GBase 8s fraction DATETIME maps to TIMESTAMP(5) and qualified SYSDATE default survives Oracle migration");
        Assert.assertNotContains(sql, "DEFAULT SYSDATE YEAR TO",
                "Oracle target must receive bare SYSDATE");
        Assert.assertTrue(warnings.isEmpty(),
                "a normalized SYSDATE default must not emit a dropped-default warning");
    }

    @Test
    public void oracleSysdateDefaultUsesQualifiedCurrentForGbase8s() {
        ColumnsInfo dateTime = col("COL1", "DATE", 0, 0, 0);
        dateTime.setColDef("SYSDATE");
        List<String> warnings = new ArrayList<>();

        String sql = TypeMapper.buildCreateTableScript(
                "ORACLE", "GBASE 8S", "testdefault", List.of(dateTime),
                null, null, warnings, Map.of(), false, false, List.of(),
                "ORACLE", "GBASE 8S");

        Assert.assertContains(sql,
                "COL1 DATETIME YEAR TO SECOND DEFAULT CURRENT YEAR TO SECOND",
                "GBase 8s GBase mode must use a qualified CURRENT datetime default");
        Assert.assertNotContains(sql, "DEFAULT CURRENT_TIMESTAMP",
                "GBase 8s GBase mode must not use CURRENT_TIMESTAMP as a default");
        Assert.assertTrue(warnings.isEmpty(),
                "a valid GBase 8s current default must not emit a warning");
    }

    @Test
    public void gbaseMysqlModeUsesCurrentTimestampForQualifiedSysdateDefault() {
        ColumnsInfo dateTime = col(
                "col1", "DATETIME YEAR TO FRACTION(5)", 0, 0, 0);
        dateTime.setColDef("SYSDATE year to second");
        List<String> warnings = new ArrayList<>();

        String sql = TypeMapper.buildCreateTableScript(
                "ORACLE", "MYSQL", "testdefault", List.of(dateTime),
                null, null, warnings, Map.of(), true, false, List.of(),
                "GBASE 8S", "GBASE 8S", false);

        Assert.assertContains(sql,
                "`col1` DATETIME(5) DEFAULT CURRENT_TIMESTAMP(5)",
                "GBase 8s MySQL mode keeps FRACTION(5) precision and uses CURRENT_TIMESTAMP for a current datetime");
        Assert.assertNotContains(sql, "YEAR TO SECOND DEFAULT",
                "GBase 8s MySQL mode must not retain the GBase datetime qualifier in the default");
        Assert.assertTrue(warnings.isEmpty(),
                "a translated current datetime default must not emit a warning");
    }

    @Test
    public void kingbaseDropsVirtualStorageKeyword() {
        ColumnsInfo generated = col("T_SUM", "NUMBER", 0, 19, 0);
        generated.setGenerationExpression("T_INTEGER+100");
        generated.setGenerationStorage("VIRTUAL");

        String sql = TypeMapper.buildCreateTableScript(
                "ORACLE", "ORACLE", "T_GENERATED", List.of(generated), null, null,
                new ArrayList<>(), null, false, true, List.of(), "ORACLE", "KINGBASE");

        Assert.assertContains(sql, "GENERATED ALWAYS AS (T_INTEGER+100)",
                "Kingbase must keep the generated expression");
        Assert.assertNotContains(sql, "VIRTUAL",
                "Kingbase must not receive the Oracle VIRTUAL keyword");
        Assert.assertNotContains(sql, "STORED",
                "Kingbase must not replace VIRTUAL with STORED");
    }

    @Test
    public void oracleGeneratedExpressionsUseMysqlIdentifierQuotes() {
        ColumnsInfo total = col("T_SUM", "NUMBER", 0, 16, 0);
        total.setGenerationExpression("\"T_INTEGER\" + 100");
        total.setGenerationStorage("VIRTUAL");
        ColumnsInfo upperName = col("T_UPPER_NAME", "VARCHAR", 0, 64, 0);
        upperName.setGenerationExpression("UPPER(\"T_VARCHAR\")");
        upperName.setGenerationStorage("VIRTUAL");

        String sql = TypeMapper.buildCreateTableScript(
                "ORACLE", "MYSQL", "test_all_type", List.of(total, upperName),
                null, null, new ArrayList<>(), Map.of(), true, false,
                List.of(), "ORACLE", "MYSQL", false);

        Assert.assertContains(sql, "`t_sum`", "MySQL generated column name uses backticks");
        Assert.assertContains(sql,
                "GENERATED ALWAYS AS (`t_integer` + 100) VIRTUAL",
                "Oracle identifier quotes become MySQL backticks in numeric generated expression");
        Assert.assertContains(sql,
                "GENERATED ALWAYS AS (UPPER(`t_varchar`)) VIRTUAL",
                "Oracle identifier quotes become MySQL backticks in string generated expression");
        Assert.assertNotContains(sql, "_utf8mb4'T_INTEGER'",
                "generated expression must not turn column identifier into a string literal");
    }

    @Test
    public void gbaseMysqlGeneratedColumnsAndConstraintsSurviveMigration() {
        ColumnsInfo id = col("ID", "DECIMAL", 0, 19, 0);
        ColumnsInfo uniqueCode = col("UNIQUE_CODE", "VARCHAR", 0, 32, 0);
        ColumnsInfo total = col("T_SUM", "DECIMAL", 0, 16, 0);
        total.setGenerationExpression("100.");
        ColumnsInfo upperName = col("T_UPPER_NAME", "VARCHAR", 0, 64, 0);
        upperName.setGenerationExpression("'T_VARCHAR'");
        List<TableConstraint> constraints = List.of(
                new TableConstraint("UK_CODE", List.of(), "UNIQUE (`unique_code`)"),
                new TableConstraint("CK_INT", List.of(),
                        "CHECK (`t_integer` >= -1000000 )"));

        String sql = TypeMapper.buildCreateTableScript(
                "MYSQL", "ORACLE", "T_ALL_TYPE",
                List.of(id, uniqueCode, total, upperName), null, null,
                new ArrayList<>(), Map.of(), false, false, constraints,
                "GBASE 8S", "KINGBASE");

        Assert.assertContains(sql, "T_SUM NUMBER(16,0) GENERATED ALWAYS AS (100.)",
                "generated column expression must survive");
        Assert.assertContains(sql, "T_UPPER_NAME VARCHAR2(64) GENERATED ALWAYS AS ('T_VARCHAR')",
                "generated expression with literal must survive");
        Assert.assertContains(sql, "UNIQUE (UNIQUE_CODE)",
                "unique constraint must survive and drop MySQL backticks");
        Assert.assertContains(sql, "CHECK (T_INTEGER >= -1000000 )",
                "check constraint must survive and drop MySQL backticks");
    }

    @Test
    public void gbaseMysqlVarbinaryWhitelistMappingApplies() {
        ColumnsInfo binary = col("BIN_DATA", "VARBINARY", 0, 32, 0);
        String sql = TypeMapper.buildCreateTableScript(
                "MYSQL", "ORACLE", "T_BINARY", List.of(binary), null, null,
                new ArrayList<>(), Map.of("VARBINARY", "RAW(32)"),
                false, false, List.of(), "GBASE 8S", "KINGBASE");
        Assert.assertContains(sql, "BIN_DATA RAW(32)",
                "explicit VARBINARY mapping must override source type in whitelist mode");
    }

    @Test
    public void kingbaseOracleDefaultMappingAppliesWithoutUserOverrides() {
        ColumnsInfo raw = col("RAW_VALUE", "RAW", 32, 0, 0);

        String sql = TypeMapper.buildCreateTableScript(
                "ORACLE", "ORACLE", "T_DEFAULT_MAPPING",
                List.of(raw), null, null, new ArrayList<>(), Map.of(),
                false, true, List.of(), "ORACLE", "KINGBASE");

        Assert.assertContains(sql, "\"RAW_VALUE\" BYTEA",
                "Kingbase Oracle default mapping must convert RAW to BYTEA");
        Assert.assertNotContains(sql, "\"RAW_VALUE\" RAW",
                "RAW must not leak when default mapping is active");
    }

    @Test
    public void excludedSourceTypeKeepsSourceDeclaration() {
        ColumnsInfo raw = col("RAW_VALUE", "RAW", 32, 0, 0);

        String sql = TypeMapper.buildCreateTableScript(
                "ORACLE", "ORACLE", "T_EXCLUDED_MAPPING",
                List.of(raw), null, null, new ArrayList<>(), Map.of(),
                false, true, List.of(), "ORACLE", "KINGBASE", false,
                Set.of("RAW"));

        Assert.assertContains(sql, "\"RAW_VALUE\" RAW(32)",
                "an excluded mapping row must keep the source declaration");
        Assert.assertNotContains(sql, "BYTEA",
                "an excluded mapping row must not be default-converted");
    }

    @Test
    public void gbase8sMapsOracleDateToDatetimeInEverySqlMode() {
        ColumnsInfo oracleDate = col("created_at", "DATE", 0, 0, 0);
        Assert.assertEquals("DATETIME YEAR TO SECOND",
                TypeMapper.mapDefaultType("ORACLE", "ORACLE", "GBASE 8S",
                        oracleDate, new ArrayList<>()),
                "GBase Oracle mode Oracle DATE -> DATETIME YEAR TO SECOND");
        Assert.assertEquals("DATETIME YEAR TO SECOND",
                TypeMapper.mapDefaultType("ORACLE", "GBASE 8S", "GBASE 8S",
                        oracleDate, new ArrayList<>()),
                "GBase mode Oracle DATE -> DATETIME YEAR TO SECOND");
        Assert.assertEquals("DATE",
                TypeMapper.mapDefaultType("ORACLE", "ORACLE", "ORACLE",
                        oracleDate, new ArrayList<>()),
                "Real Oracle target keeps Oracle DATE");
        String oracleMode = TypeMapper.buildCreateTableScript(
                "ORACLE", "ORACLE", "t_date", List.of(oracleDate), null, null,
                new ArrayList<>(), null, false, false, List.of(), "GBASE 8S");
        Assert.assertContains(oracleMode,
                "CREATED_AT DATETIME YEAR TO SECOND",
                "GBase Oracle mode table uses physical DATETIME YEAR TO SECOND");
    }

    @Test
    public void gbase8sMapsLargeObjectsToByteAndTextInEverySqlMode() {
        ColumnsInfo payload = col("payload", "BLOB", 0, 0, 0);
        ColumnsInfo content = col("content", "CLOB", 0, 0, 0);
        ColumnsInfo legacyContent = col("legacy_content", "LONG", 0, 0, 0);
        ColumnsInfo legacyPayload = col("legacy_payload", "LONG RAW", 0, 0, 0);
        List<ColumnsInfo> columns =
                Arrays.asList(payload, content, legacyContent, legacyPayload);
        List<String> warnings = new ArrayList<>();

        String oracleMode = TypeMapper.buildCreateTableScript(
                "ORACLE", "ORACLE", "t_lob", columns, null, null, warnings,
                null, false, false, List.of(), "GBASE 8S");
        Assert.assertContains(oracleMode, "PAYLOAD BYTE", "GBase Oracle mode BLOB -> BYTE");
        Assert.assertContains(oracleMode, "CONTENT TEXT", "GBase Oracle mode CLOB -> TEXT");
        Assert.assertContains(oracleMode, "LEGACY_CONTENT TEXT", "GBase Oracle mode LONG -> TEXT");
        Assert.assertContains(oracleMode, "LEGACY_PAYLOAD BYTE",
                "GBase Oracle mode LONG RAW -> BYTE");
        Assert.assertNotContains(oracleMode, "PAYLOAD BLOB", "GBase must not use BLOB storage");
        Assert.assertNotContains(oracleMode, "CONTENT CLOB", "GBase must not use CLOB storage");

        String gbaseMode = TypeMapper.buildCreateTableScript(
                "ORACLE", "GBASE 8S", "t_lob", columns, null, null, warnings,
                null, false, false, List.of(), "GBASE 8S");
        Assert.assertContains(gbaseMode, "payload BYTE", "GBase mode BLOB -> BYTE");
        Assert.assertContains(gbaseMode, "content TEXT", "GBase mode CLOB -> TEXT");

        String oracleTarget = TypeMapper.buildCreateTableScript(
                "ORACLE", "ORACLE", "t_lob", columns, null, null, warnings,
                null, false, false, List.of(), "ORACLE");
        Assert.assertContains(oracleTarget, "PAYLOAD BLOB", "Oracle target keeps BLOB");
        Assert.assertContains(oracleTarget, "CONTENT CLOB", "Oracle target keeps CLOB");
    }

    @Test
    public void buildCreateTableForSqlserverUsesBracketTemplateWithoutAnsiWarning() {
        ColumnsInfo name = col("name", "VARCHAR", 0, 100, 0);

        List<String> warnings = new ArrayList<>();
        String sql = TypeMapper.buildCreateTableScript("SQLSERVER", "t_user",
                Collections.singletonList(name), null, null, warnings);

        Assert.assertContains(sql, "CREATE TABLE [t_user]", "SQLServer 表名使用方括号");
        Assert.assertContains(sql, "[name] NVARCHAR(100)", "SQLServer 列名方括号、类型按 SQLSERVER 映射");
        Assert.assertFalse(warnings.stream().anyMatch(w -> w.contains("未知目标平台 SQLSERVER")),
                "SQLServer 有专属类型映射，不应报未知目标平台警告: " + warnings);
    }

    @Test
    public void mysqlGeneratedExpressionDropsCharsetPrefixForGbase8s() {
        ColumnsInfo defaultValue = col("default_value", "FLOAT", 0, 0, 0);
        defaultValue.setGenerationExpression(
                "(case `cost_name` when _utf8mb3'io_block_read_cost' then 1.0"
                        + " when _utf8mb3'memory_block_read_cost' then 0.25 else NULL end)");
        defaultValue.setGenerationStorage("VIRTUAL");

        String sql = TypeMapper.buildCreateTableScript(
                "MYSQL", "MYSQL", "engine_cost", List.of(defaultValue),
                null, null, new ArrayList<>(), Map.of(), false, false, List.of(),
                "MYSQL", "GBASE 8S", false);

        Assert.assertNotContains(sql, "_utf8mb3", "GBase 8s must not receive the MySQL charset prefix");
        Assert.assertContains(sql, "when 'io_block_read_cost' then 1.0",
                "string literal is kept after dropping the charset prefix");
        Assert.assertContains(sql, "when 'memory_block_read_cost' then 0.25",
                "charset prefixes are dropped in every CASE branch");

        String mysqlSql = TypeMapper.buildCreateTableScript(
                "MYSQL", "MYSQL", "engine_cost", List.of(defaultValue),
                null, null, new ArrayList<>(), Map.of(), false, false, List.of(),
                "MYSQL", "MYSQL", false);
        Assert.assertContains(mysqlSql, "_utf8mb3'io_block_read_cost'",
                "MySQL target keeps the original charset prefix");
    }

    @Test
    public void mysqlGeneratedExpressionDropsCharsetPrefixWithEscapedQuotes() {
        ColumnsInfo defaultValue = col("default_value", "FLOAT", 0, 0, 0);
        defaultValue.setGenerationExpression(
                "(case `cost_name` when _utf8mb4\\'io_block_read_cost\\' then 1.0"
                        + " when _utf8mb4\\'memory_block_read_cost\\' then 0.25 else NULL end)");
        defaultValue.setGenerationStorage("VIRTUAL");

        String sql = TypeMapper.buildCreateTableScript(
                "MYSQL", "MYSQL", "engine_cost", List.of(defaultValue),
                null, null, new ArrayList<>(), Map.of(), false, false, List.of(),
                "MYSQL", "GBASE 8S", false);

        Assert.assertNotContains(sql, "_utf8mb4", "GBase 8s must not receive the MySQL charset prefix");
        Assert.assertNotContains(sql, "\\'", "MySQL escaped quotes are normalized to plain single quotes");
        Assert.assertContains(sql, "when 'io_block_read_cost' then 1.0",
                "string literal is kept after dropping the charset prefix");
        Assert.assertContains(sql, "when 'memory_block_read_cost' then 0.25",
                "all escaped charset prefixes are dropped");
    }
}
