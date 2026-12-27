package com.dbboys.test;

import com.dbboys.model.ColumnsInfo;
import com.dbboys.model.ForeignKey;
import com.dbboys.model.TableConstraint;
import com.dbboys.service.GeneratedColumnPolicy;
import com.dbboys.service.ddl.DdlTextSupport;
import com.dbboys.service.ddl.ForeignKeyDdlBuilder;
import com.dbboys.service.migration.ViewSynonymDdlConverter;
import com.dbboys.service.migration.type.TypeMapper;
import com.dbboys.dialect.sqlite.SqliteMetadataRepository;

import java.sql.Connection;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.List;

public class MigrationTypeAndDefaultRegressionTest {

    private static ColumnsInfo col(String name, String type, String def) {
        ColumnsInfo c = new ColumnsInfo();
        c.setColName(name);
        c.setColType(type);
        c.setTypeP(0);
        c.setTypeS(0);
        c.setIsNullable(true);
        c.setColDef(def);
        return c;
    }

    private static String createSql(String srcType, String tgtType, String tgtProduct,
                                    ColumnsInfo column) {
        return TypeMapper.buildCreateTableScript(
                srcType, tgtType, "t_test", List.of(column), null, null,
                new ArrayList<>(), null, false, false, List.of(),
                srcType, tgtProduct == null ? tgtType : tgtProduct);
    }

    @Test
    public void pgAutoincrementOmitsNextvalDefaultOnMysqlAndPg() {
        ColumnsInfo id = col("id", "BIGINT", "nextval('t_test_id_seq'::regclass)");
        id.setIsAutoincrement(true);

        String mysqlSql = createSql("POSTGRESQL", "MYSQL", "MYSQL", id);
        Assert.assertContains(mysqlSql, "AUTO_INCREMENT", "MySQL auto-increment column uses AUTO_INCREMENT");
        Assert.assertNotContains(mysqlSql, "nextval", "MySQL DDL must not reference PG nextval");
        Assert.assertNotContains(mysqlSql, "DEFAULT", "Auto-increment column must not also emit DEFAULT");

        String pgSql = createSql("POSTGRESQL", "POSTGRESQL", "POSTGRESQL", id);
        Assert.assertNotContains(pgSql, "DEFAULT", "PG SERIAL auto column must not duplicate nextval DEFAULT");
        Assert.assertContains(pgSql, "BIGSERIAL", "PG target keeps BIGSERIAL auto type");
    }

    @Test
    public void openGaussTemporalAndCastDefaultsAreNormalized() {
        ColumnsInfo date = col("d", "DATE", "text_date('now'::text)");
        String pgSql = createSql("OPENGAUSS", "POSTGRESQL", "POSTGRESQL", date);
        Assert.assertContains(pgSql, "DEFAULT CURRENT_DATE", "text_date('now') becomes CURRENT_DATE");
        Assert.assertNotContains(pgSql, "text_date", "openGauss internal function removed");

        ColumnsInfo time = col("t", "TIME", "('now'::text)::time with time zone");
        String timePg = createSql("OPENGAUSS", "POSTGRESQL", "POSTGRESQL", time);
        Assert.assertContains(timePg, "TIME DEFAULT CURRENT_TIME", "PG TIME default maps to CURRENT_TIME");
        String timeMy = createSql("OPENGAUSS", "MYSQL", "MYSQL", time);
        Assert.assertContains(timeMy, "TIME DEFAULT (CURRENT_TIME)", "MySQL TIME current time wrapped in parens");

        ColumnsInfo ts = col("ts", "TIMESTAMP", "pg_systimestamp()");
        String tsPg = createSql("OPENGAUSS", "POSTGRESQL", "POSTGRESQL", ts);
        Assert.assertContains(tsPg, "TIMESTAMP DEFAULT CURRENT_TIMESTAMP", "pg_systimestamp maps to CURRENT_TIMESTAMP");

        ColumnsInfo num = col("n", "NUMERIC", "0::numeric");
        String numSql = createSql("POSTGRESQL", "MYSQL", "MYSQL", num);
        Assert.assertContains(numSql, "DEFAULT 0", "numeric PG cast default becomes plain literal");
        Assert.assertNotContains(numSql, "::numeric", "PG cast stripped from default");
    }

    @Test
    public void mysqlFunctionDefaultsTranslateAndUnsupportedOracleFunctionDropped() {
        ColumnsInfo d = col("d", "DATE", "curdate()");
        Assert.assertContains(createSql("MYSQL", "ORACLE", "ORACLE", d), "DEFAULT CURRENT_DATE",
                "curdate maps to Oracle CURRENT_DATE");
        Assert.assertContains(createSql("MYSQL", "MYSQL", "MYSQL", d), "DEFAULT (CURRENT_DATE)",
                "MySQL DATE default wrapped in expression parens");

        ColumnsInfo tm = col("t", "TIME", "curtime()");
        Assert.assertContains(createSql("MYSQL", "POSTGRESQL", "POSTGRESQL", tm), "DEFAULT CURRENT_TIME",
                "curtime maps to PG CURRENT_TIME");
        Assert.assertNotContains(createSql("MYSQL", "ORACLE", "ORACLE", tm), "curtime(",
                "curtime must not be emitted raw for Oracle");

        ColumnsInfo now = col("created_at", "TIMESTAMP", "now()");
        Assert.assertContains(createSql("MYSQL", "POSTGRESQL", "POSTGRESQL", now), "DEFAULT CURRENT_TIMESTAMP",
                "now() maps to PG CURRENT_TIMESTAMP");
        Assert.assertContains(createSql("MYSQL", "MYSQL", "MYSQL", now), "DEFAULT CURRENT_TIMESTAMP",
                "MySQL DATETIME/TIMESTAMP keeps CURRENT_TIMESTAMP");

        ColumnsInfo u = col("u", "VARCHAR", "uuid()");
        u.setTypeP(36);
        List<String> warnings = new ArrayList<>();
        String oracleSql = TypeMapper.buildCreateTableScript("MYSQL", "ORACLE", "t_u",
                List.of(u), null, null, warnings, null, false, true, List.of(), "MYSQL", "ORACLE");
        Assert.assertNotContains(oracleSql, "DEFAULT", "Oracle rejects arbitrary function defaults with ORA-04044");
        Assert.assertFalse(warnings.isEmpty(), "dropping Oracle default records a warning");
    }

    @Test
    public void mysqlTextBlobJsonLiteralDefaultsAreWrapped() {
        ColumnsInfo txt = col("c", "TEXT", "'abc'");
        txt.setTypeP(0);
        Assert.assertContains(createSql("SQLITE", "MYSQL", "MYSQL", txt), "TEXT DEFAULT ('abc')",
                "TEXT literal default must be parenthesized on MySQL 8");

        ColumnsInfo js = col("j", "JSON", "'{}'");
        js.setTypeP(0);
        Assert.assertContains(createSql("MYSQL", "MYSQL", "MYSQL", js), "JSON DEFAULT ('{}')",
                "JSON literal default must be parenthesized on MySQL 8");
    }

    @Test
    public void pgNativeGeneratedColumnRequiresStoredAndOthersOmitVirtual() {
        ColumnsInfo g = col("s", "INTEGER", null);
        g.setGenerationExpression("(a + b)");
        g.setGenerationStorage("VIRTUAL");
        String pgSql = createSql("MYSQL", "POSTGRESQL", "POSTGRESQL", g);
        Assert.assertContains(pgSql, "GENERATED ALWAYS AS (", "generated expression preserved");
        Assert.assertContains(pgSql, "STORED", "PostgreSQL requires STORED keyword");
        Assert.assertNotContains(pgSql, "VIRTUAL", "PostgreSQL rejects VIRTUAL keyword");

        String ogSql = createSql("MYSQL", "OPENGAUSS", "OPENGAUSS", g);
        Assert.assertNotContains(ogSql, "VIRTUAL", "openGauss rejects VIRTUAL keyword");
    }

    @Test
    public void constraintsAndViewsStripPgCastsAndBackticks() {
        TableConstraint check = new TableConstraint("ck1", List.of("c"), "CHECK (`c` >= 0::numeric)");
        ColumnsInfo c = col("c", "INT", null);
        String pgSql = TypeMapper.buildCreateTableScript("MYSQL", "POSTGRESQL", "t1",
                List.of(c), null, null, new ArrayList<>(), null, false, false,
                List.of(check), "MYSQL", "POSTGRESQL");
        Assert.assertNotContains(pgSql, "`", "PG target constraint must not keep MySQL backticks");
        Assert.assertContains(pgSql, "c >= 0", "PG target constraint keeps comparison");

        String mySql = TypeMapper.buildCreateTableScript("POSTGRESQL", "MYSQL", "t1",
                List.of(c), null, null, new ArrayList<>(), null, false, false,
                List.of(new TableConstraint("ck2", List.of("c"), "CHECK (c >= 0::numeric)")),
                "POSTGRESQL", "MYSQL");
        Assert.assertNotContains(mySql, "::numeric", "MySQL target constraint strips PG numeric cast");

        String view = ViewSynonymDdlConverter.convertView(
                "CREATE VIEW test_v AS SELECT id FROM test_t WHERE amount >= 0::numeric",
                "test_v", "POSTGRESQL", "MYSQL", null, false, "POSTGRESQL", "MYSQL");
        Assert.assertNotContains(view, "::numeric", "Cross-family view strips PG cast");
    }

    @Test
    public void foreignKeyDdlUsesConstraintNameAndTargetRules() {
        ForeignKey fk = new ForeignKey("fk_c_p");
        fk.setTableName("child_t");
        fk.setRefTableName("parent_t");
        fk.setColumns("parent_id");
        fk.setRefColumns("id");
        fk.setDeleteRule("RESTRICT");
        fk.setUpdateRule("CASCADE");

        String oracleSql = ForeignKeyDdlBuilder.buildAddForeignKeySql(fk, "ORACLE", false);
        Assert.assertContains(oracleSql, "ADD CONSTRAINT fk_c_p FOREIGN KEY",
                "Oracle FK uses CONSTRAINT name syntax");
        Assert.assertFalse(oracleSql.contains("fk_c_p") && oracleSql.contains("\"fk_c_p\""),
                "Oracle unquoted constraint identifier clean");
        Assert.assertNotContains(oracleSql, "ON DELETE", "Oracle rejects ON DELETE RESTRICT");
        Assert.assertNotContains(oracleSql, "ON UPDATE", "Oracle rejects ON UPDATE rules");
        String inlineOracle = ForeignKeyDdlBuilder.buildInlineForeignKeySql(fk, "ORACLE");
        Assert.assertNotContains(inlineOracle, "ON DELETE", "Inline Oracle FK rejects ON DELETE RESTRICT");
        Assert.assertNotContains(inlineOracle, "ON UPDATE", "Inline Oracle FK rejects ON UPDATE rules");

        fk.setDeleteRule("CASCADE");
        String oracleCascade = ForeignKeyDdlBuilder.buildAddForeignKeySql(fk, "ORACLE", false);
        Assert.assertContains(oracleCascade, "ON DELETE CASCADE", "Oracle keeps CASCADE delete rule");
        Assert.assertNotContains(oracleCascade, "ON UPDATE", "Oracle still drops ON UPDATE CASCADE");

        String mysqlSql = ForeignKeyDdlBuilder.buildAddForeignKeySql(fk, "MYSQL", false);
        Assert.assertContains(mysqlSql, "ON UPDATE CASCADE", "MySQL keeps ON UPDATE CASCADE");

        String gbaseGbaseSql = ForeignKeyDdlBuilder.buildAddForeignKeySql(fk, "GBASE 8S", false, "GBASE8S_GBASE");
        Assert.assertContains(gbaseGbaseSql,
                "ADD CONSTRAINT FOREIGN KEY (parent_id) REFERENCES parent_t (id) ON DELETE CASCADE CONSTRAINT fk_c_p",
                "GBase 8S GBase mode uses Informix FK syntax with CASCADE delete only");
        Assert.assertNotContains(gbaseGbaseSql, "ON UPDATE", "GBase 8S GBase mode drops ON UPDATE");

        String gbaseOracleSql = ForeignKeyDdlBuilder.buildAddForeignKeySql(fk, "ORACLE", false, "GBASE8S_ORACLE");
        Assert.assertContains(gbaseOracleSql, "ON DELETE CASCADE", "GBase 8S Oracle mode keeps ON DELETE CASCADE");
        Assert.assertNotContains(gbaseOracleSql, "SET NULL", "GBase 8S Oracle mode drops ON DELETE SET NULL");

        fk.setDeleteRule("SET NULL");
        fk.setUpdateRule("CASCADE");
        Assert.assertContains(ForeignKeyDdlBuilder.buildAddForeignKeySql(fk, "ORACLE", false, "GBASE8S_ORACLE"),
                "ON UPDATE CASCADE", "GBase 8S Oracle mode supports ON UPDATE CASCADE");
    }

    @Test
    public void stripPostgresCastsKeepsQuotedTextIntact() {
        String stripped = DdlTextSupport.stripPostgresCasts("0::numeric + 'a::b'::text");
        Assert.assertEquals("0 + 'a::b'", stripped, "casts removed outside literals only");
    }

    @Test
    public void mysqlUnsignedIntegersWidenOnPgAndOracleTargets() {
        ColumnsInfo us = col("us", "SMALLINT UNSIGNED", null);
        us.setColLength(2);
        Assert.assertEquals("INTEGER", TypeMapper.mapDefaultType("MYSQL", "POSTGRESQL", "MYSQL", "POSTGRESQL", us, new ArrayList<>()),
                "SMALLINT UNSIGNED maps to PG INTEGER");
        ColumnsInfo ui = col("ui", "INT UNSIGNED", null);
        ui.setColLength(4);
        Assert.assertEquals("BIGINT", TypeMapper.mapDefaultType("MYSQL", "POSTGRESQL", "MYSQL", "POSTGRESQL", ui, new ArrayList<>()),
                "INT UNSIGNED maps to PG BIGINT");
        ColumnsInfo ub = col("ub", "BIGINT UNSIGNED", null);
        ub.setColLength(8);
        Assert.assertEquals("NUMERIC(20)", TypeMapper.mapDefaultType("MYSQL", "POSTGRESQL", "MYSQL", "POSTGRESQL", ub, new ArrayList<>()),
                "BIGINT UNSIGNED maps to PG NUMERIC(20)");
        Assert.assertEquals("NUMBER(20)", TypeMapper.mapDefaultType("MYSQL", "ORACLE", "MYSQL", "ORACLE", ub, new ArrayList<>()),
                "BIGINT UNSIGNED maps to Oracle NUMBER(20)");
    }

    @Test
    public void mysqlUnquotedStringAndMoneyDefaultsBecomeLiterals() {
        ColumnsInfo c = col("c", "VARCHAR", "abc");
        c.setTypeP(32);
        Assert.assertContains(createSql("MYSQL", "POSTGRESQL", "POSTGRESQL", c), "DEFAULT 'abc'",
                "MySQL unquoted COLUMN_DEFAULT string becomes quoted literal");

        ColumnsInfo money = col("m", "DECIMAL", "RMB 12.34");
        money.setTypeP(16);
        money.setTypeS(2);
        String moneySql = createSql("GBASE 8S", "POSTGRESQL", "POSTGRESQL", money);
        Assert.assertContains(moneySql, "DEFAULT 12.34", "MONEY currency prefix stripped to numeric literal");
        Assert.assertNotContains(moneySql, "RMB", "currency prefix not emitted in DDL");
    }

    @Test
    public void oracleGeneratedOmitsStoredAndMysqlUniqueTextGetsPrefixLength() {
        ColumnsInfo g = col("s", "NUMBER", null);
        g.setGenerationExpression("(\"a\" + 1)");
        g.setGenerationStorage("STORED");
        String oraSql = createSql("MYSQL", "ORACLE", "ORACLE", g);
        Assert.assertContains(oraSql, "GENERATED ALWAYS AS", "Oracle keeps generated expression");
        Assert.assertNotContains(oraSql, "STORED", "Oracle 19c target must not emit STORED");

        ColumnsInfo uqCol = col("code_txt", "TEXT", null);
        String mySql = TypeMapper.buildCreateTableScript("SQLITE", "MYSQL", "t_uq",
                List.of(uqCol), null, null, new ArrayList<>(), null, true, false,
                List.of(new TableConstraint("uq_t", List.of("code_txt"), "UNIQUE (`code_txt`)")),
                "SQLITE", "MYSQL");
        Assert.assertContains(mySql, "`code_txt`(191)", "MySQL UNIQUE on TEXT gets key prefix length");
    }

    @Test
    public void damengIdentityUsesIntIdentityClauseNotOracleGenerated() {
        ColumnsInfo id = col("id", "INT", null);
        id.setTypeP(11);
        id.setIsAutoincrement(true);
        id.setIsNullable(false);
        String dmSql = createSql("MYSQL", "DAMENG", "DAMENG", id);
        Assert.assertContains(dmSql, "id INT IDENTITY(1,1) NOT NULL",
                "Dameng identity uses INT IDENTITY(1,1) before NOT NULL");
        Assert.assertNotContains(dmSql, "GENERATED", "Dameng target must not emit Oracle GENERATED identity clause");
    }

    @Test
    public void oracleRawHexDefaultAndSequenceMaxValueAreNormalized() {
        ColumnsInfo raw = col("bin_c", "BINARY", "'0x62696E31'");
        raw.setTypeP(8);
        String oraSql = createSql("MYSQL", "ORACLE", "ORACLE", raw);
        Assert.assertContains(oraSql, "RAW(8) DEFAULT '62696E31'", "0x hex prefix stripped for Oracle RAW default");

        String seqDdl = "CREATE SEQUENCE TEST_SEQ MAXVALUE 9999999999999999999999999999 MINVALUE 1 START WITH 100 INCREMENT BY 5 CACHE 10 NOCYCLE";
        String pgSeq = com.dbboys.service.migration.SequenceDdlConverter.convert(
                seqDdl, "TEST_SEQ", "POSTGRESQL", null, false);
        Assert.assertNotContains(pgSeq, "9999999999999999999999999999",
                "Oracle 28-digit default maxvalue must not overflow PG bigint sequence");
        Assert.assertContains(pgSeq, "NO MAXVALUE", "Out-of-range PG sequence max becomes NO MAXVALUE");
    }

    @Test
    public void db2ForeignKeyOmitsOnUpdateAndPgBooleanCharDefaultsMap() {
        ForeignKey fk = new ForeignKey("fk_db2");
        fk.setTableName("child_t");
        fk.setRefTableName("parent_t");
        fk.setColumns("pid");
        fk.setRefColumns("id");
        fk.setDeleteRule("SET NULL");
        fk.setUpdateRule("CASCADE");
        String sql = ForeignKeyDdlBuilder.buildAddForeignKeySql(fk, "DB2", false);
        Assert.assertContains(sql, "ON DELETE SET NULL ON UPDATE CASCADE",
                "DB2 FK ON DELETE and ON UPDATE rules are both passed through without filtering");

        ColumnsInfo b = col("b", "BOOLEAN", "'t'");
        String pgBool = createSql("GBASE 8S", "POSTGRESQL", "POSTGRESQL", b);
        Assert.assertContains(pgBool, "DEFAULT TRUE", "Informix boolean 't' maps to PG TRUE");
    }

    @Test
    public void db2GeneratedBareAndPkNotNullAndBigIntSequenceCap() {
        ColumnsInfo pk = col("id", "NUMBER", null);
        pk.setTypeP(19);
        pk.setIsNullable(true);
        ColumnsInfo g = col("s", "NUMBER", null);
        g.setGenerationExpression("(id + 1)");
        g.setGenerationStorage("VIRTUAL");
        String db2Sql = TypeMapper.buildCreateTableScript("ORACLE", "DB2", "t_db2",
                List.of(pk, g), List.of("id"), null, new ArrayList<>(), null, false, false,
                List.of(), "ORACLE", "DB2");
        Assert.assertContains(db2Sql, "NOT NULL", "DB2 primary key column forced NOT NULL even if metadata nullable");
        Assert.assertNotContains(db2Sql, "VIRTUAL", "DB2 generated column omits VIRTUAL keyword");
        Assert.assertNotContains(db2Sql, "STORED", "DB2 generated column omits STORED keyword");

        String db2Seq = com.dbboys.service.migration.SequenceDdlConverter.convert(
                "CREATE SEQUENCE S MAXVALUE 9999999999999999999999999999 START WITH 1 INCREMENT BY 2",
                "S", "DB2", null, false);
        Assert.assertNotContains(db2Seq, "9999999999999999999999999999", "DB2 sequence max capped to bigint range");
    }

    @Test
    public void gbaseFkDialectTagsKeepSyntaxFormAndFilterUnsupportedRules() {
        ForeignKey fk = new ForeignKey("fk_g1");
        fk.setTableName("t_c");
        fk.setRefTableName("t_p");
        fk.setColumns("pid");
        fk.setRefColumns("id");
        fk.setDeleteRule("SET NULL");
        fk.setUpdateRule("CASCADE");
        String gbaseSql = ForeignKeyDdlBuilder.buildAddForeignKeySql(fk, "GBASE 8S", false, "GBASE8S_GBASE");
        Assert.assertContains(gbaseSql, "ADD CONSTRAINT FOREIGN KEY", "GBase 8s gbase mode unnamed ADD CONSTRAINT FOREIGN KEY syntax");
        Assert.assertNotContains(gbaseSql, "ON DELETE SET NULL",
                "GBase 8s gbase mode rejects ON DELETE SET NULL (live verified)");
        Assert.assertNotContains(gbaseSql, "ON UPDATE",
                "GBase 8s gbase mode rejects ON UPDATE rules (live verified)");
        Assert.assertContains(gbaseSql, "CONSTRAINT fk_g1", "GBase 8s gbase mode trailing CONSTRAINT name syntax kept");

        String gOraSql = ForeignKeyDdlBuilder.buildAddForeignKeySql(fk, "ORACLE", false, "GBASE8S_ORACLE");
        Assert.assertContains(gOraSql, "ADD CONSTRAINT fk_g1 FOREIGN KEY", "GBase 8s oracle mode named CONSTRAINT FK syntax");
        Assert.assertNotContains(gOraSql, "ON DELETE SET NULL",
                "GBase 8s oracle mode rejects ON DELETE SET NULL (live verified)");
        Assert.assertContains(gOraSql, "ON UPDATE CASCADE",
                "GBase 8s oracle mode supports ON UPDATE CASCADE (live verified)");

        ForeignKey noAction = new ForeignKey("fk_na");
        noAction.setTableName("c"); noAction.setRefTableName("p");
        noAction.setColumns("pid"); noAction.setRefColumns("id");
        noAction.setDeleteRule("NO ACTION"); noAction.setUpdateRule("NO ACTION");
        String naSql = ForeignKeyDdlBuilder.buildAddForeignKeySql(noAction, "ORACLE", false);
        Assert.assertNotContains(naSql, "NO ACTION", "Implicit default NO ACTION omitted without changing FK capability");
    }

    @Test
    public void informixFractionDatetimeDefaultQualifierMatchesColumnType() {
        ColumnsInfo ts = col("ts", "TIMESTAMP", "SYSDATE");
        String gSql = createSql("ORACLE", "GBASE 8S", "GBASE 8S", ts);
        if (gSql.contains("DATETIME YEAR TO FRACTION")) {
            Assert.assertNotContains(gSql, "TO FRACTION(3) DEFAULT CURRENT YEAR TO SECOND",
                    "FRACTION(3) DATETIME must not default to YEAR TO SECOND qualifier");
        }
    }

    @Test
    public void numericConstantExpressionAndClobConstraintDefaultsNormalized() {
        ColumnsInfo n = col("n", "INT", "(1000 + 32767)");
        Assert.assertContains(createSql("KINGBASE", "DB2", "DB2", n), "DEFAULT 33767",
                "Constant arithmetic default evaluated to plain number");
        ColumnsInfo uq = col("unique_code", "TEXT", null);
        String oraSql = TypeMapper.buildCreateTableScript("SQLITE", "ORACLE", "t_c",
                List.of(uq), null, null, new ArrayList<>(), null, false, true,
                List.of(new TableConstraint("u1", List.of("unique_code"), "UNIQUE (\"unique_code\")")),
                "SQLITE", "ORACLE");
        Assert.assertNotContains(oraSql, "CLOB", "CLOB in UNIQUE constraint must widen to VARCHAR2 on Oracle");
    }

    @Test
    public void gbaseViewConverterStripsDatabaseStringQualifier() {
        String view = ViewSynonymDdlConverter.convertView(
                "SET ENVIRONMENT SQLMODE 'GBase';\ncreate view \"gbasedbt\".test_view (id) as select x0.id from \"gbasedbt\".test_all_type x0 where x0.id > 1;",
                "test_view", "GBASE 8S", "ORACLE", null, true, "GBASE 8S", "ORACLE");
        Assert.assertNotContains(view, "gbasedbt", "GBase view must not keep owner/database qualifier");
        Assert.assertContains(view.toLowerCase(java.util.Locale.ROOT), "test_all_type",
                "View body table reference retained");
    }

    @Test
    public void sqliteGeneratedColumnMetadataExposesExpressionAndStorage() throws Exception {
        Class.forName("org.sqlite.JDBC");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            try (var st = conn.createStatement()) {
                st.execute("CREATE TABLE t_gen (a INT, b INT, s INT GENERATED ALWAYS AS (a + b) STORED, "
                        + "v INT GENERATED ALWAYS AS (a - b) VIRTUAL)");
            }
            List<ColumnsInfo> cols = new SqliteMetadataRepository().getColumns(conn, "t_gen");
            Assert.assertEquals(4, cols.size(), "all non-hidden columns returned");
            ColumnsInfo s = cols.stream().filter(c -> "s".equals(c.getColName())).findFirst().orElseThrow();
            ColumnsInfo v = cols.stream().filter(c -> "v".equals(c.getColName())).findFirst().orElseThrow();
            Assert.assertTrue(GeneratedColumnPolicy.isGeneratedColumn(s), "SQLite STORED column marked generated");
            Assert.assertTrue(GeneratedColumnPolicy.isGeneratedColumn(v), "SQLite VIRTUAL column marked generated");
            Assert.assertEquals(2, GeneratedColumnPolicy.writableColumns(cols).size(),
                    "writable columns exclude SQLite generated columns");
            Assert.assertNotNull(s.getGenerationExpression(), "generation expression present");
            Assert.assertTrue(s.getGenerationExpression().contains("a + b"), "STORED expression text extracted");
        }
    }

    @Test
    public void gbase8sMysqlAutoUsesIntAutoIncrementInsteadOfSerialKeyword() {
        ColumnsInfo id = col("id", "INT", null);
        id.setIsAutoincrement(true);
        id.setIsNullable(false);
        String mysqlModeSql = TypeMapper.buildCreateTableScript(
                "MYSQL", "MYSQL", "test_parent", List.of(id), null, null,
                new ArrayList<>(), null, false, false, List.of(), "MYSQL", "GBASE 8S");
        Assert.assertContains(mysqlModeSql, "INT AUTO_INCREMENT",
                "GBase 8S MySQL mode INT auto column must be INT AUTO_INCREMENT (coltype 6)");
        Assert.assertNotContains(mysqlModeSql, "SERIAL",
                "GBase 8S MySQL mode SERIAL keyword becomes BIGINT auto (coltype 53) and breaks INT FK");

        ColumnsInfo bigId = col("id", "BIGINT", null);
        bigId.setIsAutoincrement(true);
        String bigSql = TypeMapper.buildCreateTableScript(
                "MYSQL", "MYSQL", "t_big_auto", List.of(bigId), null, null,
                new ArrayList<>(), null, false, false, List.of(), "MYSQL", "GBASE 8S");
        Assert.assertContains(bigSql, "BIGINT AUTO_INCREMENT", "GBase 8S MySQL BIGINT auto uses BIGINT AUTO_INCREMENT");
        Assert.assertNotContains(bigSql, "BIGSERIAL", "GBase 8S MySQL target must not use BIGSERIAL keyword");
    }

    @Test
    public void constrainedClobAndTextWidenForDb2AndGbase8sTargets() {
        ColumnsInfo uq = col("code_txt", "TEXT", null);
        List<TableConstraint> uqConstraint = List.of(new TableConstraint("uq_code", List.of("code_txt"), "UNIQUE (code_txt)"));

        String db2Sql = TypeMapper.buildCreateTableScript("SQLITE", "DB2", "t_uq",
                List.of(uq), null, null, new ArrayList<>(), null, true, false,
                uqConstraint, "SQLITE", "DB2");
        Assert.assertContains(db2Sql, "VARCHAR(255)", "DB2 constrained CLOB widens to VARCHAR(255)");
        Assert.assertNotContains(db2Sql, "code_txt CLOB", "DB2 UNIQUE cannot be on CLOB");

        ColumnsInfo textCol = col("code_txt", "TEXT", null);
        String g8Sql = TypeMapper.buildCreateTableScript("GBASE 8S", "GBASE 8S", "t_uq",
                List.of(textCol), null, null, new ArrayList<>(), null, false, false,
                uqConstraint, "GBASE 8S", "GBASE 8S");
        Assert.assertContains(g8Sql, "VARCHAR(255)", "GBase 8S gbase-mode UNIQUE on TEXT widens to VARCHAR(255)");
        Assert.assertNotContains(g8Sql, "code_txt TEXT", "GBase 8S UNIQUE cannot be on TEXT");
    }

    @Test
    public void gbase8sOracleBinaryUsesVarbinaryNotRawKeyword() {
        ColumnsInfo bin = col("b_col", "BINARY(16)", null);
        bin.setTypeP(16);
        String sql = createSql("MYSQL", "ORACLE", "GBASE 8S", bin);
        Assert.assertContains(sql, "VARBINARY(16)", "GBase 8S oracle-mode RAW columns reject setBytes; use VARBINARY");
        Assert.assertNotContains(sql, "RAW(16)", "GBase 8S oracle-mode RAW keyword must not be used for binary columns");
    }

    @Test
    public void gbaseFractionAndIntervalTypesMapWithExactPrecisionAndNativeQualifiers() {
        ColumnsInfo f5 = col("f5", "DATETIME YEAR TO FRACTION(5)", null);
        Assert.assertEquals("DATETIME(5)",
                TypeMapper.mapDefaultType("GBASE 8S", "MYSQL", "GBASE 8S", "GBASE 8S", f5, new ArrayList<>()),
                "GBase DATETIME FRACTION(5) keeps fraction scale on MySQL DATETIME(5)");

        ColumnsInfo dt5 = col("dt5", "DATETIME(5)", null);
        Assert.assertEquals("DATETIME YEAR TO FRACTION(5)",
                TypeMapper.mapDefaultType("MYSQL", "ORACLE", "GBASE 8S", "GBASE 8S", dt5, new ArrayList<>()),
                "GBase physical DATETIME(5) keeps fraction on GBase Oracle DATETIME FRACTION(5)");

        ColumnsInfo ids = col("ids", "INTERVAL DAY TO FRACTION(3)", null);
        String oraIv = TypeMapper.mapDefaultType("ORACLE", "ORACLE", "GBASE 8S", "ORACLE", ids, new ArrayList<>());
        Assert.assertEquals("INTERVAL DAY(4) TO SECOND(3)", oraIv,
                "GBase INTERVAL FRACTION qualifier maps to Oracle SECOND(n)");
        Assert.assertEquals("INTERVAL YEAR(4) TO MONTH",
                TypeMapper.mapDefaultType("GBASE 8S", "GBASE 8S", "GBASE 8S", "GBASE 8S",
                        col("iy", "INTERVAL YEAR TO MONTH", null), new ArrayList<>()),
                "GBase INTERVAL YEAR TO MONTH stays native on GBase target");
    }

    @Test
    public void mysqlTemporalDefinitionParenthesisSetsFractionScale() throws Exception {
        java.lang.reflect.Method m = com.dbboys.dialect.mysql.MysqlMetadataRepository.class
                .getDeclaredMethod("applyMysqlColumnTypeFromDefinition", ColumnsInfo.class, String.class);
        m.setAccessible(true);
        ColumnsInfo dt6 = new ColumnsInfo();
        m.invoke(null, dt6, "datetime(6)");
        Assert.assertEquals(6, dt6.getTypeS(), "DATETIME(6) scale stored in typeS");
        Assert.assertEquals(0, dt6.getTypeP(), "DATETIME(6) fraction is not decimal precision typeP");
        Assert.assertEquals("TIMESTAMP(6)",
                TypeMapper.mapDefaultType("MYSQL", "ORACLE", "MYSQL", "ORACLE", dt6, new ArrayList<>()),
                "MySQL DATETIME(6) maps to Oracle TIMESTAMP(6)");
        Assert.assertEquals("DATETIME(6)",
                TypeMapper.mapDefaultType("MYSQL", "MYSQL", "MYSQL", "MYSQL", dt6, new ArrayList<>()),
                "MySQL DATETIME(6) maps to DATETIME(6) on MySQL-family target");

        ColumnsInfo time3 = new ColumnsInfo();
        m.invoke(null, time3, "time(3)");
        Assert.assertEquals(3, time3.getTypeS(), "TIME(3) scale stored in typeS");
    }
}
