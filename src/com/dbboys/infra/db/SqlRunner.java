package com.dbboys.infra.db;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.util.ArrayList;
import java.util.List;

public class SqlRunner {
    private static final Logger log = LogManager.getLogger(SqlRunner.class);
    private static final int SQL_DETAIL_MAX_CHARS = 2000;

    private final Connection conn;
    private final int timeoutSeconds;

    public SqlRunner(Connection conn, int timeoutSeconds) {
        this.conn = conn;
        this.timeoutSeconds = timeoutSeconds;
    }

    public <T> List<T> query(String sql, List<Object> params, RowMapper<T> mapper) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            MetadataLoadTimeout metadataTimeout = MetadataLoadTimeout.current();
            if (metadataTimeout != null) {
                metadataTimeout.track(ps, sql);
            }
            ps.setQueryTimeout(effectiveTimeoutSeconds(timeoutSeconds));
            bind(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                List<T> list = new ArrayList<>();
                while (rs.next()) {
                    list.add(mapper.map(rs));
                }
                return list;
            }
        } catch (SQLException e) {
            throw executionFailure(sql, params, e);
        }
    }

    public <T> T queryOne(String sql, List<Object> params, RowMapper<T> mapper) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            MetadataLoadTimeout metadataTimeout = MetadataLoadTimeout.current();
            if (metadataTimeout != null) {
                metadataTimeout.track(ps, sql);
            }
            ps.setQueryTimeout(effectiveTimeoutSeconds(timeoutSeconds));
            bind(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return mapper.map(rs);
            }
        } catch (SQLException e) {
            throw executionFailure(sql, params, e);
        }
    }

    public int update(String sql, List<Object> params) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            MetadataLoadTimeout metadataTimeout = MetadataLoadTimeout.current();
            if (metadataTimeout != null) {
                metadataTimeout.track(ps, sql);
            }
            ps.setQueryTimeout(effectiveTimeoutSeconds(timeoutSeconds));
            bind(ps, params);
            return ps.executeUpdate();
        } catch (SQLException e) {
            throw executionFailure(sql, params, e);
        }
    }

    public boolean execute(String sql, List<Object> params) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            MetadataLoadTimeout metadataTimeout = MetadataLoadTimeout.current();
            if (metadataTimeout != null) {
                metadataTimeout.track(ps, sql);
            }
            ps.setQueryTimeout(effectiveTimeoutSeconds(timeoutSeconds));
            bind(ps, params);
            return ps.execute();
        } catch (SQLException e) {
            throw executionFailure(sql, params, e);
        }
    }

    private void bind(PreparedStatement ps, List<Object> params) throws SQLException {
        if (params == null || params.isEmpty()) {
            return;
        }
        for (int i = 0; i < params.size(); i++) {
            ps.setObject(i + 1, params.get(i));
        }
    }

    /** 失败（含 ORA-01013 超时取消）时在异常消息与日志中带上 SQL 和绑定参数，便于定位慢查询。 */
    private static SQLException executionFailure(String sql, List<Object> params, SQLException e) {
        String detail = "\nSQL: " + abbreviate(sql)
                + "\nparams: " + abbreviate(String.valueOf(params));
        log.error("SQL execution failed: {}{}", e.getMessage(), detail, e);
        String message = (e.getMessage() == null ? "SQL execution failed" : e.getMessage()) + detail;
        if (e instanceof SQLTimeoutException) {
            return new SQLTimeoutException(message, e.getSQLState(), e.getErrorCode(), e);
        }
        return new SQLException(message, e.getSQLState(), e.getErrorCode(), e);
    }

    static String abbreviate(String text) {
        if (text == null) {
            return "";
        }
        String normalized = text.replaceAll("\\s+", " ").trim();
        return normalized.length() <= SQL_DETAIL_MAX_CHARS
                ? normalized
                : normalized.substring(0, SQL_DETAIL_MAX_CHARS) + "...";
    }

    private static int effectiveTimeoutSeconds(int configuredSeconds) {
        if (MetadataLoadTimeout.current() == null) {
            return configuredSeconds;
        }
        return configuredSeconds <= 0
                ? MetadataLoadTimeout.TIMEOUT_SECONDS
                : Math.min(configuredSeconds, MetadataLoadTimeout.TIMEOUT_SECONDS);
    }

    @FunctionalInterface
    public interface RowMapper<T> {
        T map(ResultSet rs) throws SQLException;
    }
}
