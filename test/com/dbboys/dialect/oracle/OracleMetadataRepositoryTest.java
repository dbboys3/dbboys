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

    private static Connection connection(List<Query> queries, String[] jobNames) {
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[]{Connection.class},
                (proxy, method, args) -> {
                    if ("prepareStatement".equals(method.getName())) {
                        String sql = (String) args[0];
                        Query query = new Query(sql, new ArrayList<>());
                        queries.add(query);
                        return preparedStatement(query, jobNames);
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

    private static PreparedStatement preparedStatement(Query query, String[] jobNames) {
        return (PreparedStatement) Proxy.newProxyInstance(
                PreparedStatement.class.getClassLoader(),
                new Class<?>[]{PreparedStatement.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "setQueryTimeout" -> null;
                    case "setObject" -> {
                        query.parameters().add(args[1]);
                        yield null;
                    }
                    case "executeQuery" -> resultSet(query.sql(), jobNames);
                    case "close" -> null;
                    case "isClosed" -> false;
                    case "toString" -> "PreparedStatementProxy";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static ResultSet resultSet(String sql, String[] jobNames) {
        boolean countQuery = sql.toLowerCase(Locale.ROOT).contains("count(*)");
        int[] row = {-1};
        return (ResultSet) Proxy.newProxyInstance(
                ResultSet.class.getClassLoader(),
                new Class<?>[]{ResultSet.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "next" -> ++row[0] < (countQuery ? 1 : jobNames.length);
                    case "getInt" -> jobNames.length;
                    case "getString" -> jobNames[row[0]];
                    case "close" -> null;
                    case "isClosed" -> false;
                    case "wasNull" -> false;
                    case "toString" -> "ResultSetProxy";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private record Query(String sql, List<Object> parameters) {
    }
}
