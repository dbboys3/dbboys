package com.dbboys.dialect.genericjdbc;

import com.dbboys.core.SqlErrorPosition;
import com.dbboys.core.SqlErrorPositionCapability;
import com.dbboys.core.SqlexeRepository;
import com.dbboys.dialect.common.ErrorPositionSupport;

import java.sql.Connection;
import java.sql.SQLException;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


public final class GeneralJdbcSqlexeRepository implements SqlexeRepository, SqlErrorPositionCapability {
    private static final Logger log = LogManager.getLogger(GeneralJdbcSqlexeRepository.class);

    @Override
    public SqlErrorPosition locateErrorPosition(Connection conn, SQLException error, String sentSql, String errorMessage) {
        return ErrorPositionSupport.locateGeneralJdbc(conn, error, sentSql, errorMessage);
    }


    @Override
    public void setDatabase(Connection conn, String databaseName) throws SQLException {
        if (conn == null || databaseName == null || databaseName.isBlank()) {
            return;
        }
        try {
            conn.setCatalog(databaseName);
            return;
        } catch (SQLException ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            // fall through
        }
        try {
            conn.setSchema(databaseName);
        } catch (Throwable ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            // best effort only
        }
    }
}
