import com.dbboys.app.AppContext;
import com.dbboys.core.ConnectionServiceImpl;
import com.dbboys.infra.db.LobValueReader;
import com.dbboys.model.Connect;
import com.dbboys.ui.controller.ResultSetFetchHelper;
import javafx.collections.ObservableList;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ParameterMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;
import java.util.Map;

/**
 * Verifies LOB handling in the result-set fetch layer on {@code db.oracle.connection}:
 * char LOB cell keeps full text (grid shows a 100-char preview), binary LOB cell shows
 * characters (UTF-8) with raw bytes retained for the hex popup, and binary bind
 * variables accept plain characters (bound as UTF-8 bytes).
 */
public final class OracleLobPreviewLiveTest {

    private OracleLobPreviewLiveTest() {
    }

    public static void main(String[] args) throws Exception {
        AppContext.init();
        Connect source = new Connect(LiveTestConfig.savedConnection("oracle"));
        try (Connection conn = new ConnectionServiceImpl().getConnectionWithSessionInit(source)) {
            conn.setAutoCommit(true);
            OracleFullTypeFixture.setupSource(conn);
            try {
                String clobText = "ABCDEFGHIJ中文混排xyz".repeat(20);   // 320 chars
                String blobText = "二进制大对象内容-binary-chars-1234567890";
                String rawText = "raw字符abc";

                // 诊断：打印绑定参数元数据（各驱动对 binary 参数类型的支持差异大）
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO " + OracleFullTypeFixture.TABLE
                                + " (ID, UNIQUE_CODE, T_CLOB, T_BLOB, T_RAW) VALUES (?, ?, ?, ?, ?)")) {
                    ParameterMetaData pmd = ps.getParameterMetaData();
                    for (int z = 1; z <= 5; z++) {
                        try {
                            System.out.println("[INFO] param " + z + " jdbcType="
                                    + pmd.getParameterType(z) + " typeName=" + pmd.getParameterTypeName(z));
                        } catch (Exception e) {
                            System.out.println("[INFO] param " + z + " metadata unsupported: " + e.getMessage());
                        }
                    }
                    ResultSetFetchHelper.bindParamValue(ps, pmd, 1, 10);
                    ResultSetFetchHelper.bindParamValue(ps, pmd, 2, "lob-test");
                    ResultSetFetchHelper.bindParamValue(ps, pmd, 3, clobText);
                    ResultSetFetchHelper.bindParamValue(ps, pmd, 4, blobText);
                    ResultSetFetchHelper.bindParamValue(ps, pmd, 5, rawText);
                    ps.executeUpdate();
                    System.out.println("[PASS] insert with character bind variables (incl. BLOB/RAW)");
                }
                OracleFullTypeFixture.execute(conn, "INSERT INTO " + OracleFullTypeFixture.TABLE
                        + " (ID, UNIQUE_CODE) VALUES (11, 'null-lob')");

                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT T_VARCHAR, T_CLOB, T_BLOB, T_RAW FROM "
                                + OracleFullTypeFixture.TABLE + " WHERE ID IN (10, 11) ORDER BY ID");
                     ResultSet rs = ps.executeQuery()) {
                    ResultSetFetchHelper.FetchResult result = ResultSetFetchHelper.fetchRows(
                            rs, 10, null, 4, null);
                    List<ObservableList<String>> rows = result.rows();
                    check("two rows", rows.size() == 2);

                    ObservableList<String> row = rows.get(0);
                    // 懒加载：行内只存预览（前 CHAR_PREVIEW_CHARS+1 个字符），全量点击弹窗回查
                    String storedClobPreview = ResultSetFetchHelper.characterLobPreview(
                            clobText.substring(
                                    0, LobValueReader.CHAR_PREVIEW_CHARS + 1));
                    check("clob cell holds preview and truncation hint",
                            storedClobPreview.equals(row.get(2)));
                    String preview = ResultSetFetchHelper.lobPreview(row.get(2));
                    check("clob preview keeps first 100 chars and hint",
                            preview.startsWith(clobText.substring(0, 100))
                                    && preview.endsWith(
                                            ResultSetFetchHelper.lobTruncationHint(
                                                    ResultSetFetchHelper.LobKind.CHAR)));
                    check("blob cell shows characters", blobText.equals(row.get(3)));
                    byte[] blobBytes = result.binaryCells().get(row).get(3);
                    check("blob payload bytes retained",
                            java.util.Arrays.equals(blobText.getBytes(StandardCharsets.UTF_8), blobBytes));
                    // 弹窗按 hexdump -C 格式显示：偏移量 + 双分组 hex + ASCII 侧栏
                    // blobText 前 27 字节是中文（UTF-8 三字节/字），侧栏非可打印字节显示为 .
                    String hexDump = LobValueReader.toHexDump(blobBytes);
                    check("blob hex dump has offset and ascii gutter",
                            hexDump.startsWith("00000000  ") && hexDump.contains(" |")
                                    && hexDump.trim().endsWith("|"));
                    check("blob hex dump ascii gutter",
                            hexDump.contains("...........-bina")
                                    && hexDump.contains("|nary-chars-12345")
                                    && hexDump.contains("|678|"));
                    // RAW 是小型字节列（非大对象）：保持 getString 透传（ojdbc 返回十六进制），不进 LOB 预览
                    System.out.println("[INFO] raw cell value=" + row.get(4));
                    check("raw cell stays driver-default hex",
                            bytesToHex(rawText.getBytes(StandardCharsets.UTF_8))
                                    .equalsIgnoreCase(row.get(4)));
                    Map<Integer, byte[]> rowCells = result.binaryCells().get(row);
                    check("raw not treated as LOB payload",
                            rowCells == null || !rowCells.containsKey(4));

                    ObservableList<String> nullRow = rows.get(1);
                    check("null clob stays null", nullRow.get(2) == null);
                    check("null blob stays null", nullRow.get(3) == null);
                    check("null raw stays null", nullRow.get(4) == null);
                    Map<Integer, byte[]> nullRowCells = result.binaryCells().get(nullRow);
                    check("null lob row has no payloads", nullRowCells == null || nullRowCells.isEmpty());
                }
            } finally {
                OracleFullTypeFixture.cleanup(conn);
            }
        }
        System.out.println("[DONE]");
    }

    private static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            sb.append(String.format("%02X", b));
        }
        return sb.toString();
    }

    private static void check(String label, boolean passed) {
        if (!passed) {
            throw new IllegalStateException(label);
        }
        System.out.println("[PASS] " + label);
    }
}
