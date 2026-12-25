package com.dbboys.core;

import com.dbboys.dialect.kingbase.KingbaseDialect;
import com.dbboys.model.Connect;
import com.dbboys.model.Schema;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.Properties;

public class ConnectionServiceImplTest {

    @Test
    public void sourceConnectionIgnoresOnlyTrimTrailingSpaces() {
        Connect connect = new Connect();
        connect.setUsername("tester");
        connect.setPassword("secret");
        connect.setProps("["
                + "{\"propName\":\"IFX_TRIMTRAILINGSPACES\",\"propValue\":\"1\"},"
                + "{\"propName\":\"DB_LOCALE\",\"propValue\":\"en_US\"}"
                + "]");

        Properties regular = ConnectionServiceImpl.buildConnectionProperties(connect, false);
        Assert.assertEquals("1", regular.getProperty("IFX_TRIMTRAILINGSPACES"),
                "regular connection keeps trim property");

        Properties source = ConnectionServiceImpl.buildConnectionProperties(connect, true);
        Assert.assertNull(source.getProperty("IFX_TRIMTRAILINGSPACES"),
                "source connection ignores trim property");
        Assert.assertEquals("en_US", source.getProperty("DB_LOCALE"),
                "other connection properties are preserved");
    }

    @Test
    public void dedicatedSessionForSchemaKeepsParentDatabaseInJdbcUrl() throws Exception {
        DatabasePlatforms platforms = new DatabasePlatforms();
        KingbaseDialect dialect = new KingbaseDialect();
        platforms.register(dialect);
        ConnectionServiceImpl service = new ConnectionServiceImpl(platforms);

        Connect base = new Connect();
        base.setDbtype("KINGBASE");
        base.setIp("127.0.0.1");
        base.setPort("54321");
        base.setCatalog("test");
        base.setSessionCatalog("test");
        base.setDriver("kingbase8-9.0.0.jar");

        Schema schema = new Schema("public");
        schema.setParentDb("test");
        Connect session = service.buildDedicatedSessionConnect(base, schema);

        Assert.assertEquals("test", session.getCatalog(), "JDBC database stays on parent DB");
        Assert.assertEquals("public", session.getSessionCatalog(), "session schema is target schema");
        Assert.assertEquals("jdbc:kingbase8://127.0.0.1:54321/test",
                dialect.connection().getConnectionParams(session).getUrl(),
                "JDBC URL connects to parent database rather than schema name");
    }

}
