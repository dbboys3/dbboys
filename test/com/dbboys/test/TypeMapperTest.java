package com.dbboys.test;

import com.dbboys.model.ColumnsInfo;
import com.dbboys.service.migration.TableMapping;
import com.dbboys.service.migration.TypeMapper;
import com.dbboys.service.migration.TypeMapper.GenericType;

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
        Assert.assertEquals("LVARCHAR(300)",
                TypeMapper.toTargetType("GBASE 8S", GenericType.VARCHAR,
                        col("c", "VARCHAR2", 0, 300, 0), warnings), "LVARCHAR(300)");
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
        // 超长 VARCHAR -> TEXT + warning
        Assert.assertEquals("TEXT",
                TypeMapper.toTargetType("MYSQL", GenericType.VARCHAR,
                        col("vc", "VARCHAR2", 0, 20000, 0), warnings), "超长 VARCHAR->TEXT");
        assertWarningContains(warnings, "TEXT", "超长 VARCHAR 应有 warning");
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
                warnings, null, null, true);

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
        Assert.assertContains(sql, "\"NICKNAME\" CLOB", "超长 VARCHAR2 兜底 CLOB");
        Assert.assertContains(sql, "PRIMARY KEY (\"ID\")", "内联主键");
        assertWarningContains(warnings, "CLOB", "超长 VARCHAR2 应有 warning");
    }

    @Test
    public void buildCreateTableForSqliteSkipsUnsupported() {
        ColumnsInfo id = col("id", "INT", 0, 0, 0);
        id.setIsNullable(false);
        id.setIsAutoincrement(true);
        ColumnsInfo note = col("note", "VARCHAR", 0, 50, 0);
        note.setColComm("备注");
        // 复杂默认值表达式应被丢弃并告警
        note.setColDef("upper('x')");

        List<String> warnings = new ArrayList<>();
        String sql = TypeMapper.buildCreateTableScript("SQLITE", "t_note",
                Arrays.asList(id, note), Collections.singletonList("id"), "便签表", warnings);

        Assert.assertContains(sql, "id INTEGER NOT NULL", "SQLite 整数亲和性");
        Assert.assertContains(sql, "note TEXT", "SQLite 文本亲和性");
        Assert.assertNotContains(sql, "COMMENT", "SQLite 不输出注释");
        Assert.assertNotContains(sql, "DEFAULT upper", "复杂默认值被丢弃");
        assertWarningContains(warnings, "自增", "SQLite 自增应有 warning");
        assertWarningContains(warnings, "注释", "SQLite 注释应有 warning");
        assertWarningContains(warnings, "默认值", "复杂默认值应有 warning");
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
    // buildCreateTableScript + TableMapping（自定义数据映射）
    // ------------------------------------------------------------------

    @Test
    public void mappingExcludesColumnsAndPrimaryKey() {
        ColumnsInfo id = col("id", "INT", 11, 0, 0);
        id.setIsNullable(false);
        ColumnsInfo name = col("name", "VARCHAR", 0, 100, 0);
        ColumnsInfo secret = col("secret", "VARCHAR", 0, 50, 0);

        List<String> warnings = new ArrayList<>();
        TableMapping mapping = new TableMapping(Set.of("secret", "id"), Map.of());
        String sql = TypeMapper.buildCreateTableScript("MYSQL", "MYSQL", "t_user",
                Arrays.asList(id, name, secret), Collections.singletonList("id"), null,
                warnings, mapping);

        Assert.assertNotContains(sql, "secret", "排除列不生成");
        Assert.assertNotContains(sql, "PRIMARY KEY", "主键列被排除后不生成 PRIMARY KEY");
        Assert.assertContains(sql, "name VARCHAR(100)", "保留列正常生成");
    }

    @Test
    public void mappingKeepsPrimaryKeyWhenOtherColumnExcluded() {
        ColumnsInfo id = col("id", "INT", 11, 0, 0);
        ColumnsInfo secret = col("secret", "VARCHAR", 0, 50, 0);

        List<String> warnings = new ArrayList<>();
        TableMapping mapping = new TableMapping(Set.of("secret"), Map.of());
        String sql = TypeMapper.buildCreateTableScript("MYSQL", "MYSQL", "t_user",
                Arrays.asList(id, secret), Collections.singletonList("id"), null,
                warnings, mapping);

        Assert.assertContains(sql, "PRIMARY KEY (id)", "主键列未被排除时保留 PRIMARY KEY");
    }

    @Test
    public void mappingOverrideTypeUsedVerbatim() {
        ColumnsInfo amount = col("amount", "NUMBER", 0, 10, 2);

        List<String> warnings = new ArrayList<>();
        TableMapping mapping = new TableMapping(Set.of(), Map.of("AMOUNT", "DECIMAL(19,4)"));
        String sql = TypeMapper.buildCreateTableScript("ORACLE", "MYSQL", "t_pay",
                Collections.singletonList(amount), null, null, warnings, mapping);

        Assert.assertContains(sql, "amount DECIMAL(19,4)", "覆盖类型原样使用（列名大小写不敏感）");
        assertWarningContains(warnings, "自定义目标类型", "覆盖应有中文说明 warning");
    }

    @Test
    public void mappingAllColumnsExcludedThrows() {
        TableMapping mapping = new TableMapping(Set.of("a", "b"), Map.of());
        try {
            TypeMapper.buildCreateTableScript("MYSQL", "MYSQL", "t",
                    Arrays.asList(col("a", "INT", 0, 0, 0), col("b", "INT", 0, 0, 0)),
                    null, null, new ArrayList<>(), mapping);
            Assert.fail("全部列被排除应抛 IllegalArgumentException");
        } catch (IllegalArgumentException e) {
            Assert.assertContains(e.getMessage(), "all columns excluded", "异常消息");
        }
    }

    @Test
    public void nullMappingBehavesLikeBefore() {
        ColumnsInfo id = col("id", "INT", 11, 0, 0);
        id.setIsNullable(false);

        List<String> warnings = new ArrayList<>();
        String sql = TypeMapper.buildCreateTableScript("MYSQL", "MYSQL", "t_u",
                Collections.singletonList(id), Collections.singletonList("id"), null,
                warnings, null);

        Assert.assertContains(sql, "id INT NOT NULL", "null 映射列正常生成");
        Assert.assertContains(sql, "PRIMARY KEY (id)", "null 映射主键正常生成");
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
        Assert.assertEquals("TINYINT",
                TypeMapper.toTargetType("SQLSERVER", GenericType.TINYINT,
                        col("c", "NUMBER", 0, 3, 0), warnings), "TINYINT");
        Assert.assertEquals("INT",
                TypeMapper.toTargetType("SQLSERVER", GenericType.INTEGER,
                        col("c", "NUMBER", 0, 9, 0), warnings), "INTEGER->INT");
        Assert.assertEquals("DECIMAL(10,2)",
                TypeMapper.toTargetType("SQLSERVER", GenericType.DECIMAL,
                        col("c", "NUMBER", 0, 10, 2), warnings), "DECIMAL(10,2)");
        Assert.assertEquals("NVARCHAR(100)",
                TypeMapper.toTargetType("SQLSERVER", GenericType.VARCHAR,
                        col("c", "VARCHAR2", 0, 100, 0), warnings), "VARCHAR->NVARCHAR");
        Assert.assertEquals("NVARCHAR(MAX)",
                TypeMapper.toTargetType("SQLSERVER", GenericType.VARCHAR,
                        col("c", "VARCHAR2", 0, 5000, 0), warnings), "超长 VARCHAR->NVARCHAR(MAX)");
        Assert.assertEquals("NVARCHAR(MAX)",
                TypeMapper.toTargetType("SQLSERVER", GenericType.CLOB,
                        col("c", "CLOB", 0, 0, 0), warnings), "CLOB->NVARCHAR(MAX)");
        Assert.assertEquals("DATETIME",
                TypeMapper.toTargetType("SQLSERVER", GenericType.TIMESTAMP,
                        col("c", "TIMESTAMP", 0, 0, 0), warnings), "TIMESTAMP->DATETIME");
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
                "id NUMBER(10) GENERATED BY DEFAULT ON NULL AS IDENTITY NOT NULL", "Dameng 自增列");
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
        Assert.assertContains(sql, "name LVARCHAR(300)", "超 255 的 VARCHAR 改 LVARCHAR");
        Assert.assertContains(sql, "COMMENT ON TABLE t_user IS '用户表'", "GBase 8S 表注释语句");
        Assert.assertContains(sql, "COMMENT ON COLUMN t_user.name IS '姓名'", "GBase 8S 列注释语句");
        Assert.assertNotContains(sql, "注释已跳过", "GBase 8S 不应跳过注释");
    }

    @Test
    public void buildCreateTableForSqlserverWarnsAnsiFallback() {
        ColumnsInfo name = col("name", "VARCHAR", 0, 100, 0);

        List<String> warnings = new ArrayList<>();
        String sql = TypeMapper.buildCreateTableScript("SQLSERVER", "t_user",
                Collections.singletonList(name), null, null, warnings);

        // 列类型仍按 SQLSERVER 分支映射，但建表脚本没有 SQLSERVER 专属模板（按 ANSI 近似生成）
        Assert.assertContains(sql, "name NVARCHAR(100)", "列类型按 SQLSERVER 映射");
        assertWarningContains(warnings, "未知目标平台 SQLSERVER", "ANSI 兜底应有 warning");
    }
}
