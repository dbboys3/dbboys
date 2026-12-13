package com.dbboys.service.migration;

import com.dbboys.model.MigrationObjectRef;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.List;
import java.util.Map;

/**
 * A table and all of its target-side follow-up objects must use one writer lane.
 */
public class TableMigrationRoutingTest {

    @Test
    public void tableDataLaneIsStable() {
        Assert.assertEquals(0, TableMigrationService.writerLaneForTable(0, 2), "table zero");
        Assert.assertEquals(1, TableMigrationService.writerLaneForTable(1, 2), "table one");
        Assert.assertEquals(1, TableMigrationService.writerLaneForTable(4, 3), "wrapped lane");
    }

    @Test
    public void indexesConstraintsAndTriggersUseTheirHostTableLane() {
        List<MigrationObjectRef> tables = List.of(
                new MigrationObjectRef("SRC", "APP", MigrationObjectRef.Kind.TABLE, "T1"),
                new MigrationObjectRef("SRC", "APP", MigrationObjectRef.Kind.TABLE, "T2")
        );
        Map<String, Integer> tableLanes = TableMigrationService.buildTableLanes(tables, 2);

        MigrationObjectRef index = new MigrationObjectRef(
                "SRC", "APP", MigrationObjectRef.Kind.INDEX, "IDX_T2", null, "T2");
        MigrationObjectRef foreignKey = new MigrationObjectRef(
                "SRC", "APP", MigrationObjectRef.Kind.FOREIGN_KEY, "FK_T2", null, "\"APP\".\"T2\"");
        MigrationObjectRef trigger = new MigrationObjectRef(
                "SRC", "APP", MigrationObjectRef.Kind.TRIGGER, "TRG_T2", null, "APP.T2");
        MigrationObjectRef schemaFallback = new MigrationObjectRef(
                "SRC", "OTHER", MigrationObjectRef.Kind.FOREIGN_KEY, "FK_T2_OTHER", null, "T2");

        Assert.assertEquals(1, TableMigrationService.dependencyLane(index, tableLanes, 2),
                "index lane");
        Assert.assertEquals(1, TableMigrationService.dependencyLane(foreignKey, tableLanes, 2),
                "foreign key lane");
        Assert.assertEquals(1, TableMigrationService.dependencyLane(trigger, tableLanes, 2),
                "trigger lane");
        Assert.assertEquals(1, TableMigrationService.dependencyLane(schemaFallback, tableLanes, 2),
                "unique bare table fallback lane");
    }

    @Test
    public void sameTableNameInDifferentSchemasKeepsExactLane() {
        List<MigrationObjectRef> tables = List.of(
                new MigrationObjectRef("SRC", "A", MigrationObjectRef.Kind.TABLE, "T"),
                new MigrationObjectRef("SRC", "B", MigrationObjectRef.Kind.TABLE, "T")
        );
        Map<String, Integer> tableLanes = TableMigrationService.buildTableLanes(tables, 2);

        MigrationObjectRef indexA = new MigrationObjectRef(
                "SRC", "A", MigrationObjectRef.Kind.INDEX, "IDX_A", null, "A.T");
        MigrationObjectRef indexB = new MigrationObjectRef(
                "SRC", "B", MigrationObjectRef.Kind.INDEX, "IDX_B", null, "B.T");

        Assert.assertEquals(0, TableMigrationService.dependencyLane(indexA, tableLanes, 2),
                "schema A table lane");
        Assert.assertEquals(1, TableMigrationService.dependencyLane(indexB, tableLanes, 2),
                "schema B table lane");
    }

    @Test
    public void duplicateTableEntriesStayOnTheSameLane() {
        List<MigrationObjectRef> tables = List.of(
                new MigrationObjectRef("SRC", "APP", MigrationObjectRef.Kind.TABLE, "T"),
                new MigrationObjectRef("SRC", "APP", MigrationObjectRef.Kind.TABLE, "T")
        );
        Map<String, Integer> tableLanes = TableMigrationService.buildTableLanes(tables, 2);

        List<List<Integer>> partitions = TableMigrationService.partitionTableIndexes(
                tables, 2, tableLanes);

        Assert.assertListEquals(List.of(0, 1), partitions.get(0), "duplicate table entries");
        Assert.assertTrue(partitions.get(1).isEmpty(), "second lane has no duplicate work");
    }

    @Test
    public void readerCountIsCappedByWorkUnits() {
        // 读线程按游标独占整表、无法互助，因此按表+后置对象工作量封顶；
        // migrateData 参数已不影响：DDL-only 迁移同样需要读线程生成表/后置对象的 DDL 计划
        Assert.assertEquals(8,
                TableMigrationService.readerCountFor(100, false, 8),
                "readers capped by configured count when work is plentiful");
        Assert.assertEquals(3,
                TableMigrationService.readerCountFor(3, true, 8),
                "readers capped by table count when fewer than configured");
        Assert.assertEquals(0,
                TableMigrationService.readerCountFor(0, true, 8),
                "no tables means no readers");
    }

    @Test
    public void writerCountFollowsConfiguredValue() {
        // 写线程以用户配置为准：多余的 writer 作为辅助 lane 协助写同一张大表的批次
        Assert.assertEquals(8,
                TableMigrationService.writerCountFor(2, true, 0, 8),
                "writers honor configured count even with fewer tables");
        Assert.assertEquals(1,
                TableMigrationService.writerCountFor(5, true, 2, 1),
                "at least one writer when work exists");
        Assert.assertEquals(0,
                TableMigrationService.writerCountFor(0, true, 0, 8),
                "no work units means no writers");
    }

}
