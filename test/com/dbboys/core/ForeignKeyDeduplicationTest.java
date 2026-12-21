package com.dbboys.core;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

public class ForeignKeyDeduplicationTest {

    @Test
    public void extractedForeignKeyReplacesExistingPostStatementsWithoutSectionComments() {
        String pre = "CREATE TABLE child (id int PRIMARY KEY, parent_id int, "
                + "CONSTRAINT fk_child FOREIGN KEY (parent_id) REFERENCES parent(id));";
        String post = """
                ALTER TABLE child ADD FOREIGN KEY (parent_id) REFERENCES parent(id);
                CREATE INDEX idx_child ON child(parent_id);
                """;

        ForeignKeyDdlSplitter.Parts parts = ForeignKeyDdlSplitter.split(pre, post);

        Assert.assertNotContains(parts.postDataSql(), "-- ### START: output",
                "no section-start comment generated");
        Assert.assertNotContains(parts.postDataSql(), "-- ### FINISH: output",
                "no section-end comment generated");
        Assert.assertNotContains(parts.postDataSql(), "ALTER TABLE child ADD FOREIGN KEY",
                "existing duplicate foreign-key statement replaced");
        Assert.assertContains(parts.postDataSql(), "ALTER TABLE child ADD CONSTRAINT fk_child",
                "extracted foreign key retained");
        Assert.assertContains(parts.postDataSql(), "CREATE INDEX idx_child",
                "index section retained");
    }
}
