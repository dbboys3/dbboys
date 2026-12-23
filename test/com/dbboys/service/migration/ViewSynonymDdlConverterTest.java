package com.dbboys.service.migration;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

/** 跨库视图/同义词 DDL 必须按目标方言重建，而不是原样回放。 */
public class ViewSynonymDdlConverterTest {

    @Test
    public void oracleViewConvertsToMysqlHeaderQuotesFunctionsAndDual() {
        String source = """
                CREATE OR REPLACE FORCE EDITIONABLE VIEW "APP"."EMP_V" ("EMP_ID", "EMP_NAME") AS
                SELECT "EMP_ID", NVL("EMP_NAME", 'N/A') AS "EMP_NAME"
                FROM "APP"."EMP"
                WITH READ ONLY
                """;

        String converted = ViewSynonymDdlConverter.convertView(
                source, "emp_v", "ORACLE", "MYSQL", null, false);

        Assert.assertContains(converted,
                "CREATE OR REPLACE ALGORITHM=UNDEFINED SQL SECURITY DEFINER VIEW `emp_v` "
                        + "(`EMP_ID`, `EMP_NAME`) AS",
                "MySQL view header rebuilt");
        Assert.assertContains(converted,
                "SELECT `EMP_ID`, COALESCE(`EMP_NAME`, 'N/A') AS `EMP_NAME`",
                "identifiers and NVL converted");
        Assert.assertContains(converted, "FROM `APP`.`EMP`",
                "source view table remains resolvable");
        Assert.assertNotContains(converted, "EDITIONABLE", "Oracle edition modifier removed");
        Assert.assertNotContains(converted, "WITH READ ONLY", "Oracle-only view option removed");
    }

    @Test
    public void mysqlViewConvertsToPostgresWithoutDefinerOrBackticks() {
        String source = """
                CREATE ALGORITHM=UNDEFINED DEFINER=`root`@`localhost` SQL SECURITY DEFINER
                VIEW `src`.`v_emp` AS
                select `id`, `name` from `src`.`emp` with cascaded check option
                """;

        String converted = ViewSynonymDdlConverter.convertView(
                source, "v_emp", "MYSQL", "POSTGRESQL", "public", false);

        Assert.assertContains(converted,
                "CREATE OR REPLACE VIEW \"public\".\"v_emp\" AS",
                "PostgreSQL view header rebuilt");
        Assert.assertContains(converted,
                "select \"id\", \"name\" from \"src\".\"emp\" with cascaded check option",
                "MySQL identifiers converted to PostgreSQL quotes");
        Assert.assertNotContains(converted, "DEFINER", "source definer removed");
        Assert.assertNotContains(converted, "`", "MySQL backticks removed");
    }

    @Test
    public void sqlserverViewConvertsBatchOptionsBracketsAndIsNullForOracle() {
        String source = """
                SET ANSI_NULLS ON
                GO
                SET QUOTED_IDENTIFIER ON
                GO
                CREATE VIEW [dbo].[v_emp] WITH SCHEMABINDING AS
                SELECT [id], ISNULL([name], '') AS [name]
                FROM [dbo].[emp];
                """;

        String converted = ViewSynonymDdlConverter.convertView(
                source, "v_emp", "SQLSERVER", "ORACLE", "APP", true);

        Assert.assertContains(converted,
                "CREATE OR REPLACE VIEW \"APP\".\"V_EMP\" AS",
                "Oracle view header rebuilt");
        Assert.assertContains(converted,
                "SELECT \"ID\", NVL(\"NAME\", '') AS \"NAME\"",
                "SQL Server identifiers and ISNULL converted");
        Assert.assertContains(converted, "FROM \"DBO\".\"EMP\"",
                "SQL Server qualified base table converted");
        Assert.assertNotContains(converted, "SET ANSI_NULLS", "SQL Server batch option removed");
        Assert.assertNotContains(converted, "GO", "GO separator removed");
    }

    @Test
    public void oraclePrivateSynonymConvertsToSqlServerQualifiedSynonym() {
        String source = "CREATE OR REPLACE SYNONYM \"APP\".\"EMP_S\" FOR \"APP\".\"EMP\";";

        String converted = ViewSynonymDdlConverter.convertSynonym(
                source, "EMP_S", "ORACLE",
                "SQLSERVER", "SQLSERVER", "dbo", false);

        Assert.assertEquals(
                "CREATE SYNONYM [dbo].[EMP_S] FOR [APP].[EMP];",
                converted,
                "SQL Server synonym syntax");
    }

    @Test
    public void oraclePublicSynonymKeepsPublicOnOracleTarget() {
        String source = "CREATE OR REPLACE PUBLIC SYNONYM \"EMP_S\" FOR \"APP\".\"EMP\";";

        String converted = ViewSynonymDdlConverter.convertSynonym(
                source, "EMP_S", "ORACLE",
                "ORACLE", "ORACLE", "TARGET", true);

        Assert.assertEquals(
                "CREATE OR REPLACE PUBLIC SYNONYM \"EMP_S\" FOR \"APP\".\"EMP\";",
                converted,
                "public synonym is not incorrectly qualified with a schema");
    }

    @Test
    public void synonymIsConvertedWithoutTargetSupportPrecheck() {
        String source = "CREATE SYNONYM emp_s FOR app.emp;";
        String converted = ViewSynonymDdlConverter.convertSynonym(
                source, "EMP_S", "ORACLE",
                "POSTGRESQL", "POSTGRESQL", "public", false);

        Assert.assertEquals(
                "CREATE SYNONYM \"public\".\"EMP_S\" FOR app.emp;",
                converted,
                "target DDL is generated and left for the database to validate");
    }

    @Test
    public void gbaseMysqlSqlmodeSynonymUsesActualGbaseProductSyntax() {
        String source = "CREATE OR REPLACE SYNONYM \"APP\".\"EMP_S\" FOR \"APP\".\"EMP\";";

        String converted = ViewSynonymDdlConverter.convertSynonym(
                source, "EMP_S", "ORACLE",
                "GBASE 8S", "MYSQL", null, false);

        Assert.assertEquals(
                "CREATE SYNONYM EMP_S FOR APP.EMP;",
                converted,
                "SQLMODE changes quoting but not the actual target product syntax");
    }

    @Test
    public void oracleEditionableSynonymConvertsToGbaseNonOracleMode() {
        String source = """
                CREATE OR REPLACE NONEDITIONABLE SYNONYM "APP"."EMP_S"
                FOR "APP"."EMP";
                """;

        String converted = ViewSynonymDdlConverter.convertSynonym(
                source, "EMP_S", "ORACLE",
                "GBASE 8S", "GBASE 8S", null, false);

        Assert.assertEquals(
                "CREATE SYNONYM EMP_S FOR APP.EMP;",
                converted,
                "Oracle edition modifier does not force a source-SQL fallback");
    }

    @Test
    public void unrecognizedViewAndSynonymDdlFallBackToSourceSql() {
        String view = "CREATE MATERIALIZED VIEW v AS SELECT 1;";
        Assert.assertEquals(view,
                ViewSynonymDdlConverter.convertView(
                        view, "v", "POSTGRESQL", "ORACLE", "APP", true),
                "unrecognized view syntax is replayed unchanged");

        String synonym = "-- exported synonym\\nCREATE UNKNOWN SYNONYM s FOR t;";
        Assert.assertEquals(synonym,
                ViewSynonymDdlConverter.convertSynonym(
                        synonym, "s", "ORACLE", "SQLSERVER", "SQLSERVER",
                        "dbo", false),
                "unrecognized synonym syntax is replayed unchanged");
    }

    @Test
    public void bareSelectViewBodyUsesSelectedObjectName() {
        String source = "select id from emp;";

        String converted = ViewSynonymDdlConverter.convertView(
                source, "emp_v", "INFORMIX", "MYSQL", null, false);

        Assert.assertEquals(
                "CREATE OR REPLACE ALGORITHM=UNDEFINED SQL SECURITY DEFINER VIEW `emp_v` AS\n"
                        + "select id from emp;",
                converted,
                "view body without header is wrapped with the selected name");
    }

    @Test
    public void postgresDollarStringAndMysqlDoubleStringBecomePortableLiterals() {
        String postgres = """
                CREATE OR REPLACE VIEW "public"."v_json" AS
                SELECT $$"payload" text$$ AS payload, "id" FROM "public"."source_table";
                """;
        String mysqlTarget = ViewSynonymDdlConverter.convertView(
                postgres, "v_json", "POSTGRESQL", "MYSQL", null, false);

        Assert.assertContains(mysqlTarget,
                "SELECT '\"payload\" text' AS payload, `id` FROM `public`.`source_table`",
                "PostgreSQL dollar-quoted literal becomes a SQL string");

        String mysql = """
                CREATE VIEW `src`.`v_label` AS
                SELECT `id`, "plain text" AS `label` FROM `src`.`source_table`;
                """;
        String postgresTarget = ViewSynonymDdlConverter.convertView(
                mysql, "v_label", "MYSQL", "POSTGRESQL", "public", false);

        Assert.assertContains(postgresTarget,
                "SELECT \"id\", 'plain text' AS \"label\" FROM \"src\".\"source_table\"",
                "MySQL double-quoted literal becomes a SQL string");
    }

    @Test
    public void gbaseOracleViewRewritesInformixSyntaxForRealOracle() {
        String source = """
                SET ENVIRONMENT SQLMODE 'Oracle';
                create view zb_v (gsdm, bdrq, txt) as
                select x0.gsdm, LEFT (x0.bdrq ,4 ), x1.name ::lvarchar(2048)
                from (select x3.gsdm, x3.id, x3.name from t_inner x3) x1(gsdm,id,name)on (x0.gsdm = x1.gsdm )
                where equal(x0.id ,x1.id ) and x0.code = NVL(x1.id ,-1 ) and x0.memo != 'a::b'
                  and (x0.a = 1) and (x0.b = 2)
                """;

        String converted = ViewSynonymDdlConverter.convertView(
                source, "zb_v", "ORACLE", "ORACLE", null, true, "GBASE 8S", "ORACLE");

        Assert.assertNotContains(converted, "SET ENVIRONMENT SQLMODE", "sqlmode removed");
        Assert.assertNotContains(converted, "gsdm,id,name)", "derived alias column list removed");
        Assert.assertContains(converted, "x1 on", "derived alias kept before ON");
        Assert.assertContains(converted, "SUBSTR(x0.bdrq, 1, 4)", "LEFT function converted");
        Assert.assertContains(converted, "CAST(x1.name AS VARCHAR2(2048))", "lvarchar cast converted");
        Assert.assertContains(converted, "(x0.id = x1.id)", "equal function converted");
        Assert.assertContains(converted, "NVL(x1.id ,-1 )", "NVL preserved on Oracle");
        Assert.assertContains(converted, "'a::b'", "string literal cast marker preserved");
        Assert.assertContains(converted, "and (x0.a = 1) and (x0.b = 2)",
                "parenthesized predicates are not mistaken for alias column lists");
    }

    @Test
    public void oracleTargetKeepsNvlForMixedCharNumericFallback() {
        String source = "create view v_t as select nvl(djbh, -1) from zb_cgjh";
        String converted = ViewSynonymDdlConverter.convertView(
                source, "v_t", "ORACLE", "ORACLE", null, true);
        Assert.assertContains(converted, "nvl(djbh, -1)",
                "Oracle NVL is not replaced with type-strict COALESCE");
        Assert.assertNotContains(converted, "COALESCE", "no COALESCE on Oracle target");
    }

    @Test
    public void derivedAliasColumnListNamesArePushedIntoFirstSelectBranch() {
        String source = """
                create view v_union as select q.kmdm, q.kmmc from
                (select a, CASE WHEN x = 1 THEN 'y' ELSE 'z' END from t1
                 union all select b, 'n' from t2) q(kmdm,kmmc)on (q.kmdm = q.kmmc)
                """;

        String converted = ViewSynonymDdlConverter.convertView(
                source, "v_union", "ORACLE", "ORACLE", null, true, "GBASE 8S", "ORACLE");

        Assert.assertContains(converted, "a AS kmdm", "first select item renamed by position");
        Assert.assertContains(converted, "END AS kmmc", "CASE expression aliased without inner parens");
        Assert.assertNotContains(converted, "q(kmdm,kmmc)", "outer derived alias column list removed");
        int firstAlias = converted.indexOf("AS kmmc");
        Assert.assertEquals(firstAlias, converted.lastIndexOf("AS kmmc"),
                "UNION second branch is not aliased redundantly");
        Assert.assertContains(converted, "q on", "derived table alias kept before ON");
    }

    @Test
    public void derivedAliasColumnCountMismatchFallsBackWithoutCorruptingSelect() {
        String source = "create view v_m as select * from (select a from t) q(k1,k2) where q.a > 0";
        String converted = ViewSynonymDdlConverter.convertView(
                source, "v_m", "ORACLE", "ORACLE", null, true, "GBASE 8S", "ORACLE");

        Assert.assertContains(converted, "select a from t) q where",
                "mismatched alias list dropped without touching inner select");
    }
}
