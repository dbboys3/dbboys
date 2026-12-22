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
            Assert.assertContains(query.sql().toLowerCase(Locale.ROOT), "from all_queue_tables qt",
                    "table metadata excludes AQ queue tables");
            Assert.assertContains(query.sql().toLowerCase(Locale.ROOT), "queue_table =",
                    "queue table exclusion compares the owning AQ table");
            Assert.assertContains(query.sql().toLowerCase(Locale.ROOT), "aq.object_name = 'aq$' ||",
                    "legacy AQ backing tables are also excluded by their companion view");
        }
    }

    @Test
    public void queueTableIndexesAreExcludedFromIndexMetadataQueries() throws Exception {
        List<Query> queries = new ArrayList<>();
        Connection connection = connection(queries, new String[0], new String[0]);
        OracleMetadataRepository repository = new OracleMetadataRepository();

        Assert.assertEquals(0, repository.getIndexCount(connection, "TESTUSER"),
                "queue table indexes excluded from index count");
        Assert.assertTrue(repository.getObjectReferences(
                        connection, "TESTUSER", MetadataObjectKind.INDEX).isEmpty(),
                "queue table indexes excluded from tree references");
        Assert.assertTrue(repository.getIndexes(connection, "TESTUSER").isEmpty(),
                "queue table indexes excluded from index list");

        Assert.assertEquals(3, queries.size(), "all index metadata entry points run their query");
        for (Query query : queries) {
            String sql = query.sql().toLowerCase(Locale.ROOT);
            Assert.assertContains(sql, "from all_queue_tables qt",
                    "index metadata excludes indexes on AQ queue tables");
            Assert.assertContains(sql, "qt.owner = i.table_owner",
                    "queue table owner is matched through the index host table");
            Assert.assertContains(sql, "qt.queue_table = i.table_name",
                    "index host table is matched against the AQ queue table");
            Assert.assertContains(sql, "aq.object_name = 'aq$' || i.table_name",
                    "legacy AQ table indexes are also excluded");
        }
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
        boolean countQuery = sql.toLowerCase(Locale.ROOT).contains("count(*)");
        boolean queueQuery = sql.toLowerCase(Locale.ROOT).contains("all_queues");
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
                    case "next" -> ++row[0] < (countQuery ? 1 : queueQuery ? effectiveQueueNames.length : jobNames.length);
                    case "getInt" -> jobNames.length;
                    case "getString" -> queueQuery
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

    private record Query(String sql, List<Object> parameters) {
    }
}
