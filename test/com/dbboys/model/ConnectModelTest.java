package com.dbboys.model;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

/**
 * Tests for core model beans: {@link Connect}, {@link SshConnect}, and
 * {@link TreeData} property accessors and JSON-backed connection props.
 */
public class ConnectModelTest {

    @Test
    public void connectGetterSetterRoundTrip() {
        Connect connect = new Connect();
        connect.setName("local");
        connect.setDbtype("oracle");
        connect.setIp("127.0.0.1");
        connect.setPort("1521");
        connect.setUsername("scott");
        connect.setPassword("tiger");
        connect.setCatalog("ORCL");
        connect.setDriver("oracle.jdbc.OracleDriver");
        connect.setReadonly(true);

        Assert.assertEquals("local", connect.getName(), "name");
        Assert.assertEquals("oracle", connect.getDbtype(), "dbtype");
        Assert.assertEquals("127.0.0.1", connect.getIp(), "ip");
        Assert.assertEquals("1521", connect.getPort(), "port");
        Assert.assertEquals("scott", connect.getUsername(), "username");
        Assert.assertEquals("tiger", connect.getPassword(), "password");
        Assert.assertEquals("ORCL", connect.getCatalog(), "catalog");
        Assert.assertEquals("oracle.jdbc.OracleDriver", connect.getDriver(), "driver");
        Assert.assertTrue(connect.getReadonly(), "readonly");
    }

    @Test
    public void effectiveCatalogPrefersSessionCatalog() {
        Connect connect = new Connect();
        connect.setCatalog("base");
        Assert.assertEquals("base", connect.getEffectiveCatalog(), "fallback to catalog");
        connect.setSessionCatalog("session");
        Assert.assertEquals("session", connect.getEffectiveCatalog(), "session catalog wins");
    }

    @Test
    public void connectCopyConstructorCopiesFields() {
        Connect original = new Connect("original");
        original.setDbtype("mysql");
        original.setIp("10.0.0.1");
        original.setProps("[{\"propName\":\"autoCommit\",\"propValue\":\"true\"}]");
        original.setSqlmode("sqlmode=mysql");
        original.setReadonly(true);
        original.setSshHost("bastion");

        Connect copy = new Connect(original);
        Assert.assertEquals(original.getName(), copy.getName(), "copied name");
        Assert.assertEquals(original.getDbtype(), copy.getDbtype(), "copied dbtype");
        Assert.assertEquals(original.getIp(), copy.getIp(), "copied ip");
        Assert.assertEquals(original.getProps(), copy.getProps(), "copied props");
        Assert.assertEquals(original.getSqlmode(), copy.getSqlmode(), "copied runtime sqlmode");
        Assert.assertEquals(original.getReadonly(), copy.getReadonly(), "copied readonly");
        Assert.assertEquals(original.getSshHost(), copy.getSshHost(), "copied ssh host");
    }

    @Test
    public void connectJsonPropsCanBeReadAndUpdated() {
        Connect connect = new Connect();
        connect.setProps("[{\"propName\":\"autoCommit\",\"propValue\":\"true\"}]");
        Assert.assertEquals("true", connect.getPropByName("autoCommit"), "read prop");
        connect.setPropByName("autoCommit", "false");
        Assert.assertEquals("false", connect.getPropByName("autoCommit"), "updated prop");
    }

    @Test
    public void sshConnectDefaultsAndFlags() {
        SshConnect ssh = new SshConnect("ssh");
        Assert.assertEquals("22", ssh.getPort(), "default port");
        Assert.assertEquals("UTF-8", ssh.getCharset(), "default charset");
        Assert.assertEquals(SshConnect.AUTH_PASSWORD, ssh.getAuthType(), "default auth type");
        Assert.assertTrue(ssh.isAuthPassword(), "default password auth");
        Assert.assertFalse(ssh.isAuthKey(), "not key auth by default");

        ssh.setAuthType(SshConnect.AUTH_KEY);
        ssh.setKeyPath("/home/user/.ssh/id_rsa");
        Assert.assertTrue(ssh.isAuthKey(), "key auth enabled");
        Assert.assertEquals("/home/user/.ssh/id_rsa", ssh.getKeyPath(), "key path");
    }

    @Test
    public void treeDataNameAndRunningProperties() {
        TreeData treeData = new TreeData("node");
        Assert.assertEquals("node", treeData.getName(), "name");
        Assert.assertFalse(treeData.isRunning(), "not running by default");
        treeData.setRunning(true);
        Assert.assertTrue(treeData.isRunning(), "running flag set");
        Assert.assertEquals("node", treeData.toString(), "toString returns name");
    }
}
