package com.dbboys.core;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 只把外键约束从数据前脚本移到数据后脚本。
 *
 * <p>PRIMARY KEY、UNIQUE、CHECK、NOT NULL、DEFAULT 等其他约束和列属性保持不变。
 * SQLite 不支持给已有表追加外键，调用方应对 SQLite 保留内联外键。</p>
 */
public final class ForeignKeyDdlSplitter {

    private static final Pattern CREATE_TABLE = Pattern.compile(
            "(?is)\\bCREATE\\s+(?:(?:GLOBAL|LOCAL)\\s+)?"
                    + "(?:(?:TEMP|TEMPORARY|EXTERNAL|RAW)\\s+)*TABLE\\s+");
    private static final Pattern ALTER_TABLE = Pattern.compile("(?is)^\\s*ALTER\\s+TABLE\\b");
    private static final Pattern MOVABLE_ALTER = Pattern.compile(
            "(?is)\\bADD\\s+(?:CONSTRAINT\\s+(?:\"(?:[^\"]|\"\")*\"|`(?:[^`]|``)*`|"
                    + "\\[[^\\]]*\\]|\\S+)\\s+)?FOREIGN\\s+KEY\\b");
    private static final Pattern CONSTRAINT_PREFIX = Pattern.compile(
            "(?is)^CONSTRAINT\\s+(?:\"(?:[^\"]|\"\")*\"|`(?:[^`]|``)*`|"
                    + "\\[[^\\]]*\\]|\\S+)\\s+");

    private ForeignKeyDdlSplitter() {
    }

    public record Parts(String preDataSql, String postDataSql) {
        public Parts {
            preDataSql = preDataSql == null ? "" : preDataSql;
            postDataSql = postDataSql == null ? "" : postDataSql;
        }
    }

    /** SQLite 没有 ALTER ADD FOREIGN KEY 能力。 */
    public static boolean supportsSeparatedForeignKeys(String dbType) {
        return dbType == null || !"SQLITE".equalsIgnoreCase(dbType.trim());
    }

    public static Parts split(String ddl) {
        return split(ddl, "");
    }

    public static Parts split(String preDataSql, String postDataSql) {
        String pre = preDataSql == null ? "" : preDataSql;
        String post = postDataSql == null ? "" : postDataSql;
        if (pre.isBlank()) {
            return new Parts(pre, post);
        }

        List<String> deferred = new ArrayList<>();
        pre = extractTableForeignKeys(pre, deferred);
        pre = extractAlterForeignKeys(pre, deferred);
        if (deferred.isEmpty()) {
            return new Parts(pre, post);
        }

        // 外键块放在后置脚本已有内容之前，保证第二个 SQL 内顺序为 索引 → 外键 → 触发器
        // The repository may already have emitted a foreign-key section. Replace
        // it with the keys extracted from CREATE TABLE to avoid duplicate sections.
        post = removeSection(post, DdlRepository.SECTION_FOREIGN_KEY);
        StringBuilder mergedPost = new StringBuilder();
        mergedPost.append(DdlRepository.sectionStart(DdlRepository.SECTION_FOREIGN_KEY)).append('\n');
        for (String statement : deferred) {
            mergedPost.append(statement).append('\n');
        }
        mergedPost.append(DdlRepository.sectionEnd(DdlRepository.SECTION_FOREIGN_KEY));
        mergedPost.append(post);
        return new Parts(pre, mergedPost.toString());
    }

    private static String removeSection(String text, String section) {
        String startMarker = DdlRepository.sectionStart(section);
        String endMarker = DdlRepository.sectionEnd(section);
        StringBuilder result = new StringBuilder(text.length());
        int copied = 0;
        while (copied < text.length()) {
            int start = text.indexOf(startMarker, copied);
            if (start < 0) {
                break;
            }
            int end = text.indexOf(endMarker, start + startMarker.length());
            if (end < 0) {
                break;
            }
            result.append(text, copied, start);
            copied = end + endMarker.length();
        }
        result.append(text, copied, text.length());
        return result.toString();
    }

    private static String extractTableForeignKeys(String input, List<String> deferred) {
        // 在遮蔽注释/字符串后的副本上定位 CREATE TABLE，避免命中例程体注释或字符串
        // 里的 "Create Table ..."；位置与原文一一对应，提取仍用原文。
        Matcher matcher = CREATE_TABLE.matcher(maskCommentsAndStrings(input));
        StringBuilder result = new StringBuilder(input.length());
        int copied = 0;
        int searchFrom = 0;
        while (matcher.find(searchFrom)) {
            int nameStart = skipTableModifiers(input, matcher.end());
            int nameEnd = scanQualifiedIdentifier(input, nameStart);
            if (nameEnd <= nameStart) {
                searchFrom = matcher.end();
                continue;
            }
            int openParen = skipWhitespace(input, nameEnd);
            if (openParen >= input.length() || input.charAt(openParen) != '(') {
                searchFrom = matcher.end();
                continue;
            }
            int closeParen = findMatchingParen(input, openParen);
            if (closeParen < 0) {
                searchFrom = matcher.end();
                continue;
            }

            String tableName = input.substring(nameStart, nameEnd).trim();
            List<String> definitions = splitTopLevel(input.substring(openParen + 1, closeParen));
            List<String> kept = new ArrayList<>(definitions.size());
            for (String definition : definitions) {
                String trimmed = definition.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                if (isForeignKeyDefinition(trimmed)) {
                    deferred.add("ALTER TABLE " + tableName + " ADD " + trimmed + ";");
                } else {
                    kept.add(trimmed);
                }
            }

            result.append(input, copied, openParen + 1);
            if (!kept.isEmpty()) {
                result.append('\n').append("  ").append(String.join(",\n  ", kept)).append('\n');
            } else {
                result.append('\n');
            }
            result.append(input, closeParen, closeParen + 1);
            copied = closeParen + 1;
            searchFrom = copied;
        }
        result.append(input, copied, input.length());
        return result.toString();
    }

    private static String extractAlterForeignKeys(String input, List<String> deferred) {
        StringBuilder result = new StringBuilder(input.length());
        int copied = 0;
        int statementStart = 0;
        while (statementStart < input.length()) {
            int statementEnd = findStatementEnd(input, statementStart);
            int endWithDelimiter = statementEnd < 0 ? input.length() : statementEnd + 1;
            int tokenStart = skipTrivia(input, statementStart, endWithDelimiter);
            String statement = tokenStart < endWithDelimiter
                    ? input.substring(tokenStart, endWithDelimiter).trim()
                    : "";
            if (ALTER_TABLE.matcher(statement).find()
                    && MOVABLE_ALTER.matcher(maskCommentsAndStrings(statement)).find()) {
                result.append(input, copied, tokenStart);
                deferred.add(trimTerminator(statement) + ";");
                copied = endWithDelimiter;
            }
            if (statementEnd < 0) {
                break;
            }
            statementStart = statementEnd + 1;
        }
        result.append(input, copied, input.length());
        return result.toString();
    }

    private static boolean isForeignKeyDefinition(String definition) {
        String body = stripLeadingComments(definition);
        String afterConstraint = CONSTRAINT_PREFIX.matcher(body).replaceFirst("").trim();
        return afterConstraint.regionMatches(true, 0, "FOREIGN KEY", 0, 11);
    }

    private static List<String> splitTopLevel(String body) {
        List<String> parts = new ArrayList<>();
        int depth = 0;
        int segmentStart = 0;
        ScanState state = new ScanState();
        for (int i = 0; i < body.length(); i++) {
            char ch = body.charAt(i);
            if (state.consume(body, i)) {
                i = state.consumeEndIndex;
                continue;
            }
            if (ch == '(') {
                depth++;
            } else if (ch == ')') {
                depth = Math.max(0, depth - 1);
            } else if (ch == ',' && depth == 0) {
                parts.add(body.substring(segmentStart, i));
                segmentStart = i + 1;
            }
        }
        parts.add(body.substring(segmentStart));
        return parts;
    }

    private static int findMatchingParen(String text, int open) {
        int depth = 0;
        ScanState state = new ScanState();
        for (int i = open; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (state.consume(text, i)) {
                i = state.consumeEndIndex;
                continue;
            }
            if (ch == '(') {
                depth++;
            } else if (ch == ')') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static int findStatementEnd(String text, int from) {
        ScanState state = new ScanState();
        for (int i = from; i < text.length(); i++) {
            if (state.consume(text, i)) {
                i = state.consumeEndIndex;
                continue;
            }
            if (text.charAt(i) == ';') {
                return i;
            }
        }
        return -1;
    }

    private static int skipWhitespace(String text, int from) {
        int i = from;
        while (i < text.length() && Character.isWhitespace(text.charAt(i))) {
            i++;
        }
        return i;
    }

    private static int skipTableModifiers(String text, int from) {
        int i = skipWhitespace(text, from);
        if (matchesWordAt(text, i, "IF")) {
            int afterIf = skipWhitespace(text, i + 2);
            if (matchesWordAt(text, afterIf, "NOT")) {
                int afterNot = skipWhitespace(text, afterIf + 3);
                if (matchesWordAt(text, afterNot, "EXISTS")) {
                    i = skipWhitespace(text, afterNot + 6);
                }
            }
        }
        if (matchesWordAt(text, i, "ONLY")) {
            i = skipWhitespace(text, i + 4);
        }
        return i;
    }

    private static boolean matchesWordAt(String text, int index, String word) {
        if (index < 0 || index + word.length() > text.length()
                || !text.regionMatches(true, index, word, 0, word.length())) {
            return false;
        }
        int end = index + word.length();
        return (index == 0 || !Character.isLetterOrDigit(text.charAt(index - 1)))
                && (end == text.length() || !Character.isLetterOrDigit(text.charAt(end)));
    }

    private static int skipTrivia(String text, int from, int limit) {
        int i = from;
        while (i < limit) {
            while (i < limit && Character.isWhitespace(text.charAt(i))) {
                i++;
            }
            if (i + 1 < limit && text.charAt(i) == '-' && text.charAt(i + 1) == '-') {
                i += 2;
                while (i < limit && text.charAt(i) != '\n' && text.charAt(i) != '\r') {
                    i++;
                }
                continue;
            }
            if (i + 1 < limit && text.charAt(i) == '/' && text.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < limit && !(text.charAt(i) == '*' && text.charAt(i + 1) == '/')) {
                    i++;
                }
                i = Math.min(limit, i + 2);
                continue;
            }
            break;
        }
        return i;
    }

    private static String stripLeadingComments(String text) {
        return text.substring(skipTrivia(text, 0, text.length()));
    }

    private static int scanQualifiedIdentifier(String text, int from) {
        int i = from;
        while (i < text.length()) {
            char ch = text.charAt(i);
            if (ch == '"' || ch == '`') {
                char quote = ch;
                i++;
                while (i < text.length()) {
                    if (text.charAt(i) == quote) {
                        if (i + 1 < text.length() && text.charAt(i + 1) == quote) {
                            i += 2;
                            continue;
                        }
                        i++;
                        break;
                    }
                    i++;
                }
            } else if (ch == '[') {
                i++;
                while (i < text.length() && text.charAt(i) != ']') {
                    i++;
                }
                if (i < text.length()) {
                    i++;
                }
            } else {
                while (i < text.length()) {
                    char part = text.charAt(i);
                    if (Character.isWhitespace(part) || part == '(' || part == ';') {
                        break;
                    }
                    i++;
                }
            }
            if (i < text.length() && text.charAt(i) == '.') {
                i++;
                continue;
            }
            break;
        }
        return i;
    }

    private static String trimTerminator(String statement) {
        String trimmed = statement.trim();
        while (trimmed.endsWith(";")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1).stripTrailing();
        }
        return trimmed;
    }

    /** 注释与字符串/引用标识符内容替换为空格（保留换行），返回与原文等长的副本供关键字匹配。 */
    private static String maskCommentsAndStrings(String text) {
        char[] chars = text.toCharArray();
        ScanState state = new ScanState();
        int i = 0;
        while (i < chars.length) {
            if (state.consume(text, i)) {
                int end = Math.min(chars.length, state.consumeEndIndex + 1);
                char original = text.charAt(i);
                boolean quotedIdentifier = original == '"' || original == '`'
                        || original == '[';
                for (int j = i; j < end; j++) {
                    if (chars[j] != '\n' && chars[j] != '\r') {
                        // Keep an identifier as one visible token so a following
                        // "TABLE\s+" cannot consume its masked name.  Comments and
                        // string literals stay whitespace and cannot match keywords.
                        chars[j] = quotedIdentifier ? '_' : ' ';
                    }
                }
                i = end;
            } else {
                i++;
            }
        }
        return new String(chars);
    }

    private static final class ScanState {
        int consumeEndIndex;

        boolean consume(String text, int i) {
            char ch = text.charAt(i);
            if (ch == '\'') {
                consumeEndIndex = skipQuoted(text, i, '\'', true);
                return true;
            }
            if (ch == '"' || ch == '`') {
                consumeEndIndex = skipQuoted(text, i, ch, true);
                return true;
            }
            if (ch == '[') {
                int end = text.indexOf(']', i + 1);
                consumeEndIndex = end < 0 ? text.length() - 1 : end;
                return true;
            }
            if (ch == '-' && i + 1 < text.length() && text.charAt(i + 1) == '-') {
                int end = i + 2;
                while (end < text.length() && text.charAt(end) != '\n' && text.charAt(end) != '\r') {
                    end++;
                }
                consumeEndIndex = Math.max(i, end - 1);
                return true;
            }
            if (ch == '/' && i + 1 < text.length() && text.charAt(i + 1) == '*') {
                int end = text.indexOf("*/", i + 2);
                consumeEndIndex = end < 0 ? text.length() - 1 : end + 1;
                return true;
            }
            return false;
        }

        private static int skipQuoted(String text, int start, char quote, boolean doubledQuote) {
            int i = start + 1;
            while (i < text.length()) {
                if (text.charAt(i) == quote) {
                    if (doubledQuote && i + 1 < text.length() && text.charAt(i + 1) == quote) {
                        i += 2;
                        continue;
                    }
                    return i;
                }
                if (text.charAt(i) == '\\' && quote == '\'' && i + 1 < text.length()) {
                    i += 2;
                    continue;
                }
                i++;
            }
            return text.length() - 1;
        }
    }
}
