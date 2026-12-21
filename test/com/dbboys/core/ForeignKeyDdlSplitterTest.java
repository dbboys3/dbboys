package com.dbboys.core;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

/**
 * 外键拆分边界：只移动 FOREIGN KEY，主键/唯一/CHECK 等其他约束保持数据前。
 */
public class ForeignKeyDdlSplitterTest {

    @Test
    public void onlyForeignKeyIsMovedFromCreateTable() {
        String ddl = """
                CREATE TABLE `child` (
                  `id` int NOT NULL,
                  `code` varchar(20) DEFAULT 'x',
                  `parent_id` int,
                  CONSTRAINT `pk_child` PRIMARY KEY (`id`),
                  CONSTRAINT `uk_child_code` UNIQUE (`code`),
                  CONSTRAINT `ck_child_code` CHECK (length(`code`) > 0),
                  CONSTRAINT `fk_child_parent` FOREIGN KEY (`parent_id`)
                    REFERENCES `parent` (`id`) ON DELETE CASCADE
                ) ENGINE=InnoDB;
                """;

        ForeignKeyDdlSplitter.Parts parts = ForeignKeyDdlSplitter.split(ddl);

        Assert.assertContains(parts.preDataSql(), "CONSTRAINT `pk_child` PRIMARY KEY", "主键保留");
        Assert.assertContains(parts.preDataSql(), "CONSTRAINT `uk_child_code` UNIQUE", "唯一约束保留");
        Assert.assertContains(parts.preDataSql(), "CONSTRAINT `ck_child_code` CHECK", "CHECK 保留");
        Assert.assertContains(parts.preDataSql(), "DEFAULT 'x'", "默认值保留");
        Assert.assertNotContains(parts.preDataSql(), "FOREIGN KEY", "外键移出数据前脚本");
        Assert.assertContains(parts.postDataSql(),
                "ALTER TABLE `child` ADD CONSTRAINT `fk_child_parent` FOREIGN KEY",
                "外键追加到数据后脚本");
    }

    @Test
    public void onlyForeignKeyAlterIsMoved() {
        String ddl = """
                CREATE TABLE t (id int PRIMARY KEY, code varchar(20) UNIQUE, parent_id int);
                ALTER TABLE t ADD CONSTRAINT ck_t CHECK (id > 0);
                ALTER TABLE t ADD CONSTRAINT fk_t FOREIGN KEY (parent_id) REFERENCES parent(id);
                CREATE TRIGGER tr_t BEFORE INSERT ON t FOR EACH ROW SET NEW.id = NEW.id;
                """;

        ForeignKeyDdlSplitter.Parts parts = ForeignKeyDdlSplitter.split(ddl);

        Assert.assertContains(parts.preDataSql(), "id int PRIMARY KEY", "列级主键不受影响");
        Assert.assertContains(parts.preDataSql(), "ADD CONSTRAINT ck_t CHECK", "CHECK ALTER 保持前置");
        Assert.assertContains(parts.preDataSql(), "CREATE TRIGGER tr_t", "触发器不由外键拆分器处理");
        Assert.assertNotContains(parts.preDataSql(), "ADD CONSTRAINT fk_t FOREIGN KEY", "外键 ALTER 后置");
        Assert.assertContains(parts.postDataSql(), "ADD CONSTRAINT fk_t FOREIGN KEY", "外键在后置脚本");
        Assert.assertNotContains(parts.postDataSql(), "ck_t CHECK", "CHECK 不进入后置脚本");
    }

    @Test
    public void splitKeepsExistingPostScriptAndTableNameModifiers() {
        String pre = "CREATE TABLE IF NOT EXISTS [sales].[t] "
                + "(id int, CONSTRAINT [pk_t] PRIMARY KEY (id), "
                + "CONSTRAINT [fk_t] FOREIGN KEY (id) REFERENCES [sales].[parent](id));";
        String post = "CREATE TRIGGER [tr_t] ON [sales].[t] AFTER INSERT AS SELECT 1;";

        ForeignKeyDdlSplitter.Parts parts = ForeignKeyDdlSplitter.split(pre, post);

        Assert.assertContains(parts.preDataSql(), "CONSTRAINT [pk_t] PRIMARY KEY", "主键保留");
        Assert.assertContains(parts.postDataSql(), "CREATE TRIGGER [tr_t]", "已有后置触发器保留");
        Assert.assertContains(parts.postDataSql(),
                "ALTER TABLE [sales].[t] ADD CONSTRAINT [fk_t] FOREIGN KEY",
                "外键使用真实表名");
    }

    @Test
    public void sqliteFallsBackToInlineForeignKeys() {
        Assert.assertTrue(!ForeignKeyDdlSplitter.supportsSeparatedForeignKeys("SQLITE"),
                "SQLite 不支持 ALTER ADD FOREIGN KEY");
        Assert.assertTrue(ForeignKeyDdlSplitter.supportsSeparatedForeignKeys("MYSQL"),
                "MySQL 支持后置外键");
    }

    @Test
    public void foreignKeyBlockPrecedesExistingPostContent() {
        String pre = "CREATE TABLE t (id int PRIMARY KEY, parent_id int, "
                + "CONSTRAINT fk_t FOREIGN KEY (parent_id) REFERENCES parent(id));";
        String post = "CREATE TRIGGER tr_t BEFORE INSERT ON t FOR EACH ROW SET NEW.id = NEW.id;";

        ForeignKeyDdlSplitter.Parts parts = ForeignKeyDdlSplitter.split(pre, post);

        int fkIndex = parts.postDataSql().indexOf("ADD CONSTRAINT fk_t FOREIGN KEY");
        int triggerIndex = parts.postDataSql().indexOf("CREATE TRIGGER tr_t");
        Assert.assertTrue(fkIndex >= 0, "外键在后置脚本");
        Assert.assertTrue(triggerIndex > fkIndex, "外键块位于已有后置内容（触发器）之前");
        Assert.assertNotContains(parts.postDataSql(), "-- ### START: output",
                "外键块不生成分节说明注释");
        Assert.assertNotContains(parts.postDataSql(), "-- ### FINISH: output",
                "外键块不生成分节结束注释");
    }

    @Test
    public void createTableInsideCommentIsNotRewritten() {
        String ddl = """
                CREATE TABLE real_t (id int PRIMARY KEY);
                --       Create Table #TempT(KMZDM char(20),KMZMC char(30),YSFX char(4))
                CREATE VIEW v_t AS SELECT id FROM real_t;
                """;

        ForeignKeyDdlSplitter.Parts parts = ForeignKeyDdlSplitter.split(ddl);

        Assert.assertContains(parts.preDataSql(),
                "--       Create Table #TempT(KMZDM char(20),KMZMC char(30),YSFX char(4))",
                "注释里的 Create Table 原样保留");
    }

    @Test
    public void createTableInsideStringIsNotRewritten() {
        String ddl = """
                CREATE TABLE real_t (id int PRIMARY KEY, note varchar(200) DEFAULT 'CREATE TABLE x (a int, b int)');
                """;

        ForeignKeyDdlSplitter.Parts parts = ForeignKeyDdlSplitter.split(ddl);

        Assert.assertContains(parts.preDataSql(),
                "'CREATE TABLE x (a int, b int)'",
                "字符串里的 CREATE TABLE 原样保留");
    }

    @Test
    public void foreignKeyWordsInsideAlterCommentDoNotMoveStatement() {
        String ddl = """
                ALTER TABLE t ADD CONSTRAINT ck_t CHECK (id > 0); -- ADD CONSTRAINT fk_x FOREIGN KEY (id) REFERENCES p(id)
                """;

        ForeignKeyDdlSplitter.Parts parts = ForeignKeyDdlSplitter.split(ddl);

        Assert.assertContains(parts.preDataSql(), "ADD CONSTRAINT ck_t CHECK",
                "仅注释提到 FOREIGN KEY 的 ALTER 保持前置");
        Assert.assertNotContains(parts.postDataSql(), "ck_t", "该 ALTER 不进入后置脚本");
    }
}
