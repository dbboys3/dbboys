package com.dbboys.service.migration.type;

import com.dbboys.model.Connect;

/**
 * 迁移目标的显式类型语义快照，替代原先 targetDbType/targetMappingType 时而放兼容方言名、
 * 时而放物理产品名的混用参数。
 *
 * <ul>
 *   <li>{@code physicalProduct}：物理产品 dbtype（如 GBASE 8C、KINGBASE、DAMENG），未显式给出时为 null；用于驱动绑定、序列底层容量等物理限制；</li>
 *   <li>{@code mappingType}：类型映射基准字面量（如 ORACLE、MYSQL、KINGBASE、DAMENG），由目标 SQLMODE/兼容模式解析；</li>
 *   <li>{@code ddlDialect}：生成 DDL 的目标方言标识（迁移里通常与 mappingType 一致，回退到物理产品名）；</li>
 *   <li>{@code modeId}：规范化兼容模式标识（{@link CompatibilityModes} 常量，如 oracle/mysql/pg/mssql/dm），
 *       显式描述目标实际兼容模式，与物理产品解耦（如 GBase 8C 的 A/B/PG 模式、金仓 oracle/mysql/pg 模式）。</li>
 * </ul>
 *
 * 注意不能用 {@link TypeFamily#of(String)} 替代 mappingType 判断：TypeFamily.of("KINGBASE") 恒为 POSTGRESQL，
 * 与金仓实例处于 Oracle 模式时 mappingType 可能为 KINGBASE 的事实不同。
 */
public final class TargetSemantics {
    private final String physicalProduct;
    private final String mappingType;
    private final String ddlDialect;
    private final String modeId;

    private TargetSemantics(String physicalProduct, String mappingType, String ddlDialect, String modeId) {
        String pp = trimToNull(physicalProduct);
        String mt = trimToNull(mappingType);
        String dd = trimToNull(ddlDialect);
        this.physicalProduct = pp;
        this.mappingType = mt != null ? mt : (pp != null ? pp : (dd != null ? dd : ""));
        this.ddlDialect = dd != null ? dd : this.mappingType;
        String mid = trimToNull(modeId);
        this.modeId = mid != null ? mid : CompatibilityModes.inferModeId(this.mappingType, pp);
    }

    public static TargetSemantics of(String physicalProduct, String mappingType) {
        return new TargetSemantics(physicalProduct, mappingType, null, null);
    }

    public static TargetSemantics of(String physicalProduct, String mappingType, String ddlDialect) {
        return new TargetSemantics(physicalProduct, mappingType, ddlDialect, null);
    }

    public static TargetSemantics of(String physicalProduct, String mappingType, String ddlDialect, String modeId) {
        return new TargetSemantics(physicalProduct, mappingType, ddlDialect, modeId);
    }

    public static TargetSemantics from(Connect target, String targetMappingType) {
        return from(target, targetMappingType, null);
    }

    public static TargetSemantics from(Connect target, String targetMappingType, String modeId) {
        String product = target == null ? null : target.getDbtype();
        String ddl = targetMappingType == null || targetMappingType.isBlank() ? product : targetMappingType;
        return new TargetSemantics(product, targetMappingType, ddl, modeId);
    }

    /** 显式给出的物理产品名；未显式给出时返回 null（与旧 targetProductDbType 参数一致）。 */
    public String physicalProduct() {
        return physicalProduct;
    }

    /** 非空物理产品名：未显式给出时回退到 mappingType。 */
    public String effectivePhysicalProduct() {
        return physicalProduct != null ? physicalProduct : mappingType;
    }

    public String mappingType() {
        return mappingType;
    }

    public String ddlDialect() {
        return ddlDialect;
    }

    public String modeId() {
        return modeId;
    }

    public boolean isModeId(String expectedModeId) {
        return modeId != null && expectedModeId != null
                && modeId.equalsIgnoreCase(expectedModeId.trim());
    }

    /** 物理产品严格匹配，仅在确认产品身份（绑定、物理容量等）时使用。 */
    public boolean isPhysicalProduct(String product) {
        return physicalProduct != null && product != null
                && product.trim().equalsIgnoreCase(physicalProduct);
    }

    /** 类型映射基准字面量匹配。 */
    public boolean isMappingType(String type) {
        return type != null && type.trim().equalsIgnoreCase(mappingType);
    }

    public boolean isDdlDialect(String dialect) {
        return dialect != null && dialect.trim().equalsIgnoreCase(ddlDialect);
    }

    /**
     * 兼容历史调用：部分调用方把产品名放在 mappingType 槽位（如达梦/金仓未映射 sqlmode 时），
     * 部分调用方把 mappingType 设为 ORACLE 而产品放在 physicalProduct。仅在语义确为“目标库产品”时使用。
     */
    public boolean isProductTarget(String product) {
        return isPhysicalProduct(product) || isMappingType(product);
    }

    public TypeFamily mappingFamily() {
        return TypeFamily.of(mappingType);
    }

    public TypeFamily physicalFamily() {
        return TypeFamily.of(effectivePhysicalProduct());
    }

    private static String trimToNull(String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    @Override
    public String toString() {
        return "TargetSemantics{physicalProduct=" + physicalProduct
                + ", mappingType=" + mappingType + ", ddlDialect=" + ddlDialect
                + ", modeId=" + modeId + "}";
    }
}
