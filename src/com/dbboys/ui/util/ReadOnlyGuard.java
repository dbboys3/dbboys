package com.dbboys.ui.util;

import com.dbboys.infra.i18n.I18n;
import com.dbboys.ui.dialog.AlertUtil;
import com.dbboys.model.Connect;
import javafx.application.Platform;

import java.util.Locale;
import java.util.regex.Pattern;

public final class ReadOnlyGuard {
    private static final Pattern WITH_MUTATION_PATTERN = Pattern.compile(
            "(?is)\\b(INSERT|UPDATE|DELETE|MERGE|CREATE|ALTER|DROP|TRUNCATE|CALL|EXEC|EXECUTE)\\b"
    );
    private static final Pattern FORBIDDEN_READ_PATTERN = Pattern.compile(
            "(?is)\\b(FOR\\s+NO\\s+KEY\\s+UPDATE|FOR\\s+UPDATE|FOR\\s+SHARE|LOCK\\s+IN\\s+SHARE\\s+MODE"
                    + "|INTO\\s+OUTFILE|INTO\\s+DUMPFILE)\\b"
    );

    private ReadOnlyGuard() {
    }

    public static boolean isReadOnly(Connect connect) {
        return connect != null && Boolean.TRUE.equals(connect.getReadonly());
    }

    public static boolean canExecuteSql(Connect connect, String sql) {
        return !isReadOnly(connect) || isReadOnlySql(sql);
    }

    public static boolean isReadOnlySql(String sql) {
        if (sql == null) {
            return false;
        }
        String leadingStripped = stripLeadingTrivia(sql);
        if (leadingStripped.isEmpty()) {
            return true;
        }
        String withoutLiterals = stripCommentsAndLiterals(leadingStripped);
        if (FORBIDDEN_READ_PATTERN.matcher(withoutLiterals).find()) {
            return false;
        }
        String keyword = firstKeyword(leadingStripped);
        switch (keyword) {
            case "SELECT":
                return true;
            case "WITH":
                return !WITH_MUTATION_PATTERN.matcher(withoutLiterals).find();
            case "SHOW":
            case "DESC":
            case "DESCRIBE":
            case "VALUES":
                return true;
            case "EXPLAIN":
                return isReadOnlyExplain(leadingStripped.substring(keyword.length()));
            default:
                return false;
        }
    }

    private static boolean isReadOnlyExplain(String afterKeyword) {
        String rest = stripLeadingTrivia(afterKeyword);
        while (!rest.isEmpty()) {
            if (rest.charAt(0) == '(') {
                int close = findMatchingParen(rest);
                if (close < 0) {
                    return false;
                }
                rest = stripLeadingTrivia(rest.substring(close + 1));
                continue;
            }
            String word = firstKeyword(rest).toUpperCase(Locale.ROOT);
            if ("ANALYZE".equals(word) || "VERBOSE".equals(word)) {
                rest = stripLeadingTrivia(rest.substring(word.length()));
                continue;
            }
            break;
        }
        return isReadOnlySql(rest);
    }

    private static int findMatchingParen(String text) {
        int depth = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    /** 去掉注释内容，单引号字符串替换为 ''、双引号/反引号标识符替换为 q，避免字符串字面量触发或掩盖关键词。 */
    private static String stripCommentsAndLiterals(String sql) {
        StringBuilder out = new StringBuilder(sql.length());
        int i = 0;
        int n = sql.length();
        while (i < n) {
            char c = sql.charAt(i);
            if (c == '-' && i + 1 < n && sql.charAt(i + 1) == '-') {
                i += 2;
                while (i < n && sql.charAt(i) != '\n') {
                    i++;
                }
                out.append(' ');
            } else if (c == '/' && i + 1 < n && sql.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < n && !(sql.charAt(i) == '*' && sql.charAt(i + 1) == '/')) {
                    i++;
                }
                i = Math.min(n, i + 2);
                out.append(' ');
            } else if (c == '\'') {
                i++;
                while (i < n) {
                    if (sql.charAt(i) == '\'') {
                        if (i + 1 < n && sql.charAt(i + 1) == '\'') {
                            i += 2;
                            continue;
                        }
                        i++;
                        break;
                    }
                    i++;
                }
                out.append("''");
            } else if (c == '"' || c == '`') {
                i++;
                while (i < n) {
                    if (sql.charAt(i) == c) {
                        if (i + 1 < n && sql.charAt(i + 1) == c) {
                            i += 2;
                            continue;
                        }
                        i++;
                        break;
                    }
                    i++;
                }
                out.append('q');
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    public static String message() {
        return I18n.t("readonly.error.write_disabled", "当前连接为只读，禁止执行变更操作。");
    }

    public static boolean showBlockedAlertIfReadOnly(Connect connect) {
        if (!isReadOnly(connect)) {
            return false;
        }
        Platform.runLater(() -> AlertUtil.CustomAlert(I18n.t("common.error"), message()));
        return true;
    }

    private static String firstKeyword(String sql) {
        String text = stripLeadingTrivia(sql);
        if (text.isEmpty()) {
            return "";
        }
        int i = 0;
        while (i < text.length() && (Character.isLetter(text.charAt(i)) || text.charAt(i) == '_')) {
            i++;
        }
        return i == 0 ? "" : text.substring(0, i).toUpperCase(Locale.ROOT);
    }

    private static String stripLeadingTrivia(String sql) {
        if (sql == null) {
            return "";
        }
        int i = 0;
        while (i < sql.length()) {
            while (i < sql.length() && (Character.isWhitespace(sql.charAt(i)) || sql.charAt(i) == ';')) {
                i++;
            }
            if (i + 1 < sql.length() && sql.charAt(i) == '-' && sql.charAt(i + 1) == '-') {
                i += 2;
                while (i < sql.length() && sql.charAt(i) != '\n' && sql.charAt(i) != '\r') {
                    i++;
                }
                continue;
            }
            if (i + 1 < sql.length() && sql.charAt(i) == '/' && sql.charAt(i + 1) == '*') {
                int end = sql.indexOf("*/", i + 2);
                if (end < 0) {
                    return "";
                }
                i = end + 2;
                continue;
            }
            break;
        }
        return i >= sql.length() ? "" : sql.substring(i).trim();
    }
}
