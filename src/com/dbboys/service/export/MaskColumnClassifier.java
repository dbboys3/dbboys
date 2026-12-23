package com.dbboys.service.export;

import java.sql.ResultSetMetaData;
import java.sql.Types;
import java.util.Locale;

/** 统一的脱敏列类别分类器：JDBC ResultSetMetaData 与库元数据类型名共用一套归类规则。 */
public final class MaskColumnClassifier {
    private MaskColumnClassifier() {
    }

    public static MaskColumnCategory fromMetaData(ResultSetMetaData meta, int columnIndex) {
        if (meta == null) {
            return MaskColumnCategory.OTHER;
        }
        if (DataMasker.isLargeObjectColumn(meta, columnIndex)) {
            return MaskColumnCategory.LOB;
        }
        try {
            MaskColumnCategory byJdbc = fromJdbcType(meta.getColumnType(columnIndex));
            if (byJdbc != null) {
                return byJdbc;
            }
        } catch (Exception ignored) {
        }
        try {
            return fromTypeName(meta.getColumnTypeName(columnIndex));
        } catch (Exception ignored) {
            return MaskColumnCategory.OTHER;
        }
    }

    /** 返回明确的 JDBC 大类映射；OTHER/NULL 返回 null 交由类型名兜底。 */
    public static MaskColumnCategory fromJdbcType(int jdbcType) {
        if (jdbcType == Types.CHAR || jdbcType == Types.VARCHAR || jdbcType == Types.LONGVARCHAR
                || jdbcType == Types.NCHAR || jdbcType == Types.NVARCHAR || jdbcType == Types.LONGNVARCHAR) {
            return MaskColumnCategory.STRING;
        }
        switch (jdbcType) {
            case Types.TINYINT, Types.SMALLINT, Types.INTEGER, Types.BIGINT, Types.FLOAT, Types.REAL,
                 Types.DOUBLE, Types.NUMERIC, Types.DECIMAL, Types.BIT:
                return MaskColumnCategory.NUMERIC;
            case Types.DATE, Types.TIME, Types.TIMESTAMP,
                 Types.TIME_WITH_TIMEZONE, Types.TIMESTAMP_WITH_TIMEZONE:
                return MaskColumnCategory.TEMPORAL;
            default:
                return null;
        }
    }

    public static MaskColumnCategory fromTypeName(String typeName) {
        if (typeName == null || typeName.isBlank()) {
            return MaskColumnCategory.OTHER;
        }
        if (LobTypeSupport.isLargeObject(typeName)) {
            return MaskColumnCategory.LOB;
        }
        if (DataMasker.isStringTypeName(typeName)) {
            return MaskColumnCategory.STRING;
        }
        String normalized = typeName.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        int parenthesis = normalized.indexOf('(');
        String base = parenthesis >= 0 ? normalized.substring(0, parenthesis).trim() : normalized;
        if (DataMasker.isNumericTypeName(base)) {
            return MaskColumnCategory.NUMERIC;
        }
        if (base.equals("date") || base.equals("time") || base.equals("timestamp")
                || base.startsWith("time ") || base.startsWith("timestamp ")
                || base.equals("datetime") || base.startsWith("datetime ")
                || base.equals("interval") || base.startsWith("interval ")) {
            return MaskColumnCategory.TEMPORAL;
        }
        return MaskColumnCategory.OTHER;
    }
}
