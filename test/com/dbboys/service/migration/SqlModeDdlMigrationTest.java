package com.dbboys.service.migration;

import com.dbboys.core.PlatformCapability;
import com.dbboys.model.Index;
import com.dbboys.model.ForeignKey;
import com.dbboys.model.ColumnsInfo;
import com.dbboys.model.Connect;
import com.dbboys.model.Sql;
import com.dbboys.core.SqlParser;
import com.dbboys.core.DatabasePlatforms;
import com.dbboys.service.ddl.ForeignKeyDdlBuilder;
import com.dbboys.dialect.oracle.OracleSqlParser;
import com.dbboys.dialect.oracle.OracleDialect;
import com.dbboys.dialect.gbase8s.Gbase8sDialect;
import com.dbboys.dialect.kingbase.KingbaseDialect;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;
import com.dbboys.service.migration.type.TypeMapper;

/** GBase 8s SQLMODE prefixes must not hide the real index/sequence/trigger DDL. */
public class SqlModeDdlMigrationTest {

    @Test
    public void removesStandaloneAndInlineSqlModeSettings() {
        String ddl = """
                SET ENVIRONMENT SQLMODE 'Oracle';
                CREATE TRIGGER trg_test INSERT ON test_table
                SET ENVIRONMENT SQLMODE 'MySQL'; CREATE INDEX idx_test ON test_table(c1);
                """;

        String cleaned = SqlModeDdlSupport.removeSetEnvironmentSqlMode(ddl);

        Assert.assertNotContains(cleaned, "SET ENVIRONMENT SQLMODE", "SQLMODE settings removed");
        Assert.assertContains(cleaned, "CREATE TRIGGER trg_test", "trigger DDL retained");
        Assert.assertContains(cleaned, "CREATE INDEX idx_test", "inline DDL retained");
    }

    @Test
    public void removesOracleIdentifierQuotesWithoutTouchingStringsOrComments() {
        String ddl = """
                CREATE INDEX "IDX_TEST" ON "EMP_T" ("EMP_NAME");
                -- keep "-- comment--"
                CREATE OR REPLACE TRIGGER "TRG_EMP" BEFORE INSERT ON "EMP_T"
                BEGIN
                  :NEW."EMP_NAME" := 'keep "string"';
                END;
                /
                """;

        String cleaned = SqlModeDdlSupport.removeOracleDoubleQuotedIdentifiers(ddl);

        Assert.assertContains(cleaned, "CREATE INDEX IDX_TEST ON EMP_T (EMP_NAME);",
                "index identifiers unquoted");
        Assert.assertContains(cleaned, "TRIGGER TRG_EMP", "trigger name unquoted");
        Assert.assertContains(cleaned, ":NEW.EMP_NAME", "trigger column unquoted");
        Assert.assertContains(cleaned, "'keep \"string\"'", "string literal preserved");
        Assert.assertContains(cleaned, "-- keep \"-- comment--\"", "comment preserved");
    }

    @Test
    public void removesOracleEditionModifiersForGbaseOracleMode() {
        String ddl = """
                CREATE OR REPLACE EDITIONABLE TYPE BODY t_emp_obj AS
                BEGIN
                  NULL;
                END;
                /
                CREATE OR REPLACE NONEDITIONABLE VIEW v_emp AS SELECT 'EDITIONABLE' FROM dual;
                CREATE OR REPLACE EDITIONING TRIGGER trg_emp BEFORE INSERT ON emp_t
                BEGIN
                  NULL;
                END;
                /
                -- EDITIONABLE comment
                """;

        String cleaned = SqlModeDdlSupport.removeOracleEditionModifiers(ddl);

        Assert.assertNotContains(cleaned, "EDITIONABLE TYPE", "type modifier removed");
        Assert.assertNotContains(cleaned, "NONEDITIONABLE VIEW", "view modifier removed");
        Assert.assertNotContains(cleaned, "EDITIONING TRIGGER", "trigger modifier removed");
        Assert.assertContains(cleaned, "CREATE OR REPLACE TYPE BODY", "type body retained");
        Assert.assertContains(cleaned, "CREATE OR REPLACE VIEW", "view retained");
        Assert.assertContains(cleaned, "CREATE OR REPLACE TRIGGER", "trigger retained");
        Assert.assertContains(cleaned, "SELECT 'EDITIONABLE'", "string literal preserved");
        Assert.assertContains(cleaned, "-- EDITIONABLE comment", "comment preserved");
    }

    @Test
    public void removesOwnerFromPackageAndTypeHeaders() {
        String ddl = """
                CREATE OR REPLACE EDITIONABLE PACKAGE BODY "TESTUSER"."EMP_PKG" AS
                  PROCEDURE p IS
                  BEGIN
                    "TESTUSER"."EMP_T"."COL1" := 1;
                  END;
                END;
                /
                CREATE OR REPLACE TYPE "TESTUSER"."EMP_TYPE" AS OBJECT (
                  id NUMBER
                );
                /
                """;

        String cleaned = SqlModeDdlSupport.removeOwnerQualifiers(
                ddl, java.util.List.of("testuser"));

        Assert.assertContains(cleaned, "PACKAGE BODY \"EMP_PKG\"",
                "package owner removed");
        Assert.assertContains(cleaned, "TYPE \"EMP_TYPE\"", "type owner removed");
        Assert.assertNotContains(cleaned, "\"TESTUSER\".", "owner qualifier removed globally");
    }

    @Test
    public void oracleEditionModifierIsRemovedForEveryNonOracleProduct() {
        Assert.assertTrue(SqlModeDdlSupport.shouldRemoveOracleEdition("ORACLE", "KINGBASE"),
                "Oracle to Kingbase Oracle mode");
        Assert.assertTrue(SqlModeDdlSupport.shouldRemoveOracleEdition("ORACLE", "GBASE 8S"),
                "Oracle to GBase 8s Oracle mode");
        Assert.assertTrue(SqlModeDdlSupport.shouldRemoveOracleEdition("ORACLE", "MYSQL"),
                "Oracle to MySQL");
        Assert.assertFalse(SqlModeDdlSupport.shouldRemoveOracleEdition("ORACLE", "ORACLE"),
                "Oracle to Oracle keeps edition modifier");
        Assert.assertFalse(SqlModeDdlSupport.shouldRemoveOracleEdition("GBASE 8S", "KINGBASE"),
                "only Oracle source is affected");
    }

    @Test
    public void indexConversionSkipsSqlModePrefix() {
        String source = """
                SET ENVIRONMENT SQLMODE 'Oracle';
                CREATE INDEX idx_test ON test_table(c1);
                """;

        String converted = IndexDdlConverter.convertDdl(
                source, "idx_test", "test_table", "KINGBASE");

        Assert.assertContains(converted, "CREATE INDEX", "actual index DDL generated");
        Assert.assertContains(converted, "ON \"test_table\"", "target index table retained");
        Assert.assertNotContains(converted, "SET ENVIRONMENT", "SQLMODE prefix not replayed");
    }

    @Test
    public void sequenceConversionSkipsSqlModePrefix() {
        String source = """
                SET ENVIRONMENT SQLMODE 'Oracle';
                CREATE SEQUENCE seq_test START WITH 10 INCREMENT BY 2 MAXVALUE 1000
                MINVALUE 1 CACHE 20 NOORDER;
                """;

        String converted = SequenceDdlConverter.convert(source, "seq_test", "KINGBASE");

        Assert.assertContains(converted, "CREATE SEQUENCE \"seq_test\"",
                "actual sequence DDL generated");
        Assert.assertContains(converted, "START WITH 10", "sequence options retained");
        Assert.assertNotContains(converted, "SET ENVIRONMENT", "SQLMODE prefix not replayed");
    }

    @Test
    public void gbaseSequenceNameUppercasesForOracle() {
        String source = """
                SET ENVIRONMENT SQLMODE 'GBase';
                CREATE SEQUENCE seq_emp START WITH 1 INCREMENT BY 1;
                """;

        String converted = SequenceDdlConverter.convert(source, "seq_emp", "ORACLE");

        Assert.assertContains(converted, "CREATE SEQUENCE \"SEQ_EMP\"",
                "Oracle sequence name is uppercase and double-quoted");
    }

    @Test
    public void oracleCompatibilityTargetsShareUnquotedSequenceDdlWithoutOrderOrCycle() {
        String source = """
                CREATE SEQUENCE "SEQ_EMP"
                START WITH 10
                INCREMENT BY 2
                MINVALUE 1
                MAXVALUE 1000
                CACHE 20
                NOORDER
                NOCYCLE;
                """;

        String converted = SequenceDdlConverter.convertForOracleCompatibility(
                source, "SEQ_EMP");

        Assert.assertContains(converted, "CREATE SEQUENCE SEQ_EMP",
                "GBase 8s/openGauss/GBase 8c Oracle mode omits sequence quotes");
        Assert.assertContains(converted, "START WITH 10", "sequence start retained");
        Assert.assertContains(converted, "INCREMENT BY 2", "sequence increment retained");
        Assert.assertNotContains(converted, "ORDER", "sequence order keyword removed");
        Assert.assertNotContains(converted, "CYCLE", "sequence cycle keyword removed");
        Assert.assertNotContains(converted, "\"", "compatibility target sequence has no quotes");
    }

    @Test
    public void mysqlSequenceDdlIsNotConverted() {
        String source = "CREATE SEQUENCE SEQ_EMP START WITH 1 INCREMENT BY 1;";

        String converted = SequenceDdlConverter.convert(
                source, "SEQ_EMP", "MYSQL");
        Assert.assertEquals(source, converted,
                "real MySQL target keeps the source sequence SQL unchanged");
    }

    @Test
    public void gbaseMysqlSqlmodeSequenceUsesActualGbaseProductDialect() {
        String source = "CREATE SEQUENCE \"SEQ_EMP\" START WITH 1 INCREMENT BY 1;";

        String converted = SequenceDdlConverter.convert(
                source, "SEQ_EMP", "GBASE 8S");

        Assert.assertContains(converted, "CREATE SEQUENCE SEQ_EMP",
                "GBase MySQL SQLMODE still uses the GBase sequence syntax");
        Assert.assertContains(converted, "NOCYCLE NOORDER",
                "Informix-family sequence options are generated");
    }

    @Test
    public void sqliteSequenceDdlIsGeneratedWithoutSupportPrecheck() {
        String source = "CREATE SEQUENCE \"SEQ_EMP\" START WITH 1 INCREMENT BY 1;";

        String converted = SequenceDdlConverter.convert(
                source, "SEQ_EMP", "SQLITE");

        Assert.assertContains(converted, "CREATE SEQUENCE \"SEQ_EMP\"",
                "target DDL is generated without a support gate");
    }

    @Test
    public void sequenceConversionKeepsValuesBeyondLongRange() {
        String source = """
                CREATE SEQUENCE SEQ_EMP
                START WITH 1
                INCREMENT BY 1
                MINVALUE 1
                MAXVALUE 9999999999999999999999999999;
                """;

        String converted = SequenceDdlConverter.convert(
                source, "SEQ_EMP", "POSTGRESQL");

        Assert.assertContains(converted,
                "NO MAXVALUE",
                "Oracle default 28-digit maxvalue must become PG NO MAXVALUE to fit bigint sequences");
    }

    @Test
    public void indexColumnsUseTargetIdentifierQuotes() {
        Index index = new Index("idx_test");

        String oracle = IndexDdlConverter.convert(
                index, "IDX_TEST_TABNAME", "TEST",
                "`tabname`, `status` DESC", "ORACLE");
        Assert.assertContains(oracle,
                "CREATE INDEX \"IDX_TEST_TABNAME\" ON \"TEST\" (\"TABNAME\", \"STATUS\" DESC)",
                "Oracle identifiers are uppercase and double-quoted");
        Assert.assertNotContains(oracle, "`", "MySQL backticks removed");

        String kingbase = IndexDdlConverter.convert(
                index, "IDX_TEST_TABNAME", "TEST",
                "`tabname`, `status` DESC", "KINGBASE");
        Assert.assertContains(kingbase, "(\"tabname\", \"status\" DESC)",
                "PostgreSQL-family Kingbase columns use double-quoted lowercase identifiers");
        Assert.assertNotContains(kingbase, "`", "MySQL backticks removed");
    }

    @Test
    public void indexColumnConversionPreservesFunctionsAndLiterals() {
        Index index = new Index("idx_test");

        String converted = IndexDdlConverter.convert(
                index, "idx_test", "test_table",
                "substr(`tabname`, ',', 1)", "KINGBASE");

        Assert.assertContains(converted, "substr(\"tabname\", ',', 1)",
                "function structure and string literal retained");
        Assert.assertNotContains(converted, "`tabname`", "column identifier quoting converted");
    }

    @Test
    public void foreignKeyUsesUppercaseQuotedOracleIdentifiers() {
        ForeignKey foreignKey = new ForeignKey("fk_test");
        foreignKey.setTableName("test");
        foreignKey.setRefTableName("parent_test");
        foreignKey.setColumns("`dept_id`");
        foreignKey.setRefColumns("`id`");

        String sql = ForeignKeyDdlBuilder.buildAddForeignKeySql(foreignKey, "ORACLE");

        Assert.assertContains(sql,
                "ALTER TABLE \"TEST\" ADD CONSTRAINT \"FK_TEST\" "
                        + "FOREIGN KEY (\"DEPT_ID\") REFERENCES \"PARENT_TEST\" (\"ID\")",
                "Oracle foreign-key identifiers are uppercase and double-quoted");
    }

    @Test
    public void gbaseOracleModeOmitsDoubleQuotesForEveryObjectKind() {
        Index index = new Index("idx_test");
        Assert.assertContains(IndexDdlConverter.convert(
                        index, "idx_test", "test", "`tabname`", "ORACLE", false),
                "CREATE INDEX IDX_TEST ON TEST (TABNAME);",
                "GBase Oracle mode index");

        Assert.assertContains(SequenceDdlConverter.convert(
                        "CREATE SEQUENCE seq_test START WITH 1 INCREMENT BY 1",
                        "seq_test", "ORACLE", false),
                "CREATE SEQUENCE SEQ_TEST", "GBase Oracle mode sequence");

        ForeignKey foreignKey = new ForeignKey("fk_test");
        foreignKey.setTableName("test");
        foreignKey.setRefTableName("parent_test");
        foreignKey.setColumns("dept_id");
        foreignKey.setRefColumns("id");
        Assert.assertContains(ForeignKeyDdlBuilder.buildAddForeignKeySql(
                        foreignKey, "ORACLE", false),
                "ALTER TABLE TEST ADD CONSTRAINT fk_test "
                        + "FOREIGN KEY (DEPT_ID) REFERENCES PARENT_TEST (ID)",
                "GBase Oracle mode foreign key");

        ColumnsInfo id = new ColumnsInfo();
        id.setColName("id");
        id.setColType("NUMBER");
        id.setIsNullable(false);
        String tableSql = TypeMapper.buildCreateTableScript(
                "GBASE 8S", "ORACLE", "test", java.util.List.of(id),
                java.util.List.of("id"), null, new java.util.ArrayList<>(),
                null, false, false);
        Assert.assertContains(tableSql, "CREATE TABLE TEST", "GBase Oracle mode table");
        Assert.assertContains(tableSql, "PRIMARY KEY (ID)", "GBase Oracle mode primary key");
        Assert.assertNotContains(tableSql, "\"", "GBase Oracle mode adds no quotes");
    }

    @Test
    public void migrationUsesOracleParserForOracleSqlMode() {
        Connect gbase = new Connect();
        gbase.setDbtype("GBASE 8S");
        Connect kingbase = new Connect();
        kingbase.setDbtype("KINGBASE");
        DatabasePlatforms resolver = new DatabasePlatforms();
        resolver.register(new OracleDialect());
        resolver.register(new Gbase8sDialect());
        resolver.register(new KingbaseDialect());

        SqlParser gbaseOracleParser = TableMigrationService.resolveTargetParser(
                resolver, gbase, "ORACLE");
        SqlParser kingbaseOracleParser = TableMigrationService.resolveTargetParser(
                resolver, kingbase, "ORACLE");

        Assert.assertTrue(gbaseOracleParser instanceof OracleSqlParser,
                "GBase Oracle mode migration uses Oracle parser");
        Assert.assertTrue(kingbaseOracleParser instanceof OracleSqlParser,
                "Kingbase Oracle mode migration uses Oracle parser");

        String types = """
                CREATE OR REPLACE TYPE t_emp_obj AS OBJECT (
                  emp_id NUMBER,
                  MEMBER FUNCTION get_info RETURN VARCHAR2
                )
                /
                CREATE OR REPLACE TYPE BODY t_emp_obj AS
                  MEMBER FUNCTION get_info RETURN VARCHAR2 IS
                  BEGIN
                    RETURN 'ok';
                  END;
                END;
                /
                """;
        Assert.assertEquals(2, gbaseOracleParser.countExecutableStatements(types),
                "Oracle SQLMODE applies TYPE/TYPE BODY slash rules");
        Sql first = gbaseOracleParser.modifySql(new Sql(), types);
        Assert.assertFalse(first.getSqlstr().contains("TYPE BODY"),
                "TYPE and TYPE BODY remain separate under target Oracle SQLMODE");
    }

    @Test
    public void kingbaseAdvertisesPackageSupport() {
        Assert.assertTrue(new KingbaseDialect().has(PlatformCapability.SUPPORTS_PACKAGES),
                "Kingbase supports packages");
        Assert.assertTrue(new OracleDialect().has(PlatformCapability.SUPPORTS_PACKAGES),
                "Oracle source supports package printing");
    }

}
