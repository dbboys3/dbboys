package com.dbboys.service.ddl;

import com.dbboys.core.SqlParser;
import com.dbboys.infra.util.SqlParserUtil;
import com.dbboys.model.Sql;

import java.util.ArrayList;
import java.util.List;

/**
 * 通用 SQL 脚本文本分句与顺序执行：用目标方言 parser 状态机切分（含 PL/SQL 块、
 * 美元引用等），可执行语句逐条交给调用方执行，统一迁移、粘贴等入口的分句行为。
 */
public final class SqlScriptRunner {

    @FunctionalInterface
    public interface CancelCheck {
        void check() throws Exception;
    }

    @FunctionalInterface
    public interface StatementExecutor {
        void execute(String sql) throws Exception;
    }

    private SqlScriptRunner() {
    }

    public static void run(String scriptText, SqlParser parser, StatementExecutor executor) throws Exception {
        run(scriptText, parser, () -> { }, executor);
    }

    public static void run(String scriptText, SqlParser parser,
                           CancelCheck cancelCheck, StatementExecutor executor) throws Exception {
        Sql currentSql = new Sql();
        for (SqlParserUtil.Segment segment : SqlParserUtil.split(scriptText)) {
            String remainingChunk = segment.getText();
            while (remainingChunk != null && !remainingChunk.isBlank()) {
                cancelCheck.check();
                currentSql = parser.modifySql(currentSql, remainingChunk);
                if (!currentSql.getSqlEnd()) {
                    break;
                }
                String statement = currentSql.getSqlstr();
                if (SqlParserUtil.isExecutableStatement(statement)) {
                    executor.execute(statement.trim());
                }
                remainingChunk = currentSql.getSqlRemainder();
                currentSql = new Sql();
            }
        }
        if (SqlParserUtil.isExecutableStatement(currentSql.getSqlstr())) {
            cancelCheck.check();
            executor.execute(currentSql.getSqlstr().trim());
        }
    }

    /** 脚本中的可执行语句列表（按通用分号切分，去掉注释/空段）。 */
    public static List<String> executableStatements(String script) {
        List<String> statements = new ArrayList<>();
        if (script == null || script.isBlank()) {
            return statements;
        }
        for (SqlParserUtil.Segment segment : SqlParserUtil.split(script)) {
            String sql = segment.getText().trim();
            if (SqlParserUtil.isExecutableStatement(sql)) {
                statements.add(sql);
            }
        }
        return statements;
    }
}
