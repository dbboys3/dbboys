package com.dbboys.core;

import com.dbboys.model.Connect;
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
    public void gbaseBackgroundSqlTriggersSessionInitOnlyForSystemCatalogs() {
        Assert.assertFalse(
                MetaObjectService.requiresGbaseSystemCatalog(
                        "update statistics high for table `orders`(`id`)"),
                "statistics SQL does not access a system catalog");
        Assert.assertFalse(
                MetaObjectService.requiresGbaseSystemCatalog(
                        "alter table `orders` add column `code` varchar(20)"),
                "object DDL does not access a system catalog");
        Assert.assertTrue(
                MetaObjectService.requiresGbaseSystemCatalog(
                        "select * from systables where tabid = 100"),
                "systables requires GBase session initialization");
        Assert.assertTrue(
                MetaObjectService.requiresGbaseSystemCatalog(
                        "select * from sysmaster:sysdatabases"),
                "sysmaster syntax requires GBase session initialization");
    }
}
