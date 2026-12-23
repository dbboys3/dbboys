package com.dbboys.infra.db;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;

/**
 * Shared SQLite connection for local persistence (dbboys.dat).
 */
public final class LocalDbConnection {
    private static final String DB_PATH = "jdbc:sqlite:data/dbboys.dat";
    private static volatile Connection conn;

    static {
        try {
            Class.forName("org.sqlite.JDBC");
            conn = DriverManager.getConnection(DB_PATH);
        } catch (Exception e) {
            throw new RuntimeException("Failed to initialize local SQLite connection", e);
        }
    }

    private LocalDbConnection() {}

    public static Connection get() {
        return conn;
    }

    public static synchronized void closeAndDeleteDatabaseFile() throws IOException {
        closeCurrentQuietly();
        Path dbFile = Path.of(DB_PATH.substring("jdbc:sqlite:".length()));
        Files.deleteIfExists(dbFile);
        for (String suffix : List.of("-wal", "-shm", "-journal")) {
            try {
                Files.deleteIfExists(Path.of(dbFile + suffix));
            } catch (IOException ignored) {
            }
        }
    }

    private static void closeCurrentQuietly() {
        Connection current = conn;
        conn = null;
        if (current != null) {
            try {
                current.close();
            } catch (SQLException ignored) {
            }
        }
    }
}
