package com.dbboys.dialect.common;

import com.dbboys.core.DatabasePlatform;
import com.dbboys.dialect.gbase8c.Gbase8cDialect;
import com.dbboys.dialect.kingbase.KingbaseDialect;
import com.dbboys.dialect.opengauss.OpenGaussDialect;
import com.dbboys.dialect.postgresql.PostgresqlDialect;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.List;

public class PostgreSqlFamilyArchitectureTest {

    @Test
    public void productsShareFamilyRepositories() {
        List<DatabasePlatform> platforms = List.of(
                new PostgresqlDialect(),
                new KingbaseDialect(),
                new OpenGaussDialect(),
                new Gbase8cDialect()
        );

        for (DatabasePlatform platform : platforms) {
            String dbType = platform.getDbType();
            Assert.assertTrue(platform instanceof PostgreSqlFamilyDialect,
                    dbType + " uses the family platform");
            Assert.assertTrue(platform.sql() instanceof PostgreSqlFamilySqlexeRepository,
                    dbType + " uses the family SQL repository");
            Assert.assertTrue(platform.ddl() instanceof PostgreSqlFamilyDdlRepository,
                    dbType + " uses the family DDL repository");
            Assert.assertTrue(platform.metadata() instanceof PostgreSqlFamilyMetadataRepository,
                    dbType + " uses the family metadata repository");
            Assert.assertTrue(platform.parser() instanceof PostgreSqlFamilySqlParser,
                    dbType + " uses the family parser");
        }
    }
}
