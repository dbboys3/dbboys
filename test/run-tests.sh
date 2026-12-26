#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."

TESTROOT="test"
CLASSES="$TESTROOT/build/classes"
SOURCES="$TESTROOT/build/sources.txt"

rm -rf "$CLASSES"
mkdir -p "$CLASSES"
rm -f "$SOURCES"

cat > "$SOURCES" <<'EOF'
src/com/dbboys/core/SqlParser.java
  src/com/dbboys/core/TemporalDefaultSql.java
src/com/dbboys/core/DefaultSqlParser.java
src/com/dbboys/infra/util/SqlParserUtil.java
src/com/dbboys/infra/util/SqlFormatter.java
src/com/dbboys/dialect/common/CommonSqlParser.java
src/com/dbboys/dialect/common/OracleFamilySqlParser.java
src/com/dbboys/dialect/common/MysqlFamilySqlParser.java
src/com/dbboys/dialect/common/PostgreSqlFamilySqlParser.java
src/com/dbboys/dialect/common/InformixFamilySqlParser.java
src/com/dbboys/dialect/oracle/OracleSqlParser.java
src/com/dbboys/dialect/mysql/MysqlSqlParser.java
src/com/dbboys/dialect/postgresql/PostgresqlSqlParser.java
src/com/dbboys/dialect/informix/InformixSqlParser.java
src/com/dbboys/dialect/gbase8s/Gbase8sSqlParser.java
src/com/dbboys/dialect/dameng/DamengSqlParser.java
src/com/dbboys/dialect/sqlite/SqliteSqlParser.java
src/com/dbboys/dialect/genericjdbc/GeneralJdbcSqlParser.java
src/com/dbboys/core/SqlErrorPosition.java
src/com/dbboys/dialect/common/ErrorPositionSupport.java
src/com/dbboys/dialect/db2/Db2SqlParser.java
src/com/dbboys/dialect/sqlserver/SqlserverSqlParser.java
src/com/dbboys/ui/component/completion/CompletionKind.java
src/com/dbboys/ui/component/completion/CompletionContext.java
src/com/dbboys/ui/component/completion/SqlContextAnalyzer.java
src/com/dbboys/infra/util/MD5Util.java
src/com/dbboys/infra/util/UserDataPaths.java
src/com/dbboys/infra/util/TextFileDecoder.java
src/com/dbboys/infra/util/SecretCipher.java
src/com/dbboys/infra/util/SqlErrorUtil.java
src/com/dbboys/infra/util/ConnectionPropertyUtil.java
src/com/dbboys/infra/i18n/I18n.java
src/com/dbboys/core/DatabasePlatform.java
src/com/dbboys/core/DatabasePlatforms.java
src/com/dbboys/core/DatabasePlatformResolver.java
src/com/dbboys/core/PlatformResolvers.java
src/com/dbboys/core/ConnectionService.java
src/com/dbboys/core/ConnectionSupport.java
src/com/dbboys/core/ConnectionAddressType.java
src/com/dbboys/core/ChangeDatabaseFailureKind.java
src/com/dbboys/core/InstanceTabCapability.java
src/com/dbboys/core/ReconnectFallbackCapability.java
src/com/dbboys/core/ConnectionServiceImpl.java
src/com/dbboys/core/MetadataRepository.java
src/com/dbboys/core/SqlexeRepository.java
src/com/dbboys/core/DdlRepository.java
src/com/dbboys/core/InstanceAdminRepository.java
src/com/dbboys/infra/db/SqlRunner.java
src/com/dbboys/infra/db/LobValueReader.java
src/com/dbboys/dialect/gbase8s/Gbase8sDdlRepository.java
src/com/dbboys/dialect/gbase8s/Gbase8sSqlModeDdlSupport.java
src/com/dbboys/dialect/informix/InformixDdlRepository.java
src/com/dbboys/dialect/common/InformixFamilyMetadataRepository.java
src/com/dbboys/dialect/informix/InformixMetadataRepository.java
src/com/dbboys/dialect/gbase8s/Gbase8sMetadataRepository.java
src/com/dbboys/dialect/common/PostgreSqlFamilyMetadataRepository.java
src/com/dbboys/dialect/common/PostgreSqlFamilyDdlRepository.java
src/com/dbboys/dialect/common/PostgreSqlFamilyInstanceAdminRepository.java
src/com/dbboys/dialect/common/PostgreSqlFamilyDialectSql.java
src/com/dbboys/dialect/common/OpenGaussFamilySqlParser.java
src/com/dbboys/dialect/common/OpenGaussFamilyMetadataRepository.java
src/com/dbboys/dialect/common/OpenGaussFamilyDdlRepository.java
src/com/dbboys/dialect/common/OpenGaussFamilyInstanceAdminRepository.java
src/com/dbboys/dialect/common/OpenGaussFamilySqlexeRepository.java
src/com/dbboys/dialect/common/OpenGaussFamilyDriverResolver.java
src/com/dbboys/dialect/gbase8c/Gbase8cDialect.java
src/com/dbboys/dialect/gbase8c/Gbase8cSqlParser.java
src/com/dbboys/dialect/gbase8c/Gbase8cSqlexeRepository.java
src/com/dbboys/dialect/gbase8c/Gbase8cMetadataRepository.java
src/com/dbboys/dialect/gbase8c/Gbase8cDdlRepository.java
src/com/dbboys/dialect/gbase8c/Gbase8cInstanceAdminRepository.java
src/com/dbboys/dialect/gbase8c/Gbase8cRemoteProvider.java
src/com/dbboys/dialect/gbase8c/Gbase8cRemoteFields.java
src/com/dbboys/dialect/kingbase/KingbaseDialect.java
src/com/dbboys/dialect/kingbase/KingbaseSqlParser.java
src/com/dbboys/dialect/kingbase/KingbaseSqlexeRepository.java
src/com/dbboys/dialect/kingbase/KingbaseMetadataRepository.java
src/com/dbboys/dialect/kingbase/KingbaseDdlRepository.java
src/com/dbboys/dialect/kingbase/KingbaseInstanceAdminRepository.java
src/com/dbboys/dialect/kingbase/KingbaseRemoteProvider.java
src/com/dbboys/dialect/kingbase/KingbaseRemoteFields.java
src/com/dbboys/dialect/opengauss/OpenGaussDialect.java
src/com/dbboys/dialect/opengauss/OpenGaussSqlParser.java
src/com/dbboys/dialect/opengauss/OpenGaussSqlexeRepository.java
src/com/dbboys/dialect/opengauss/OpenGaussMetadataRepository.java
src/com/dbboys/dialect/opengauss/OpenGaussDdlRepository.java
src/com/dbboys/dialect/opengauss/OpenGaussInstanceAdminRepository.java
src/com/dbboys/dialect/opengauss/OpenGaussRemoteProvider.java
src/com/dbboys/dialect/opengauss/OpenGaussRemoteFields.java
src/com/dbboys/dialect/oracle/OracleDialect.java
src/com/dbboys/dialect/mysql/MysqlDialect.java
src/com/dbboys/dialect/postgresql/PostgresqlDialect.java
src/com/dbboys/dialect/dameng/DamengDialect.java
src/com/dbboys/dialect/gbase8s/Gbase8sDialect.java
src/com/dbboys/dialect/informix/InformixDialect.java
src/com/dbboys/dialect/sqlite/SqliteDialect.java
src/com/dbboys/dialect/db2/Db2Dialect.java
src/com/dbboys/dialect/sqlserver/SqlserverDialect.java
src/com/dbboys/dialect/genericjdbc/GeneralJdbcDialect.java
src/com/dbboys/service/migration/type/TypeMapper.java
src/com/dbboys/service/migration/type/ColumnType.java
src/com/dbboys/service/migration/type/TypeFamily.java
src/com/dbboys/service/migration/type/TypeProfile.java
src/com/dbboys/service/migration/type/TypeProfileRegistry.java
src/com/dbboys/service/migration/type/TypeMappingResolver.java
src/com/dbboys/service/migration/type/TypeMappingDialect.java
src/com/dbboys/service/migration/type/PairOverride.java
src/com/dbboys/service/migration/type/TargetTypeRenderer.java
src/com/dbboys/service/migration/type/TargetTypeRenderers.java
src/com/dbboys/service/migration/type/OracleTypeRenderer.java
src/com/dbboys/service/migration/type/MysqlTypeRenderer.java
src/com/dbboys/service/migration/type/PostgresTypeRenderer.java
src/com/dbboys/service/migration/type/InformixTypeRenderer.java
src/com/dbboys/service/migration/type/SqlserverTypeRenderer.java
src/com/dbboys/service/migration/type/SqliteTypeRenderer.java
src/com/dbboys/service/migration/type/AnsiTypeRenderer.java
src/com/dbboys/dialect/gbase8s/Gbase8sTypeMappingDialect.java
src/com/dbboys/dialect/dameng/DamengTypeMappingDialect.java
src/com/dbboys/dialect/gbase8c/Gbase8cTypeMappingDialect.java
src/com/dbboys/dialect/kingbase/KingbaseTypeMappingDialect.java
src/com/dbboys/dialect/opengauss/OpenGaussTypeMappingDialect.java
src/com/dbboys/service/migration/MigrationTypeMapping.java
src/com/dbboys/service/ddl/DdlTextSupport.java
src/com/dbboys/service/migration/TableMigrationService.java
src/com/dbboys/service/migration/TablePostVerifier.java
src/com/dbboys/service/migration/TableCompareService.java
src/com/dbboys/service/migration/TablePairComparator.java
src/com/dbboys/service/migration/ViewSynonymDdlConverter.java
src/com/dbboys/dialect/gbase8s/inspection/InspectionData.java
src/com/dbboys/dialect/gbase8s/inspection/InspectionDataParser.java
src/com/dbboys/dialect/gbase8s/inspection/InspectionReport.java
src/com/dbboys/dialect/gbase8s/inspection/InspectionAnalyzer.java
src/com/dbboys/dialect/gbase8s/inspection/InspectionHtmlReport.java
src/com/dbboys/dialect/gbase8s/inspection/InspectionDocxReport.java
EOF

find src/com/dbboys/model -name "*.java" -type f >> "$SOURCES"
# 实机验证工具（test/live-test）不随测试套件编译
find "$TESTROOT" -name "*.java" -type f -not -path "$TESTROOT/live-test/*" >> "$SOURCES"

echo "Compiling SQL parser tests..."
# Windows 的 javac/java 只认 ; 分隔符；Git Bash / MSYS / Cygwin 下切换
SEP=":"
case "$(uname -s 2>/dev/null || echo unknown)" in
    MINGW*|MSYS*|CYGWIN*) SEP=";" ;;
esac
TEST_CP="$CLASSES${SEP}lib/lib_modular/*${SEP}lib/lib_nonmodular/*"
javac -encoding UTF-8 -sourcepath src -cp "$TEST_CP" -d "$CLASSES" @"$SOURCES"

mkdir -p "$CLASSES/i18n"
cp resources/i18n/*.properties "$CLASSES/i18n/"

echo "Running SQL parser tests..."
java -ea -cp "$TEST_CP" com.dbboys.test.TestRunner "$CLASSES"
