package com.dbboys.dialect.common;

import com.dbboys.dialect.gbase8c.Gbase8cSqlexeRepository;
import com.dbboys.dialect.kingbase.KingbaseSqlexeRepository;
import com.dbboys.dialect.opengauss.OpenGaussSqlexeRepository;
import com.dbboys.dialect.postgresql.PostgresqlSqlexeRepository;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

public class PostgreSqlDdlTransactionTest {

    @Test
    public void postgresqlFamilyDdlIsTransactional() {
        Assert.assertFalse(new PostgresqlSqlexeRepository().autoCommitsDdl(),
                "postgresql ddl can be rolled back in manual commit mode");
        Assert.assertFalse(new OpenGaussSqlexeRepository().autoCommitsDdl(),
                "opengauss ddl can be rolled back in manual commit mode");
        Assert.assertFalse(new Gbase8cSqlexeRepository().autoCommitsDdl(),
                "gbase 8c ddl can be rolled back in manual commit mode");
        Assert.assertFalse(new KingbaseSqlexeRepository().autoCommitsDdl(),
                "kingbase ddl can be rolled back in manual commit mode");
    }
}
