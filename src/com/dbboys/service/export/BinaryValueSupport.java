package com.dbboys.service.export;

import com.dbboys.service.JdbcRawValueSupport;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Base64;
import java.util.Locale;

/** Shared formatting for bounded binary columns such as RAW, BINARY and VARBINARY. */
public final class BinaryValueSupport {
    public static final String BASE64_PREFIX = "base64:";

    private BinaryValueSupport() {
    }

    public static boolean isScalarBinaryType(String typeName) {
        if (typeName == null || typeName.isBlank() || LobTypeSupport.isLargeObject(typeName)) {
            return false;
        }
        String normalized = typeName.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        if (normalized.endsWith(" for bit data")) {
            return true;
        }
        int parameterStart = normalized.indexOf('(');
        String base = parameterStart >= 0
                ? normalized.substring(0, parameterStart).trim() : normalized;
        return switch (base) {
            case "raw", "binary", "varbinary", "binary varying" -> true;
            default -> false;
        };
    }

    public static boolean isBinaryTransferType(String typeName) {
        return LobTypeSupport.kindOf(typeName) == LobTypeSupport.Kind.BINARY
                || isScalarBinaryType(typeName);
    }

    public static String toHex(byte[] bytes) {
        return JdbcRawValueSupport.toHex(bytes);
    }

    public static String toBase64Prefixed(byte[] bytes) {
        return bytes == null ? null : BASE64_PREFIX + Base64.getEncoder().encodeToString(bytes);
    }

    /**
     * GBase 8s/Informix JDBC exposes bounded binary values as hex text through getString(),
     * while getBytes() may return the ASCII bytes of that hex text. Decode that representation
     * before callers re-encode it; other drivers return the underlying bytes directly.
     */
    public static byte[] readBinaryBytes(ResultSet rs,
                                         int columnIndex,
                                         String columnType,
                                         String dbType) throws SQLException {
        String effectiveDbType = dbType == null || dbType.isBlank()
                ? detectDbType(rs) : dbType;
        if (isScalarBinaryType(columnType) && isGbaseHexTextDialect(effectiveDbType)) {
            String text = rs.getString(columnIndex);
            if (text == null && rs.wasNull()) {
                return null;
            }
            byte[] decoded = decodeHexText(text);
            if (decoded != null) {
                return decoded;
            }
        }
        return rs.getBytes(columnIndex);
    }

    private static boolean isGbaseHexTextDialect(String dbType) {
        if (dbType == null || dbType.isBlank()) {
            return false;
        }
        String normalized = dbType.trim().toUpperCase(Locale.ROOT);
        return normalized.equals("GBASE 8S") || normalized.equals("INFORMIX");
    }

    private static byte[] decodeHexText(String text) {
        if (text == null) {
            return null;
        }
        String hex = text.trim().replaceAll("\\s+", "");
        if (hex.startsWith("0x") || hex.startsWith("0X")) {
            hex = hex.substring(2);
        }
        if (hex.isEmpty() || (hex.length() & 1) != 0) {
            return null;
        }
        byte[] result = new byte[hex.length() / 2];
        for (int i = 0; i < result.length; i++) {
            int high = Character.digit(hex.charAt(i * 2), 16);
            int low = Character.digit(hex.charAt(i * 2 + 1), 16);
            if (high < 0 || low < 0) {
                return null;
            }
            result[i] = (byte) ((high << 4) | low);
        }
        return result;
    }

    public static String sqlHexLiteral(byte[] bytes, String dbType) {
        if (bytes == null) {
            return "NULL";
        }
        String hex = toHex(bytes);
        String product = dbType == null ? "" : dbType.trim().toUpperCase(Locale.ROOT);
        return switch (product) {
            case "MYSQL", "MARIADB" -> "X'" + hex + "'";
            case "SQLSERVER", "DAMENG" -> "0x" + hex;
            case "ORACLE" -> "HEXTORAW('" + hex + "')";
            case "GBASE 8S", "INFORMIX" -> "'" + hex + "'";
            case "POSTGRESQL", "KINGBASE", "OPENGAUSS", "GBASE 8C" ->
                    "decode('" + hex + "','hex')";
            default -> "X'" + hex + "'";
        };
    }

    /** Best-effort source dialect detection for write paths that only receive a live JDBC connection. */
    public static String detectDbType(Connection connection) {
        if (connection == null) {
            return "";
        }
        try {
            DatabaseMetaData metadata = connection.getMetaData();
            String product = metadata == null ? "" : metadata.getDatabaseProductName();
            String normalized = product == null ? "" : product.trim().toLowerCase(Locale.ROOT);
            if (normalized.contains("mariadb")) return "MARIADB";
            if (normalized.contains("mysql")) return "MYSQL";
            if (normalized.contains("sql server")) return "SQLSERVER";
            if (normalized.contains("oracle")) return "ORACLE";
            if (normalized.contains("postgres")) return "POSTGRESQL";
            if (normalized.contains("kingbase")) return "KINGBASE";
            if (normalized.contains("opengauss")) return "OPENGAUSS";
            if (normalized.contains("db2")) return "DB2";
            if (normalized.contains("sqlite")) return "SQLITE";
            if (normalized.contains("informix")) return "INFORMIX";
            if (normalized.contains("gbase")) {
                return normalized.contains("8c") ? "GBASE 8C" : "GBASE 8S";
            }
            if (normalized.contains("dm dbms") || normalized.contains("dameng")) return "DAMENG";
        } catch (Exception ignored) {
            // Metadata-less proxy connections fall back to the source Connect dbtype when available.
        }
        return "";
    }

    public static String detectDbType(ResultSet resultSet) {
        if (resultSet == null) {
            return "";
        }
        try {
            Statement statement = resultSet.getStatement();
            return statement == null ? "" : detectDbType(statement.getConnection());
        } catch (Exception ignored) {
            return "";
        }
    }
}
