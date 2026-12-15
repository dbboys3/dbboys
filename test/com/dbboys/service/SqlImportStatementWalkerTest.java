package com.dbboys.service;

import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.DatabasePlatformResolver;
import com.dbboys.core.DefaultSqlParser;
import com.dbboys.core.DdlRepository;
import com.dbboys.core.InstanceAdminRepository;
import com.dbboys.core.MetadataRepository;
import com.dbboys.core.SqlParser;
import com.dbboys.core.SqlexeRepository;
import com.dbboys.dialect.common.CommonSqlParser;
import com.dbboys.model.Connect;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CancellationException;

/**
 * Verifies the shared import walker applies GBase SQLMODE switches before
 * parsing the following statement and honours cancellation at statement
 * boundaries.
 */
public class SqlImportStatementWalkerTest {

    @Test
    public void gbaseSqlmodeSwitchChangesParserForFollowingStatement() throws Exception {
        SqlParser oracleTrackingParser = new CommonSqlParser() {
            @Override
            protected String resolveEffectiveDialect() {
                return "ORACLE";
            }

            @Override
            protected String multiLineEndPattern() {
                return "(?i)\\bCUSTOMEND\\s*;";
            }

            @Override
            protected boolean isMultiLineSqlStart(String sql) {
                return sql != null
                        && sql.stripLeading().toUpperCase().startsWith("CREATE CUSTOM");
            }

            @Override
            protected boolean isAnonymousBlockStart(String sql) {
                return false;
            }
        };
        DatabasePlatformResolver resolver = resolverUsingParser("ORACLE", oracleTrackingParser);
        List<String> statements = new ArrayList<>();
        List<Boolean> multiLineFlags = new ArrayList<>();

        int count = SqlImportStatementWalker.walk(
                resolver,
                new Connect(),
                new DefaultSqlParser(),
                "SET ENVIRONMENT SQLMODE 'Oracle';\nCREATE CUSTOM\nSELECT 2;\nCUSTOMEND;",
                () -> false,
                (statement, multiLineSql) -> {
                    statements.add(statement);
                    multiLineFlags.add(multiLineSql);
                    return 1;
                });

        Assert.assertEquals(2, count, "two executable statements");
        Assert.assertEquals(2, statements.size(), "both statements visited");
        Assert.assertTrue(statements.get(1).contains("CUSTOMEND"),
                "following statement was parsed by the selected SQLMODE parser");
        Assert.assertTrue(multiLineFlags.get(1),
                "SQLMODE parser's multiline rule was applied");
    }

    @Test
    public void cancellationStopsBeforeFollowingStatement() throws Exception {
        List<String> statements = new ArrayList<>();
        boolean cancelled = false;
        try {
            SqlImportStatementWalker.walk(
                    resolverUsingParser("ORACLE", new DefaultSqlParser()),
                    new Connect(),
                    new DefaultSqlParser(),
                    "SET ENVIRONMENT SQLMODE 'Oracle';\nSELECT 2;",
                    () -> !statements.isEmpty(),
                    (statement, multiLineSql) -> {
                        statements.add(statement);
                        return 1;
                    });
        } catch (CancellationException expected) {
            cancelled = true;
        }

        Assert.assertTrue(cancelled, "walker observes cancellation flag");
        Assert.assertEquals(1, statements.size(), "no following statement is executed");
    }

    private static DatabasePlatformResolver resolverUsingParser(String dbType, SqlParser parser) {
        DatabasePlatform platform = (DatabasePlatform) Proxy.newProxyInstance(
                DatabasePlatform.class.getClassLoader(),
                new Class<?>[]{DatabasePlatform.class},
                (proxy, method, args) -> {
                    if ("parser".equals(method.getName())) {
                        return parser;
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
        return new DatabasePlatformResolver() {
            @Override
            public MetadataRepository metadata(Connect connect) {
                return null;
            }

            @Override
            public SqlexeRepository sqlexe(Connect connect) {
                return null;
            }

            @Override
            public DdlRepository ddl(Connect connect) {
                return null;
            }

            @Override
            public InstanceAdminRepository admin(Connect connect) {
                return null;
            }

            @Override
            public Collection<DatabasePlatform> allPlatforms() {
                return List.of(platform);
            }

            @Override
            public DatabasePlatform getPlatform(String requestedDbType) {
                return dbType.equalsIgnoreCase(requestedDbType) ? platform : null;
            }

            @Override
            public DatabasePlatform requirePlatform(Connect connect) {
                return platform;
            }

            @Override
            public DatabasePlatform requirePlatform(String requestedDbType) {
                return platform;
            }
        };
    }
}
