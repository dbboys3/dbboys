package com.dbboys.dialect.common;

import com.dbboys.core.DdlRepository;
import com.dbboys.core.DdlSink;
import com.dbboys.dialect.dameng.DamengDdlRepository;
import com.dbboys.dialect.db2.Db2DdlRepository;
import com.dbboys.dialect.gbase8s.Gbase8sDdlRepository;
import com.dbboys.dialect.informix.InformixDdlRepository;
import com.dbboys.dialect.oracle.OracleDdlRepository;
import com.dbboys.dialect.postgresql.PostgresqlDdlRepository;
import com.dbboys.dialect.sqlserver.SqlserverDdlRepository;
import com.dbboys.model.ColumnsInfo;
import com.dbboys.model.ExtTableInfo;
import com.dbboys.model.ForeignKeyInfo;
import com.dbboys.model.Index;
import com.dbboys.model.Table;
import com.dbboys.service.ddl.TableDataDdlSplitter;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.Method;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;

import static com.dbboys.dialect.common.DatabaseDdlStreamBaselineTest.row;

public class SingleTableDdlPartsConvergenceTest {

    @Test
    public void postgresSingleTableMatchesDatabaseStreamFragments() throws Exception {
        DdlRepository repo = new PostgresqlDdlRepository();
        String[] db = stream(repo, DatabaseDdlStreamBaselineTest.postgresLikeJdbc(), "public");
        DatabaseDdlStreamBaselineTest.FakeJdbc tableJdbc = DatabaseDdlStreamBaselineTest.postgresLikeJdbc();

        DdlRepository.TableDdlParts parts = repo.printTableDdlParts(tableJdbc.connection(), "public.item");

        assertPreIsCleanTableBody(parts, db[0]);
        List<String> postPieces = postPieces(parts);
        Assert.assertEquals(3, postPieces.size(), "PG post has index, FK and trigger blocks");
        for (String piece : postPieces) {
            Assert.assertContains(db[1], piece, "PG single-table post piece matches database stream text");
        }
        assertPostOrder(parts.postDataSql());
        assertSplitterPassThrough("POSTGRESQL", parts);
        Assert.assertTrue(!tableJdbc.calls.isEmpty(), "PG single-table queries executed");
    }

    @Test
    public void sqlServerSingleTableIncludesForeignKeyMatchingDatabaseStream() throws Exception {
        DdlRepository repo = new SqlserverDdlRepository();
        String[] db = stream(repo, DatabaseDdlStreamBaselineTest.sqlServerLikeJdbc(), "dbo");
        DatabaseDdlStreamBaselineTest.FakeJdbc tableJdbc = DatabaseDdlStreamBaselineTest.sqlServerLikeJdbc();

        DdlRepository.TableDdlParts parts = repo.printTableDdlParts(tableJdbc.connection(), "ITEM");

        assertPreIsCleanTableBody(parts, db[0]);
        Assert.assertContains(parts.postDataSql(), "CREATE NONCLUSTERED INDEX [IX_ITEM_NAME]",
                "SQL Server index deferred to post");
        Assert.assertContains(parts.postDataSql(),
                "ALTER TABLE [dbo].[ITEM] ADD CONSTRAINT [FK_ITEM_PID] FOREIGN KEY ([PID]) REFERENCES [dbo].[PARENT] ([ID])",
                "SQL Server foreign key generated with database stream builder");
        List<String> postPieces = postPieces(parts);
        Assert.assertEquals(3, postPieces.size(), "SQL Server post has index, FK and trigger blocks");
        for (String piece : postPieces) {
            Assert.assertContains(db[1], piece, "SQL Server single-table post piece matches database stream text");
        }
        assertPostOrder(parts.postDataSql());
        assertSplitterPassThrough("SQLSERVER", parts);

        long fkQueries = tableJdbc.calls.stream()
                .filter(c -> c.sql().contains("FROM sys.foreign_keys fk")).count();
        Assert.assertEquals(1L, fkQueries, "SQL Server single-table queries foreign keys once");
        DatabaseDdlStreamBaselineTest.Call fkCall = tableJdbc.calls.stream()
                .filter(c -> c.sql().contains("FROM sys.foreign_keys fk")).findFirst().orElseThrow();
        Assert.assertEquals(List.of("dbo", "ITEM"), fkCall.params(),
                "SQL Server single-table FK query bound to schema and table");
    }

    @Test
    public void db2SingleTableMatchesDatabaseStreamFragments() throws Exception {
        DdlRepository repo = new Db2DdlRepository();
        String[] db = stream(repo, DatabaseDdlStreamBaselineTest.db2LikeJdbc(), "DB2USR");
        DatabaseDdlStreamBaselineTest.FakeJdbc tableJdbc = DatabaseDdlStreamBaselineTest.db2LikeJdbc();

        DdlRepository.TableDdlParts parts = repo.printTableDdlParts(tableJdbc.connection(), "ITEM");

        assertPreIsCleanTableBody(parts, db[0]);
        List<String> postPieces = postPieces(parts);
        Assert.assertEquals(3, postPieces.size(), "DB2 post has index, FK and trigger blocks");
        for (String piece : postPieces) {
            Assert.assertContains(db[1], piece, "DB2 single-table post piece matches database stream text");
        }
        assertPostOrder(parts.postDataSql());
        assertSplitterPassThrough("DB2", parts);
    }

    @Test
    public void oracleSingleTableMatchesDatabaseStreamFragmentsAndKeepsComments() throws Exception {
        DdlRepository repo = new OracleDdlRepository();
        String[] db = stream(repo, DatabaseDdlStreamBaselineTest.oracleLikeJdbc("APP", false), "APP");
        DatabaseDdlStreamBaselineTest.FakeJdbc tableJdbc =
                DatabaseDdlStreamBaselineTest.oracleLikeJdbc("APP", false);

        DdlRepository.TableDdlParts parts = repo.printTableDdlParts(tableJdbc.connection(), "ITEM");

        Assert.assertContains(parts.preDataSql(), "CREATE TABLE \"ITEM\"", "Oracle pre has unqualified CREATE TABLE");
        Assert.assertNotContains(parts.preDataSql(), "\"APP\".", "Oracle pre omits schema qualifiers");
        Assert.assertContains(parts.preDataSql(), "CONSTRAINT \"PK_ITEM\" PRIMARY KEY",
                "Oracle PK stays inline in pre");
        Assert.assertContains(parts.preDataSql(), "COMMENT ON TABLE", "Oracle table comment kept in pre");
        Assert.assertContains(parts.preDataSql(), "COMMENT ON COLUMN", "Oracle column comment kept in pre");
        Assert.assertNotContains(parts.preDataSql(), "FOREIGN KEY", "Oracle FK not in pre");
        Assert.assertNotContains(parts.preDataSql(), "CREATE INDEX", "Oracle index not in pre");
        Assert.assertNotContains(parts.preDataSql(), "CREATE OR REPLACE TRIGGER", "Oracle trigger not in pre");

        String tableBody = parts.preDataSql().substring(0, parts.preDataSql().indexOf("COMMENT ON")).strip();
        Assert.assertContains(db[0], tableBody, "Oracle pre table body matches database stream TABLE DDL");

        List<String> postPieces = postPieces(parts);
        Assert.assertEquals(3, postPieces.size(), "Oracle post has index, FK and trigger blocks");
        for (String piece : postPieces) {
            Assert.assertContains(db[1], piece, "Oracle single-table post piece matches database stream text");
        }
        Assert.assertTrue(postPieces.get(2).trim().endsWith("/"), "Oracle trigger keeps slash terminator in post");
        assertPostOrder(parts.postDataSql());
        assertSplitterPassThrough("ORACLE", parts);
    }

    @Test
    public void oracleTableDisplayKeepsAllConstraintsInline() throws Exception {
        assertTableDisplayConstraintsInline(new OracleDdlRepository());
    }

    @Test
    public void damengTableDisplayKeepsAllConstraintsInline() throws Exception {
        assertTableDisplayConstraintsInline(new DamengDdlRepository());
    }

    @Test
    public void damengSingleTablePartsCleanAndOrdered() throws Exception {
        DdlRepository repo = new DamengDdlRepository();
        DatabaseDdlStreamBaselineTest.FakeJdbc jdbc =
                DatabaseDdlStreamBaselineTest.oracleLikeJdbc("APP", false);

        DdlRepository.TableDdlParts parts = repo.printTableDdlParts(jdbc.connection(), "ITEM");

        Assert.assertContains(parts.preDataSql(), "CREATE TABLE \"ITEM\"", "Dameng pre has unqualified CREATE TABLE");
        Assert.assertNotContains(parts.preDataSql(), "\"APP\".", "Dameng pre omits schema qualifiers");
        Assert.assertContains(parts.preDataSql(), "PRIMARY KEY", "Dameng PK stays inline in pre");
        Assert.assertNotContains(parts.preDataSql(), "FOREIGN KEY", "Dameng FK not in pre");
        Assert.assertNotContains(parts.preDataSql(), "CREATE INDEX", "Dameng index not in pre");
        Assert.assertNotContains(parts.preDataSql(), "TRIGGER", "Dameng trigger not in pre");
        List<String> postPieces = postPieces(parts);
        Assert.assertEquals(3, postPieces.size(), "Dameng post has index, FK and trigger blocks");
        assertPostOrder(parts.postDataSql());
        Assert.assertTrue(postPieces.get(2).trim().endsWith("/"), "Dameng trigger keeps slash terminator");
        assertSplitterPassThrough("DAMENG", parts);
    }

    @Test
    public void informixTableBodyAndPostHelpersAreSeparated() throws Exception {
        Table table = baseTable("ITEM");
        ArrayList<ColumnsInfo> columns = new ArrayList<>();
        columns.add(column("pid"));

        Method bodyMethod = InformixDdlRepository.class.getDeclaredMethod(
                "buildTableStructureSql", Table.class, boolean.class,
                ArrayList.class, ArrayList.class, ArrayList.class, ArrayList.class,
                ExtTableInfo.class, ArrayList.class);
        bodyMethod.setAccessible(true);
        String pre = (String) bodyMethod.invoke(null, table, false,
                new ArrayList<>(), new ArrayList<ColumnsInfo>(), new ArrayList<>(), new ArrayList<>(),
                null, new ArrayList<>());

        Assert.assertContains(pre, "CREATE", "Informix shared body builds CREATE statement");
        Assert.assertContains(pre, "EXTENT SIZE 16 NEXT SIZE 16", "Informix shared body includes extent storage");
        Assert.assertTrue(!pre.contains("FOREIGN KEY") && !pre.contains("CREATE INDEX")
                        && !pre.contains("TRIGGER"),
                "Informix shared table body excludes indexes, foreign keys and triggers");

        DatabaseDdlStreamBaselineTest.FakeJdbc jdbc = postHelperJdbc();
        String post = invokeIndexAndFkHelper(InformixDdlRepository.class, jdbc.connection(), table, columns);
        assertIndexThenFkPost(post, "Informix");
    }

    @Test
    public void gbase8sPostHelperOrdersIndexBeforeForeignKeyWithSqlMode() throws Exception {
        Table table = baseTable("ITEM");
        ArrayList<ColumnsInfo> columns = new ArrayList<>();
        columns.add(column("pid"));

        DatabaseDdlStreamBaselineTest.FakeJdbc jdbc = postHelperJdbc();
        String post = invokeIndexAndFkHelper(Gbase8sDdlRepository.class, jdbc.connection(), table, columns);
        assertIndexThenFkPost(post, "GBase 8s");
    }

    private static void assertTableDisplayConstraintsInline(DdlRepository repo) throws Exception {
        DatabaseDdlStreamBaselineTest.FakeJdbc jdbc =
                DatabaseDdlStreamBaselineTest.oracleLikeJdbc("APP", true);

        String ddl = repo.printTableWithDependencies(jdbc.connection(), "ITEM");

        Assert.assertContains(ddl, "CONSTRAINT \"PK_ITEM\" PRIMARY KEY",
                "primary key remains inline in CREATE TABLE");
        Assert.assertContains(ddl, "CONSTRAINT \"FK_ITEM_PID\" FOREIGN KEY",
                "foreign key remains inline in CREATE TABLE");
        Assert.assertNotContains(ddl, "ADD CONSTRAINT", "constraints are not appended a second time");
        Assert.assertEquals(0L, jdbc.countCalls("constraint_type IN ('P','U','C')"),
                "no separate primary/unique/check constraint query");
        Assert.assertEquals(0L, jdbc.countCalls("constraint_type = 'R'"),
                "no separate foreign-key constraint query");
        Assert.assertTrue(jdbc.executedStatements.stream().anyMatch(sql ->
                        sql.contains("'CONSTRAINTS',TRUE") && sql.contains("'REF_CONSTRAINTS',TRUE")),
                "metadata transform requests all constraints inline");
    }

    private static String[] stream(DdlRepository repo,
                                   DatabaseDdlStreamBaselineTest.FakeJdbc jdbc, String schema) throws Exception {
        StringBuilder pre = new StringBuilder();
        StringBuilder post = new StringBuilder();
        repo.streamDatabaseDdlParts(jdbc.connection(), schema,
                DdlSink.of(pre), DdlSink.of(post), null);
        return new String[]{pre.toString(), post.toString()};
    }

    private static void assertPreIsCleanTableBody(DdlRepository.TableDdlParts parts, String dbPre) {
        Assert.assertContains(parts.preDataSql(), "CREATE TABLE", "pre has CREATE TABLE");
        Assert.assertNotContains(parts.preDataSql(), "FOREIGN KEY", "pre has no foreign key");
        Assert.assertNotContains(parts.preDataSql(), "CREATE INDEX", "pre has no standalone CREATE INDEX");
        Assert.assertNotContains(parts.preDataSql(), "CREATE TRIGGER", "pre has no trigger");
        Assert.assertNotContains(parts.preDataSql(), "-- ### START", "pre has no database section marker");
        Assert.assertContains(dbPre, parts.preDataSql().strip(), "pre table body appears verbatim in database stream");
    }

    private static List<String> postPieces(DdlRepository.TableDdlParts parts) {
        List<String> pieces = new ArrayList<>();
        for (String piece : parts.postDataSql().split("\\n\\n")) {
            String cleaned = piece.strip();
            if (!cleaned.isEmpty()) {
                pieces.add(cleaned);
            }
        }
        return pieces;
    }

    private static void assertPostOrder(String post) {
        int index = post.indexOf("CREATE ");
        int indexKw = post.indexOf("INDEX");
        int fk = post.indexOf("FOREIGN KEY");
        int trigger = post.indexOf("TRIGGER");
        Assert.assertTrue(index >= 0 && indexKw > 0 && fk > indexKw && trigger > fk,
                "post order is index -> foreign key -> trigger: " + post);
    }

    private static void assertSplitterPassThrough(String dbType, DdlRepository.TableDdlParts parts) {
        TableDataDdlSplitter.Parts split = TableDataDdlSplitter.splitForExport(
                dbType, parts.preDataSql(), parts.postDataSql());
        Assert.assertContains(split.preDataSql(), "CREATE TABLE", "splitter keeps CREATE TABLE in pre");
        Assert.assertNotContains(split.preDataSql(), "FOREIGN KEY", "splitter keeps FK out of pre");
        Assert.assertNotContains(split.preDataSql(), "CREATE INDEX", "splitter keeps index out of pre");
        Assert.assertEquals(parts.postDataSql(), split.postDataSql(),
                "post passes through splitter byte-for-byte without injected section comments");
    }

    private static Table baseTable(String name) {
        Table table = new Table(name);
        table.setName(name);
        table.setTableTypeCode("T");
        table.setTableSqlMode(0);
        table.setFlags(0);
        table.setLockType("page");
        table.setFirstExtSize(16);
        table.setNextExtSize(16);
        return table;
    }

    private static ColumnsInfo column(String name) {
        ColumnsInfo column = new ColumnsInfo();
        column.setColName(name);
        return column;
    }

    private static DatabaseDdlStreamBaselineTest.FakeJdbc postHelperJdbc() {
        return new DatabaseDdlStreamBaselineTest.FakeJdbc("testdb", "public", (sql, params) -> {
            if (sql.contains("SELECT col.colname")) {
                return List.of(row("colname", "id"));
            }
            return List.of();
        });
    }

    private static String invokeIndexAndFkHelper(Class<?> repoClass, Connection conn,
                                                 Table table, ArrayList<ColumnsInfo> columns) throws Exception {
        Method method = repoClass.getDeclaredMethod("appendIndexesAndForeignKeysDdl",
                Connection.class, StringBuilder.class, Table.class, String.class, String.class,
                ArrayList.class, ArrayList.class, ArrayList.class);
        method.setAccessible(true);

        ArrayList<Index> indexes = new ArrayList<>();
        Index index = new Index("IDX_ITEM_PID");
        index.setIndexType("U");
        index.setIndexCols("pid");
        indexes.add(index);

        ArrayList<ForeignKeyInfo> foreignKeys = new ArrayList<>();
        ForeignKeyInfo fk = new ForeignKeyInfo();
        fk.setFkName("FK_ITEM_PID");
        fk.setFkTabname(table.getName());
        fk.setFkCols("1 [0]");
        fk.setPkTabname("PARENT");
        fk.setPkCols("1 [0]");
        fk.setForeignKeySqlMode(16384);
        foreignKeys.add(fk);

        StringBuilder out = new StringBuilder();
        method.invoke(null, conn, out, table, "Oracle", "^[cur]\\d+_\\d+", columns, indexes, foreignKeys);
        return out.toString();
    }

    private static void assertIndexThenFkPost(String post, String label) {
        int index = post.indexOf("CREATE UNIQUE INDEX");
        int fk = post.indexOf("FOREIGN KEY(pid)");
        Assert.assertTrue(index >= 0 && fk > index, label + " post has CREATE UNIQUE INDEX before FK: " + post);
        Assert.assertContains(post, "SET ENVIRONMENT SQLMODE 'Oracle';\nALTER TABLE",
                label + " FK keeps its SQLMODE statement attached in post");
        Assert.assertNotContains(post, "CREATE TRIGGER", label + " index/FK helper does not emit triggers");
    }
}
