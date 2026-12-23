package com.dbboys.service;

import com.dbboys.model.ColumnsInfo;
import com.dbboys.model.Connect;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.List;

public class GeneratedColumnPolicyTest {

    @Test
    public void generatedColumnPolicyIgnoresOnlyComputedColumns() {
        ColumnsInfo id = column("id");
        id.setIsAutoincrement(true);
        ColumnsInfo name = column("name");
        ColumnsInfo doubled = column("doubled");
        doubled.setGenerationExpression("id * 2");

        Assert.assertFalse(GeneratedColumnPolicy.isGeneratedColumn(id),
                "auto-increment is outside generated-column policy");
        Assert.assertTrue(GeneratedColumnPolicy.isGeneratedColumn(doubled),
                "generation expression marks generated column");
        Assert.assertEquals(List.of("id", "name"),
                GeneratedColumnPolicy.insertColumnsIfGenerated(List.of(id, name, doubled)),
                "explicit insert columns omit only generated column");
        Assert.assertEquals(2,
                GeneratedColumnPolicy.writableColumns(List.of(id, name, doubled)).size(),
                "writable import columns omit generated column");
        Assert.assertNull(GeneratedColumnPolicy.insertColumnsIfGenerated(List.of(id, name)),
                "tables without generated columns keep legacy SQL shape");
    }

    @Test
    public void generatedFlagAndStorageAlsoMarkGeneratedColumns() {
        ColumnsInfo pgFlag = column("pg_gen");
        pgFlag.setGeneratedColumn(true);
        ColumnsInfo mysqlStorage = column("mysql_gen");
        mysqlStorage.setGenerationStorage("STORED");
        ColumnsInfo plain = column("plain");

        Assert.assertTrue(GeneratedColumnPolicy.isGeneratedColumn(pgFlag), "boolean flag marks generated");
        Assert.assertTrue(GeneratedColumnPolicy.isGeneratedColumn(mysqlStorage), "storage marker marks generated");
        Assert.assertFalse(GeneratedColumnPolicy.isGeneratedColumn(plain), "plain column not generated");
        Assert.assertEquals(List.of("plain"),
                GeneratedColumnPolicy.insertColumnsIfGenerated(List.of(pgFlag, plain, mysqlStorage)),
                "explicit columns omit flagged generated columns");
    }

    @Test
    public void quoteColumnListUsesConnectionIdentifierRules() {
        Connect mysql = new Connect();
        mysql.setDbtype("MYSQL");
        Assert.assertEquals("`id`,`name`",
                GeneratedColumnPolicy.quoteColumnList(mysql, List.of("id", "name")),
                "MySQL identifiers quoted consistently");

        Connect sqlserver = new Connect();
        sqlserver.setDbtype("SQLSERVER");
        Assert.assertEquals("[id],[name]",
                GeneratedColumnPolicy.quoteColumnList(sqlserver, List.of("id", "name")),
                "SQL Server identifiers quoted consistently");
    }

    private static ColumnsInfo column(String name) {
        ColumnsInfo column = new ColumnsInfo();
        column.setColName(name);
        column.setColType("VARCHAR");
        return column;
    }
}
