package com.dbboys.service.migration;

import com.dbboys.model.MetadataObjectRef;
import com.dbboys.model.MigrationObjectRef;
import com.dbboys.model.MigrationRunItem;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 迁移对象收集与执行阶段排序的共享逻辑：TYPE → TABLE → 其他非视图对象 → VIEW。
 * 预览明细、任务提交和迁移执行统一使用同一顺序与对象引用构造规则。
 */
public final class MigrationObjectPlanner {

    private MigrationObjectPlanner() {
    }

    public static int phaseRank(MigrationObjectRef.Kind kind) {
        if (kind == MigrationObjectRef.Kind.TYPE) return 0;
        if (kind == MigrationObjectRef.Kind.TABLE) return 1;
        if (kind == MigrationObjectRef.Kind.VIEW) return 3;
        return 2;
    }

    public static List<MigrationObjectRef> orderRefsByPhase(List<MigrationObjectRef> objects) {
        List<MigrationObjectRef> copy = new ArrayList<>(objects);
        copy.sort(Comparator.comparingInt(ref ->
                phaseRank(ref == null ? null : ref.kind())));
        return copy;
    }

    public static void orderRunItemsByPhase(List<MigrationRunItem> items) {
        if (items == null || items.size() < 2) {
            return;
        }
        items.sort(Comparator.comparingInt(item ->
                phaseRank(item == null ? null : item.getKind())));
    }



    /** 索引/外键/触发器等对象引用转为带宿主表名的迁移对象引用。 */
    public static void addReferences(List<MigrationObjectRef> out,
                                     List<MetadataObjectRef> references,
                                     String catalog, String schema,
                                     MigrationObjectRef.Kind kind) {
        if (references == null) {
            return;
        }
        for (MetadataObjectRef reference : references) {
            if (reference != null && reference.name() != null && !reference.name().isBlank()) {
                out.add(new MigrationObjectRef(
                        catalog, schema, kind, reference.name(), null,
                        reference.parent() == null ? "" : reference.parent()));
            }
        }
    }
}
