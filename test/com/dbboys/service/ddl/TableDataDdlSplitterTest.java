package com.dbboys.service.ddl;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

public class TableDataDdlSplitterTest {

    @Test
    public void movesStandaloneIndexesAndForeignKeysBehindData() {
        String pre = """
                CREATE TABLE child (
                  id NUMBER PRIMARY KEY,
                  parent_id NUMBER,
                  CONSTRAINT FK_CHILD_PARENT FOREIGN KEY (parent_id) REFERENCES parent(id)
                );
                CREATE INDEX idx_child_parent ON child(parent_id);
                CREATE UNIQUE INDEX uq_child_code ON child(id);
                """;
        String post = "CREATE TRIGGER trg_child BEFORE INSERT ON child FOR EACH ROW BEGIN NULL; END;";

        TableDataDdlSplitter.Parts parts = TableDataDdlSplitter.splitForExport("ORACLE", pre, post);

        Assert.assertContains(parts.preDataSql(), "CREATE TABLE child", "table DDL remains before data");
        Assert.assertNotContains(parts.preDataSql(), "CREATE INDEX", "indexes moved after data");
        Assert.assertNotContains(parts.preDataSql(), "FOREIGN KEY", "foreign key moved after data");
        int index = parts.postDataSql().indexOf("CREATE INDEX idx_child_parent");
        int uniqueIndex = parts.postDataSql().indexOf("CREATE UNIQUE INDEX uq_child_code");
        int foreignKey = parts.postDataSql().indexOf("FOREIGN KEY");
        int trigger = parts.postDataSql().indexOf("CREATE TRIGGER");
        Assert.assertTrue(index >= 0 && uniqueIndex > index,
                "standalone indexes stay in original order in post-data DDL");
        Assert.assertTrue(foreignKey > uniqueIndex, "foreign keys follow indexes");
        Assert.assertTrue(trigger > foreignKey, "triggers stay last");
    }

    @Test
    public void keepsSqliteInlineForeignKeysButDefersIndexes() {
        String pre = """
                CREATE TABLE child (
                  id INTEGER PRIMARY KEY,
                  parent_id INTEGER,
                  FOREIGN KEY(parent_id) REFERENCES parent(id)
                );
                CREATE INDEX idx_child_parent ON child(parent_id);
                """;
        String post = "CREATE TRIGGER trg_child AFTER INSERT ON child BEGIN SELECT 1; END;";

        TableDataDdlSplitter.Parts parts = TableDataDdlSplitter.splitForExport("SQLITE", pre, post);

        Assert.assertContains(parts.preDataSql(), "FOREIGN KEY(parent_id)",
                "SQLite keeps inline foreign keys in CREATE TABLE");
        Assert.assertNotContains(parts.preDataSql(), "CREATE INDEX", "SQLite indexes are deferred");
        Assert.assertTrue(parts.postDataSql().indexOf("CREATE INDEX") < parts.postDataSql().indexOf("CREATE TRIGGER"),
                "SQLite index DDL is written before triggers");
    }
}
