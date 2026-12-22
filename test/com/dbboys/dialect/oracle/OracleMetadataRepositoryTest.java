package com.dbboys.dialect.oracle;

import com.dbboys.model.MetadataObjectKind;
import com.dbboys.model.MetadataObjectRef;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Oracle metadata queries must follow the selected schema rather than the logged-in user. */
public class OracleMetadataRepositoryTest {

    @Test
    public void schedulerJobsFollowSelectedSchemaOwner() throws Exception {
        List<Query> queries = new ArrayList<>();
        Connection connection = connection(queries,
                new String[]{"TEST_JOB1", "TEST_JOB2"});
        OracleMetadataRepository repository = new OracleMetadataRepository();

        int count = repository.getSchedulerJobCount(connection, "TESTUSER");
        List<String> names = repository.getSchedulerJobNames(connection, "TESTUSER");
        List<MetadataObjectRef> references = repository.getObjectReferences(
                connection, "TESTUSER", MetadataObjectKind.JOB);

        Assert.assertEquals(2, count, "job count matches selected schema list");
        Assert.assertListEquals(List.of("TEST_JOB1", "TEST_JOB2"), names,
                "job list reads selected schema");
        Assert.assertListEquals(
                List.of("TEST_JOB1", "TEST_JOB2"),
                references.stream().map(MetadataObjectRef::name).toList(),
                "metadata object references use the same selected schema query");
        Assert.assertEquals(3, queries.size(), "count, names and references each run one query");
        for (Query query : queries) {
            Assert.assertContains(query.sql().toLowerCase(Locale.ROOT), "all_scheduler_jobs",
                    "scheduler jobs query uses the schema-aware dictionary view");
            Assert.assertNotContains(query.sql().toLowerCase(Locale.ROOT), "user_scheduler_jobs",
                    "scheduler jobs query does not restrict to the session user");
            Assert.assertEquals(List.of("TESTUSER"), query.parameters(),
                    "selected schema is bound as the job owner");
        }
    }

    @Test
    public void queuesUseAllQueuesForCountAndMetadataReferences() throws Exception {
        List<Query> queries = new ArrayList<>();
        Connection connection = connection(queries, new String[0],
                new String[]{"AQ$_TEST_QTAB_E", "TEST_QUEUE"});
        OracleMetadataRepository repository = new OracleMetadataRepository();

        int count = repository.getQueueCount(connection, "TESTUSER");
        List<MetadataObjectRef> references = repository.getObjectReferences(
                connection, "TESTUSER", MetadataObjectKind.QUEUE);

        Assert.assertEquals(1, count, "queue count matches metadata list");
        Assert.assertListEquals(
                List.of("TEST_QUEUE"),
                references.stream().map(MetadataObjectRef::name).toList(),
                "queue references use the same ALL_QUEUES list");
        Assert.assertEquals("TEST_QTAB", references.get(0).parent(),
                "queue reference carries its owning queue table for export");
        Assert.assertEquals(2, queries.size(), "count and references each run one queue query");
        for (Query query : queries) {
            Assert.assertContains(query.sql().toLowerCase(Locale.ROOT), "from all_queues",
                    "queue metadata uses ALL_QUEUES");
            Assert.assertContains(query.sql().toLowerCase(Locale.ROOT),
                    "not like 'aq$\\_%' escape '\\'",
                    "AQ internal exception queues are excluded");
            Assert.assertEquals(List.of("TESTUSER"), query.parameters(),
                    "selected schema is bound as the queue owner");
        }
    }

    @Test
    public void queueTablesAreExcludedFromTableMetadataQueries() throws Exception {
        List<Query> queries = new ArrayList<>();
        Connection connection = connection(queries, new String[0], new String[0]);
        OracleMetadataRepository repository = new OracleMetadataRepository();

        Assert.assertEquals(0, repository.getUserTablesCount(connection), "queue table excluded from count");
        Assert.assertTrue(repository.getObjectReferences(
                        connection, "TESTUSER", MetadataObjectKind.TABLE).isEmpty(),
                "queue table excluded from tree references");
        Assert.assertTrue(repository.getUserTables(connection, "TESTUSER").isEmpty(),
                "queue table excluded from table list");
        Assert.assertTrue(repository.getUserTableDetails(connection, "TESTUSER").isEmpty(),
                "queue table excluded from detailed table loading");

        Assert.assertEquals(4, queries.size(), "all table metadata entry points run their query");
        for (Query query : queries) {
            String sql = query.sql().toLowerCase(Locale.ROOT);
            Assert.assertContains(sql, "join all_objects o",
                    "table list uses the direct object dictionary join");
            Assert.assertContains(sql, "o.oracle_maintained = 'n'",
                    "oracle-maintained rows are filtered by a direct predicate");
            Assert.assertNotContains(sql, "not exists",
                    "table list no longer uses correlated per-row subqueries");
        }
    }

    @Test
    public void queueTableIndexesAreExcludedFromIndexMetadataQueries() throws Exception {
        List<Query> queries = new ArrayList<>();
        Connection connection = connection(queries, new String[0], new String[0]);
        OracleMetadataRepository repository = new OracleMetadataRepository();

        Assert.assertEquals(1, repository.getIndexCount(connection, "TESTUSER"),
                "queue table indexes excluded from index count");
        Assert.assertListEquals(
                List.of("IX_NORMAL"),
                repository.getObjectReferences(connection, "TESTUSER", MetadataObjectKind.INDEX)
                        .stream().map(MetadataObjectRef::name).toList(),
                "queue table and constraint-backed indexes are excluded from tree references");
        List<com.dbboys.model.Index> indexes = repository.getIndexes(connection, "TESTUSER");
        Assert.assertEquals(1, indexes.size(), "index detail list uses the same filtered rows");
        Assert.assertEquals("IX_NORMAL", indexes.get(0).getName(), "ordinary index remains listed");

        Assert.assertEquals(12, queries.size(), "three index entry points each use four lightweight queries");
        for (Query query : queries) {
            String sql = query.sql().toLowerCase(Locale.ROOT);
            Assert.assertFalse(sql.contains("not in ("),
                    "index metadata no longer scans the schema with a NOT IN subquery");
        }
    }

    @Test
    public void queueTableViewsAreExcludedFromViewMetadataQueries() throws Exception {
        List<Query> queries = new ArrayList<>();
        Connection connection = connection(queries, new String[0], new String[0]);
        OracleMetadataRepository repository = new OracleMetadataRepository();

        Assert.assertEquals(0, repository.getViewCount(connection, "TESTUSER"),
                "queue table companion views excluded from view count");
        Assert.assertTrue(repository.getObjectReferences(
                        connection, "TESTUSER", MetadataObjectKind.VIEW).isEmpty(),
                "queue table companion views excluded from tree references");
        Assert.assertTrue(repository.getViews(connection, "TESTUSER").isEmpty(),
                "queue table companion views excluded from view list");

        Assert.assertEquals(3, queries.size(), "all view metadata entry points run their query");
        for (Query query : queries) {
            String sql = query.sql().toLowerCase(Locale.ROOT);
            Assert.assertContains(sql, "not like 'aq$%'",
                    "AQ queue-table companion views are excluded even when legacy metadata is missing");
            Assert.assertNotContains(sql, "count(*)",
                    "view count uses the same list query as the view list");
            Assert.assertEquals(List.of("TESTUSER"), query.parameters(),
                    "view metadata follows the selected schema");
        }
    }

    @Test
    public void otherObjectListsUseDirectDictionaryQueries() throws Exception {
        List<Query> queries = new ArrayList<>();
        Connection connection = connection(queries, new String[0]);
        OracleMetadataRepository repository = new OracleMetadataRepository();

        repository.getViews(connection, "TESTUSER");
        repository.getSequences(connection, "TESTUSER");
        repository.getSynonyms(connection, "TESTUSER");
        repository.getTriggers(connection, "TESTUSER");
        repository.getFunctions(connection, "TESTUSER", false);
        repository.getProcedures(connection, "TESTUSER", false);
        repository.getPackages(connection, "TESTUSER");
        repository.getObjectTypes(connection, "TESTUSER");

        Assert.assertEquals(8, queries.size(), "each object list runs one lightweight query");
        for (Query query : queries) {
            String sql = query.sql().toLowerCase(Locale.ROOT);
            Assert.assertContains(sql, "oracle_maintained = 'n'",
                    "Oracle-maintained rows are filtered directly in each list query");
            Assert.assertNotContains(sql, "not exists",
                    "other object lists avoid correlated Oracle-maintained subqueries");
            Assert.assertEquals(List.of("TESTUSER"), query.parameters(),
                    "every list follows the selected schema");
        }
    }

    @Test
    public void foreignKeyReferencesUseDirectFilteredQuery() throws Exception {
        List<Query> queries = new ArrayList<>();
        Connection connection = connection(queries, new String[0]);
        OracleMetadataRepository repository = new OracleMetadataRepository();

        Assert.assertTrue(repository.getObjectReferences(
                        connection, "TESTUSER", MetadataObjectKind.FOREIGN_KEY).isEmpty(),
                "empty foreign-key result is preserved");
        Assert.assertEquals(1, queries.size(), "foreign-key references run one query");
        String sql = queries.get(0).sql().toLowerCase(Locale.ROOT);
        Assert.assertContains(sql, "left join all_objects o",
                "foreign-key references filter through a direct dictionary join");
        Assert.assertContains(sql, "o.oracle_maintained = 'y'",
                "Oracle-maintained host tables remain excluded");
        Assert.assertNotContains(sql, "not exists",
                "foreign-key references avoid correlated Oracle-maintained probes");
        Assert.assertEquals(List.of("TESTUSER"), queries.get(0).parameters(),
                "foreign-key references follow the selected schema");
    }

    private static Connection connection(List<Query> queries, String[] jobNames) {
        return connection(queries, jobNames, new String[0]);
    }

    private static Connection connection(List<Query> queries, String[] jobNames, String[] queueNames) {
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[]{Connection.class},
                (proxy, method, args) -> {
                    if ("prepareStatement".equals(method.getName())) {
                        String sql = (String) args[0];
                        Query query = new Query(sql, new ArrayList<>());
                        queries.add(query);
                        return preparedStatement(query, jobNames, queueNames);
                    }
                    if ("createStatement".equals(method.getName())) {
                        return emptyStatement();
                    }
                    if ("getMetaData".equals(method.getName())) {
                        return databaseMetaData();
                    }
                    if ("getSchema".equals(method.getName())) {
                        return "SYSTEM";
                    }
                    if ("toString".equals(method.getName())) {
                        return "OracleConnectionProxy";
                    }
                    if ("hashCode".equals(method.getName())) {
                        return System.identityHashCode(proxy);
                    }
                    if ("equals".equals(method.getName())) {
                        return proxy == args[0];
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    private static DatabaseMetaData databaseMetaData() {
        return (DatabaseMetaData) Proxy.newProxyInstance(
                DatabaseMetaData.class.getClassLoader(),
                new Class<?>[]{DatabaseMetaData.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUserName" -> "SYSTEM";
                    case "toString" -> "DatabaseMetaDataProxy";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static Statement emptyStatement() {
        return (Statement) Proxy.newProxyInstance(
                Statement.class.getClassLoader(),
                new Class<?>[]{Statement.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "executeQuery" -> resultSet("", new String[0]);
                    case "close" -> null;
                    case "isClosed" -> false;
                    case "toString" -> "StatementProxy";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static PreparedStatement preparedStatement(Query query, String[] jobNames, String[] queueNames) {
        return (PreparedStatement) Proxy.newProxyInstance(
                PreparedStatement.class.getClassLoader(),
                new Class<?>[]{PreparedStatement.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "setQueryTimeout" -> null;
                    case "setObject" -> {
                        query.parameters().add(args[1]);
                        yield null;
                    }
                    case "executeQuery" -> resultSet(query.sql(), jobNames, queueNames);
                    case "close" -> null;
                    case "isClosed" -> false;
                    case "toString" -> "PreparedStatementProxy";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static ResultSet resultSet(String sql, String[] jobNames) {
        return resultSet(sql, jobNames, new String[0]);
    }

    private static ResultSet resultSet(String sql, String[] jobNames, String[] queueNames) {
        String lowerSql = sql.toLowerCase(Locale.ROOT);
        boolean countQuery = lowerSql.contains("count(*)");
        boolean queueQuery = lowerSql.contains("all_queues");
        boolean indexRowsQuery = lowerSql.contains("from all_indexes ai")
                && lowerSql.contains("ai.generated = 'n'");
        boolean constraintIndexQuery = lowerSql.contains("select c.index_name")
                && lowerSql.contains("from all_constraints c")
                && lowerSql.contains("constraint_type in ('p', 'u')");
        boolean queueTablesQuery = lowerSql.contains("select queue_table from all_queue_tables");
        boolean aqViewsQuery = lowerSql.contains("select view_name")
                && lowerSql.contains("from all_views")
                && lowerSql.contains("view_name like 'aq$%'");
        if (queueQuery && sql.toLowerCase(Locale.ROOT).contains("not like 'aq$\\_%' escape '\\'")) {
            queueNames = java.util.Arrays.stream(queueNames)
                    .filter(name -> !name.toUpperCase(Locale.ROOT).startsWith("AQ$_"))
                    .toArray(String[]::new);
        }
        int[] row = {-1};
        String[] effectiveQueueNames = queueNames;
        return (ResultSet) Proxy.newProxyInstance(
                ResultSet.class.getClassLoader(),
                new Class<?>[]{ResultSet.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "next" -> ++row[0] < (indexRowsQuery ? 3
                            : constraintIndexQuery ? 1
                            : queueTablesQuery ? 1
                            : aqViewsQuery ? 2
                            : countQuery ? 1
                            : queueQuery ? effectiveQueueNames.length
                            : jobNames.length);
                    case "getInt" -> jobNames.length;
                    case "getString" -> indexRowsQuery
                            ? indexRowValue(row[0], String.valueOf(args[0]))
                            : constraintIndexQuery ? "PK_INDEX"
                            : queueTablesQuery ? "TEST_QTAB"
                            : aqViewsQuery ? (row[0] == 0 ? "AQ$TEST_QTAB" : "AQ$_TEST_QTAB_F")
                            : queueQuery
                                ? queueString(effectiveQueueNames, row[0], String.valueOf(args[0]))
                                : jobNames[row[0]];
                    case "close" -> null;
                    case "isClosed" -> false;
                    case "wasNull" -> false;
                    case "toString" -> "ResultSetProxy";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static String queueString(String[] queueNames, int row, String column) {
        return switch (column.toLowerCase(Locale.ROOT)) {
            case "owner" -> "TESTUSER";
            case "queue_table" -> "TEST_QTAB";
            default -> queueNames[row];
        };
    }

    private static String indexRowValue(int row, String column) {
        String[] names = {"IX_NORMAL", "PK_INDEX", "AQ$_TEST_QTAB_T"};
        String[] tables = {"TEST_TABLE", "TEST_TABLE", "TEST_QTAB"};
        return switch (column.toLowerCase(Locale.ROOT)) {
            case "index_name" -> names[row];
            case "table_name" -> tables[row];
            case "index_type" -> "NORMAL";
            case "uniqueness" -> "NONUNIQUE";
            case "status" -> "VALID";
            default -> "";
        };
    }

    private record Query(String sql, List<Object> parameters) {
    }
}
