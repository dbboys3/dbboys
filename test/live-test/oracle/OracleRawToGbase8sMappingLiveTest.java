import com.dbboys.app.AppContext;
import com.dbboys.core.ConnectionServiceImpl;
import com.dbboys.dialect.oracle.OracleDialect;
import com.dbboys.dialect.oracle.OracleMetadataRepository;
import com.dbboys.model.ColumnsInfo;
import com.dbboys.model.Connect;
import com.dbboys.service.ddl.TableDdlConverter;
import com.dbboys.service.migration.MigrationConnectInfo;
import com.dbboys.service.migration.type.TypeMapper;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;

/**
 * Traces the Oracle RAW -> GBase 8s (oracle sqlmode) type mapping: prints the target
 * connection's sqlmode resolution chain and the resulting DDL for the RAW column.
 */
public final class OracleRawToGbase8sMappingLiveTest {

    private OracleRawToGbase8sMappingLiveTest() {
    }

    public static void main(String[] args) throws Exception {
        AppContext.init();
        Connect oracle = new Connect(LiveTestConfig.savedConnection("oracle"));
        Connect gbaseOracle = new Connect(LiveTestConfig.savedConnection("gbase8s.oracle"));

        System.out.println("[INFO] gbase connect dbtype=" + gbaseOracle.getDbtype()
                + ", sqlmode(field)=" + gbaseOracle.getSqlmode());
        System.out.println("[INFO] resolveSqlMode(connect) = "
                + MigrationConnectInfo.resolveSqlMode(gbaseOracle));
        System.out.println("[INFO] resolveTargetMappingType = "
                + MigrationConnectInfo.resolveTargetMappingType(gbaseOracle,
                        gbaseOracle.getCatalog(), gbaseOracle.getSessionCatalog()));

        try (Connection oracleConn = new ConnectionServiceImpl().getConnectionWithSessionInit(oracle)) {
            oracleConn.setAutoCommit(true);
            OracleFullTypeFixture.setupSource(oracleConn);
            try {
                OracleMetadataRepository meta = new OracleMetadataRepository();
                ArrayList<ColumnsInfo> columns = meta.getColumns(oracleConn, OracleFullTypeFixture.TABLE);
                for (ColumnsInfo col : columns) {
                    if (!"T_RAW".equalsIgnoreCase(col.getColName())) {
                        continue;
                    }
                    System.out.println("[INFO] source column: name=" + col.getColName()
                            + ", colType=" + col.getColType()
                            + ", colLength=" + col.getColLength()
                            + ", typeP=" + col.getTypeP() + ", typeS=" + col.getTypeS());
                    TypeMapper.GenericType generic = TypeMapper.normalize("ORACLE", col);
                    System.out.println("[INFO] normalized GenericType = " + generic);
                    String targetType = MigrationConnectInfo.resolveTargetMappingType(
                            gbaseOracle, gbaseOracle.getCatalog(), gbaseOracle.getSessionCatalog());
                    List<String> warnings = new ArrayList<>();
                    System.out.println("[INFO] mapped to " + targetType + " => "
                            + TypeMapper.toTargetType(targetType, generic, col, warnings)
                            + ", warnings=" + warnings);
                    List<String> warningsGbase = new ArrayList<>();
                    System.out.println("[INFO] mapped to GBASE 8S => "
                            + TypeMapper.toTargetType("GBASE 8S", generic, col, warningsGbase)
                            + ", warnings=" + warningsGbase);
                }

                String targetType = MigrationConnectInfo.resolveTargetMappingType(
                        gbaseOracle, gbaseOracle.getCatalog(), gbaseOracle.getSessionCatalog());
                var converted = TableDdlConverter.convert(oracleConn, new OracleDialect(),
                        oracleConn.getSchema(), "ORACLE", targetType, "ORACLE", false,
                        OracleFullTypeFixture.TABLE, OracleFullTypeFixture.TABLE + "_C", false,
                        "GBASE 8S");
                System.out.println("---- converted CREATE TABLE ----");
                System.out.println(converted.script());
            } finally {
                OracleFullTypeFixture.cleanup(oracleConn);
            }
        }
        System.out.println("[DONE]");
    }
}
