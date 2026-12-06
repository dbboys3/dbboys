package com.dbboys.core;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.regex.Pattern;

public class ForeignKeyDeduplicationTest {

    @Test
    public void extractedForeignKeyReplacesExistingPostSection() {
        String pre = "CREATE TABLE child (id int PRIMARY KEY, parent_id int, "
                + "CONSTRAINT fk_child FOREIGN KEY (parent_id) REFERENCES parent(id));";
        String start = DdlRepository.sectionStart(DdlRepository.SECTION_FOREIGN_KEY);
        String end = DdlRepository.sectionEnd(DdlRepository.SECTION_FOREIGN_KEY);
        String post = start + "\n"
                + "ALTER TABLE child ADD FOREIGN KEY (parent_id) REFERENCES parent(id);\n"
                + end
                + DdlRepository.sectionStart(DdlRepository.SECTION_INDEX)
                + "\nCREATE INDEX idx_child ON child(parent_id);\n"
                + DdlRepository.sectionEnd(DdlRepository.SECTION_INDEX);

        ForeignKeyDdlSplitter.Parts parts = ForeignKeyDdlSplitter.split(pre, post);

        int markerCount = parts.postDataSql().split(Pattern.quote(start), -1).length - 1;
        Assert.assertEquals(1, markerCount, "only one foreign-key section");
        Assert.assertContains(parts.postDataSql(), "ALTER TABLE child ADD CONSTRAINT fk_child",
                "extracted foreign key retained");
        Assert.assertContains(parts.postDataSql(), "CREATE INDEX idx_child",
                "index section retained");
    }
}
