package com.dbboys.ui.controller.tree;

import com.dbboys.app.AppContext;
import com.dbboys.dialect.mysql.MysqlDialect;
import com.dbboys.model.Connect;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.Method;

public class DatabaseImportHandlerTest {

    @Test
    public void oracleBootstrapKeepsLoginSessionInsteadOfUsingServiceAsSchema() throws Exception {
        AppContext.init();
        Connect oracle = new Connect();
        oracle.setDbtype("ORACLE");
        oracle.setCatalog("ORCL");
        oracle.setSessionCatalog("SYSTEM");

        applyImportBootstrapConnectionProps(oracle);

        Assert.assertEquals("ORCL", oracle.getCatalog(), "Oracle service name remains unchanged");
        Assert.assertEquals("SYSTEM", oracle.getSessionCatalog(),
                "Oracle bootstrap keeps the login schema instead of switching to ORCL");
    }

    @Test
    public void databasePlatformBootstrapStillUsesDefaultDatabase() throws Exception {
        AppContext.init();
        Connect mysql = new Connect();
        mysql.setDbtype("MYSQL");
        mysql.setCatalog("olddb");
        mysql.setSessionCatalog("olddb");
        String defaultDatabase = new MysqlDialect().defaultDatabase();

        applyImportBootstrapConnectionProps(mysql);

        Assert.assertEquals(defaultDatabase, mysql.getCatalog(), "MySQL bootstrap catalog uses default database");
        Assert.assertEquals(defaultDatabase, mysql.getSessionCatalog(),
                "MySQL bootstrap session uses default database");
    }

    private static void applyImportBootstrapConnectionProps(Connect connect) throws Exception {
        Method method = DatabaseImportHandler.class.getDeclaredMethod(
                "applyImportBootstrapConnectionProps", Connect.class);
        method.setAccessible(true);
        method.invoke(null, connect);
    }
}
