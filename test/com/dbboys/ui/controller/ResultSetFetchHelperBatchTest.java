package com.dbboys.ui.controller;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;
import javafx.collections.ObservableList;
import javafx.concurrent.Task;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class ResultSetFetchHelperBatchTest {

    @Test
    public void batchedFetchSplitsIntoThousandRowChunksWithStableSnapshots() throws Exception {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite::memory:");
             Statement st = conn.createStatement()) {
            st.execute("create table t_fetch_b (id integer, txt varchar(20))");
            try (PreparedStatement ps = conn.prepareStatement("insert into t_fetch_b values (?, ?)")) {
                for (int i = 0; i < 2500; i++) {
                    ps.setInt(1, i);
                    ps.setString(2, "row-" + i);
                    ps.addBatch();
                }
                ps.executeBatch();
            }

            List<Integer> chunkSizes = new ArrayList<>();
            List<Integer> totals = new ArrayList<>();
            List<List<ObservableList<String>>> capturedBatches = new ArrayList<>();
            try (ResultSet rs = st.executeQuery("select id, txt from t_fetch_b order by id")) {
                int total = ResultSetFetchHelper.fetchRowsBatched(rs, 10000, null, 2,
                        (rows, binaryCells, totalSoFar) -> {
                            chunkSizes.add(rows.size());
                            totals.add(totalSoFar);
                            capturedBatches.add(rows);
                        });
                Assert.assertEquals(2500, total, "total fetched rows = 2500");
            }

            Assert.assertEquals(List.of(1000, 1000, 500), chunkSizes, "2500 rows emitted as 1000+1000+500");
            Assert.assertEquals(List.of(1000, 2000, 2500), totals, "running totals are monotonic");
            Assert.assertEquals(1000, capturedBatches.get(0).size(),
                    "earlier batch list not mutated when internal chunk buffer cleared");
            Assert.assertNull(capturedBatches.get(0).get(0).get(0), "column 0 of row is placeholder slot");
            Assert.assertEquals("0", capturedBatches.get(0).get(0).get(1), "first row id text");
            Assert.assertEquals("2499", capturedBatches.get(2).get(499).get(1), "last row id text");
        }
    }

    @Test
    public void batchedFetchHonorsPerpageLimitAndTaskCancel() throws Exception {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite::memory:");
             Statement st = conn.createStatement()) {
            st.execute("create table t_fetch_c (id integer)");
            try (PreparedStatement ps = conn.prepareStatement("insert into t_fetch_c values (?)")) {
                for (int i = 0; i < 2500; i++) {
                    ps.setInt(1, i);
                    ps.addBatch();
                }
                ps.executeBatch();
            }

            List<Integer> sizes = new ArrayList<>();
            try (ResultSet rs = st.executeQuery("select id from t_fetch_c order by id")) {
                int total = ResultSetFetchHelper.fetchRowsBatched(rs, 1200, null, 1,
                        (rows, binaryCells, totalSoFar) -> sizes.add(rows.size()));
                Assert.assertEquals(1200, total, "perpage limit stops at 1200 rows");
                Assert.assertEquals(List.of(1000, 200), sizes, "1200 rows emitted as 1000+200");
            }

            Task<Void> cancelled = new Task<>() {
                @Override
                protected Void call() {
                    return null;
                }

                @Override
                public boolean isCancelled() {
                    return true;
                }
            };
            try (ResultSet rs = st.executeQuery("select id from t_fetch_c")) {
                int total = ResultSetFetchHelper.fetchRowsBatched(rs, 1000, cancelled, 1,
                        (rows, binaryCells, totalSoFar) -> {
                            throw new AssertionError("cancelled task should emit no batches");
                        });
                Assert.assertEquals(0, total, "already-cancelled task reads zero rows");
            }
        }
    }

    @Test
    public void longVarcharStringsAreKeptInFullWithoutTruncation() throws Exception {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite::memory:");
             Statement st = conn.createStatement()) {
            st.execute("create table t_longtxt (wide VARCHAR(4000), narrow VARCHAR(64))");
            String longVal = "x".repeat(3000);
            try (PreparedStatement ps = conn.prepareStatement("insert into t_longtxt values (?, ?)")) {
                ps.setString(1, longVal);
                ps.setString(2, "short");
                ps.executeUpdate();
            }
            try (ResultSet rs = st.executeQuery("select wide, narrow from t_longtxt")) {
                List<ObservableList<String>> rows = new ArrayList<>();
                ResultSetFetchHelper.fetchRowsBatched(rs, 10, null, 2,
                        (batch, binary, total) -> rows.addAll(batch));
                Assert.assertEquals(1, rows.size(), "one row read");
                ObservableList<String> row = rows.get(0);
                Assert.assertTrue(row instanceof ResultSetRow, "row uses String[] ResultSetRow model");
                Assert.assertEquals(longVal, row.get(1), "VARCHAR value kept in full, not preview-truncated");
                Assert.assertEquals("short", row.get(2), "short value kept in full");
            }
        }
    }

    @Test
    public void fetchSizeAndBatchConstantsAreReasonable() {
        Assert.assertEquals(1000, ResultSetFetchHelper.FETCH_SIZE, "jdbc fetchSize tuned to 1000");
        Assert.assertTrue(ResultSetFetchHelper.UI_BATCH_ROWS >= 500,
                "ui batch size large enough to avoid per-200 ui churn");
    }
}
