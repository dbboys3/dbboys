package com.dbboys.core;

import com.dbboys.dialect.gbase8s.Gbase8sSqlParser;
import com.dbboys.dialect.mysql.MysqlSqlParser;
import com.dbboys.dialect.oracle.OracleSqlParser;
import com.dbboys.dialect.postgresql.PostgresqlSqlParser;
import com.dbboys.model.Connect;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

/**
 * SQL parser routing is driven by SQLMODE before the actual database product.
 */
public class SqlParserSelectorTest {

    @Test
    public void resolveOrDefaultHandlesNullOrBlankDbTypeWithoutErrorLogs() {
        DatabasePlatformResolver resolver = resolver();
        try (com.dbboys.test.LogCapture capture =
                     com.dbboys.test.LogCapture.start("com.dbboys.core.SqlParserSelector")) {
            Assert.assertTrue(SqlParserSelector.resolveOrDefault(resolver, null, null)
                    instanceof com.dbboys.core.DefaultSqlParser, "null connect uses DefaultSqlParser");

            com.dbboys.model.Connect empty = new com.dbboys.model.Connect();
            Assert.assertTrue(SqlParserSelector.resolveOrDefault(resolver, empty, null)
                    instanceof com.dbboys.core.DefaultSqlParser, "null dbtype uses DefaultSqlParser");

            empty.setDbtype("");
            Assert.assertTrue(SqlParserSelector.resolveOrDefault(resolver, empty, "mysql")
                    instanceof com.dbboys.core.DefaultSqlParser, "empty dbtype uses DefaultSqlParser");

            empty.setDbtype("   ");
            Assert.assertTrue(SqlParserSelector.resolveOrDefault(resolver, empty, null)
                    instanceof com.dbboys.core.DefaultSqlParser, "blank dbtype uses DefaultSqlParser");

            Assert.assertEquals(0, capture.errorEvents().size(),
                    "no Unsupported database type ERROR logged for unselected connection");
        }
    }

    @Test
    public void resolveOrDefaultFallsBackForUnknownDbTypeAndResolvesMysqlParser() {
        DatabasePlatformResolver resolver = resolver();
        try (com.dbboys.test.LogCapture capture =
                     com.dbboys.test.LogCapture.start("com.dbboys.core.SqlParserSelector")) {
            com.dbboys.model.Connect unknown = new com.dbboys.model.Connect();
            unknown.setDbtype("NO_SUCH_DATABASE_TYPE");
            Assert.assertTrue(SqlParserSelector.resolveOrDefault(resolver, unknown, null)
                    instanceof com.dbboys.core.DefaultSqlParser, "unknown dbtype falls back to DefaultSqlParser");

            com.dbboys.model.Connect mysql = new com.dbboys.model.Connect();
            mysql.setDbtype("MYSQL");
            Assert.assertTrue(SqlParserSelector.resolveOrDefault(resolver, mysql, null)
                    instanceof com.dbboys.dialect.mysql.MysqlSqlParser, "MYSQL dbtype resolves MysqlSqlParser");

            Assert.assertEquals(0, capture.errorEvents().size(), "fallback and valid resolution log no ERRORs");
        }
    }

    private static final class ParserPlatform implements DatabasePlatform {
        private final String dbType;
        private final SqlParser parser;

        private ParserPlatform(String dbType, SqlParser parser) {
            this.dbType = dbType;
            this.parser = parser;
        }

        @Override
        public String getDbType() {
            return dbType;
        }

        @Override
        public ConnectionSupport connection() {
            return null;
        }

        @Override
        public MetadataRepository metadata() {
            return null;
        }

        @Override
        public SqlexeRepository sql() {
            return null;
        }

        @Override
        public DdlRepository ddl() {
            return null;
        }

        @Override
        public InstanceAdminRepository admin() {
            return null;
        }

        @Override
        public SqlParser parser() {
            return parser;
        }
    }

    @Test
    public void preferredSqlModeWins() {
        Connect connect = new Connect();
        connect.setDbtype("kingbase");
        connect.setSqlmode("sqlmode=mysql");
        connect.setProps("[{\"propName\":\"SQLMODE\",\"propValue\":\"mysql\"}]");

        SqlParser parser = SqlParserSelector.resolve(resolver(), connect, "sqlmode=oracle");

        Assert.assertTrue(parser instanceof OracleSqlParser, "explicit SQLMODE parser");
    }

    @Test
    public void connectionSqlModeWinsOverPropertiesAndDbType() {
        Connect connect = new Connect();
        connect.setDbtype("kingbase");
        connect.setSqlmode("sqlmode=mysql");
        connect.setProps("[{\"propName\":\"SQLMODE\",\"propValue\":\"oracle\"}]");

        SqlParser parser = SqlParserSelector.resolve(resolver(), connect, null);

        Assert.assertTrue(parser instanceof MysqlSqlParser, "connection SQLMODE parser");
    }

    @Test
    public void configuredSqlModeIsUsedWhenConnectionModeIsBlank() {
        Connect connect = new Connect();
        connect.setDbtype("kingbase");
        connect.setProps("[{\"propName\":\"SQLMODE\",\"propValue\":\"oracle\"}]");

        SqlParser parser = SqlParserSelector.resolve(resolver(), connect, "");

        Assert.assertTrue(parser instanceof OracleSqlParser, "configured SQLMODE parser");
    }

    @Test
    public void configuredPostgresqlSqlModeIsNotDiscarded() {
        Connect connect = new Connect();
        connect.setDbtype("kingbase");
        connect.setProps("[{\"propName\":\"SQLMODE\",\"propValue\":\"pg\"}]");

        SqlParser parser = SqlParserSelector.resolve(resolver(), connect, null);

        Assert.assertTrue(parser instanceof PostgresqlSqlParser, "configured pg SQLMODE parser");
    }

    @Test
    public void actualDatabaseTypeIsFallback() {
        Connect connect = new Connect();
        connect.setDbtype("postgresql");
        connect.setSqlmode("sqlmode=unknown");

        SqlParser parser = SqlParserSelector.resolve(resolver(), connect, null);

        Assert.assertTrue(parser instanceof PostgresqlSqlParser, "actual database parser");
    }

    @Test
    public void knownSqlModeAliasesResolveToSyntaxFamilies() {
        Assert.assertEquals("ORACLE", SqlParserSelector.parserDbType("Oracle"), "oracle");
        Assert.assertEquals("MYSQL", SqlParserSelector.parserDbType("sqlmode=oceanbase"), "oceanbase");
        Assert.assertEquals("POSTGRESQL", SqlParserSelector.parserDbType("pg"), "pg");
        Assert.assertEquals("SQLSERVER", SqlParserSelector.parserDbType("mssql"), "mssql");
        Assert.assertEquals("GBASE 8S", SqlParserSelector.parserDbType("informix"), "informix");
        Assert.assertNull(SqlParserSelector.parserDbType("sqlmode=none"), "none");
    }

    private static DatabasePlatformResolver resolver() {
        DatabasePlatforms platforms = new DatabasePlatforms();
        platforms.register("KINGBASE", new ParserPlatform("KINGBASE", new PostgresqlSqlParser()));
        platforms.register("ORACLE", new ParserPlatform("ORACLE", new OracleSqlParser()));
        platforms.register("MYSQL", new ParserPlatform("MYSQL", new MysqlSqlParser()));
        platforms.register("POSTGRESQL", new ParserPlatform("POSTGRESQL", new PostgresqlSqlParser()));
        platforms.register("GBASE 8S", new ParserPlatform("GBASE 8S", new Gbase8sSqlParser()));
        return platforms;
    }
}
