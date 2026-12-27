package com.dbboys.model;

import javafx.beans.property.BooleanProperty;
import javafx.beans.property.IntegerProperty;
import javafx.beans.property.LongProperty;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleIntegerProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


/**
 * 数据迁移任务，存于 t_migration_task，在迁移任务树中显示。
 * 命名/文档约定与 {@link SshConnect} 一致。
 *
 * <pre>
 * t_migration_task:
 *   c_id              INTEGER PRIMARY KEY AUTOINCREMENT  -- 任务ID
 *   c_parentid        INTEGER DEFAULT 0                   -- 所属文件夹ID（t_migration_folder.c_id）
 *   c_name            VARCHAR(100)                        -- 任务名称
 *   c_source_id       INTEGER                             -- 源连接ID（t_connect.c_id）
 *   c_target_id       INTEGER                             -- 目标连接ID（t_connect.c_id）
 *   c_target_database VARCHAR(200)                        -- 目标库（按目标平台目录模型解释）
 *   c_target_schema   VARCHAR(200)                        -- 目标模式
 *   c_options         TEXT                                -- 配置参数 JSON（含 DDL/数据/覆盖/清空/线程数/每批提交行数）
 *   c_objects         TEXT                                -- 迁移对象 JSON 数组（见 MigrationObjectRef）
 *   c_info            VARCHAR(3200)                       -- 备注
 * </pre>
 */
public class MigrationTask extends TreeData {
    private static final Logger log = LogManager.getLogger(MigrationTask.class);
    public static final String OBJECT_TOTALS_KEY = "OBJECT_TOTALS";

    /** 运行状态（瞬时不落库）。 */
    public enum RunState { IDLE, RUNNING }

    /** 最近一次运行结果（瞬时不落库）：NONE=未运行过，CANCELLED=被停止。 */
    public enum RunResult { NONE, SUCCESS, FAILED, CANCELLED }

    private final IntegerProperty id = new SimpleIntegerProperty();
    private final IntegerProperty parentId = new SimpleIntegerProperty(0);
    private final IntegerProperty sourceId = new SimpleIntegerProperty();
    private final IntegerProperty targetId = new SimpleIntegerProperty();
    private final StringProperty sourceSqlmode = new SimpleStringProperty("");
    private final StringProperty targetSqlmode = new SimpleStringProperty("");
    private final StringProperty targetModeId = new SimpleStringProperty("");
    private final StringProperty sourceDatabase = new SimpleStringProperty("");
    private final StringProperty sourceSchema = new SimpleStringProperty("");
    /** 源库保存的 DB_LOCALE；迁移源连接建立前必须应用。 */
    private final StringProperty sourceDbLocale = new SimpleStringProperty("");
    private final StringProperty targetDatabase = new SimpleStringProperty();
    private final StringProperty targetSchema = new SimpleStringProperty();
    /** 目标库保存的 DB_LOCALE；连接建立前必须应用，不能连上后再切库。 */
    private final StringProperty targetDbLocale = new SimpleStringProperty("");
    private final BooleanProperty migrateDdl = new SimpleBooleanProperty(true);
    private final BooleanProperty migrateData = new SimpleBooleanProperty(true);
    private final BooleanProperty overwrite = new SimpleBooleanProperty(true);
    private final BooleanProperty truncateTable = new SimpleBooleanProperty(true);
    private final BooleanProperty verifyRows = new SimpleBooleanProperty(true);
    private final BooleanProperty verifyData = new SimpleBooleanProperty(false);
    private final IntegerProperty readThreadCount = new SimpleIntegerProperty(10);
    private final IntegerProperty writeThreadCount = new SimpleIntegerProperty(10);
    private final IntegerProperty commitBatchSize = new SimpleIntegerProperty(500);
    private final StringProperty characterLengthChange = new SimpleStringProperty("N/A");
    private final StringProperty charMaxLength = new SimpleStringProperty("");
    private final StringProperty charOverflowType = new SimpleStringProperty("");
    private final BooleanProperty charOverflowIncludeLength = new SimpleBooleanProperty(true);
    private final StringProperty varcharMaxLength = new SimpleStringProperty("");
    private final StringProperty varcharOverflowType = new SimpleStringProperty("");
    private final BooleanProperty varcharOverflowIncludeLength = new SimpleBooleanProperty(true);
    private final StringProperty objectsJson = new SimpleStringProperty("[]");
    private final StringProperty mappingsJson = new SimpleStringProperty("{}");
    private final StringProperty excludedMappingTypesJson = new SimpleStringProperty("[]");
    private final BooleanProperty skipTypeMapping = new SimpleBooleanProperty(false);
    private final StringProperty info = new SimpleStringProperty();
    // ---- 最近一次运行的结果（持久化在 t_migration_task 上） ----
    private final StringProperty lastStartTime = new SimpleStringProperty("");
    private final StringProperty lastEndTime = new SimpleStringProperty("");
    /** JSON：{"TABLE":{"s":成功数,"f":失败数},...,"TOTAL":{"s":总成功,"f":总失败}} */
    private final StringProperty runCountsJson = new SimpleStringProperty("{}");

    // ---- 瞬时运行状态（不持久化；仅在 FX 线程读写 UI 相关属性） ----
    private final ObjectProperty<RunState> runState = new SimpleObjectProperty<>(RunState.IDLE);
    private final ObjectProperty<RunResult> lastRunResult = new SimpleObjectProperty<>(RunResult.NONE);
    private final List<String> lastRunLog = new CopyOnWriteArrayList<>();
    private final javafx.collections.ObservableList<MigrationRunItem> runItems =
            javafx.collections.FXCollections.observableArrayList();
    private transient javafx.concurrent.Task<?> runningTask;
    /** 保存任务时写入迁移明细的对象；仅在当前保存调用链中传递，不额外持久化快照。 */
    /** 保存后供详情页立即刷新的内存预览；不写入 SQLite。 */
    private transient List<MigrationObjectRef> savePreviewObjects;
    // ---- 后置校验进度与计时（瞬时运行态，不持久化） ----
    private final BooleanProperty verifyRunning = new SimpleBooleanProperty(false);
    private final javafx.beans.property.IntegerProperty verifyDone = new javafx.beans.property.SimpleIntegerProperty(0);
    private final javafx.beans.property.IntegerProperty verifyTotal = new javafx.beans.property.SimpleIntegerProperty(0);
    private final LongProperty verifyStartMillis = new javafx.beans.property.SimpleLongProperty(0);
    private final LongProperty verifyElapsedMillis = new javafx.beans.property.SimpleLongProperty(0);

    public boolean isVerifyRunning() { return verifyRunning.get(); }
    public BooleanProperty verifyRunningProperty() { return verifyRunning; }
    public void setVerifyRunning(boolean value) { verifyRunning.set(value); }
    public int getVerifyDone() { return verifyDone.get(); }
    public javafx.beans.property.IntegerProperty verifyDoneProperty() { return verifyDone; }
    public void setVerifyDone(int value) { verifyDone.set(Math.max(0, value)); }
    public int getVerifyTotal() { return verifyTotal.get(); }
    public javafx.beans.property.IntegerProperty verifyTotalProperty() { return verifyTotal; }
    public void setVerifyTotal(int value) { verifyTotal.set(Math.max(0, value)); }
    public long getVerifyStartMillis() { return verifyStartMillis.get(); }
    public LongProperty verifyStartMillisProperty() { return verifyStartMillis; }
    public void setVerifyStartMillis(long value) { verifyStartMillis.set(value); }
    public long getVerifyElapsedMillis() { return verifyElapsedMillis.get(); }
    public LongProperty verifyElapsedMillisProperty() { return verifyElapsedMillis; }
    public void setVerifyElapsedMillis(long value) { verifyElapsedMillis.set(Math.max(0L, value)); }

    /** 勾选默认脱敏的表名集合（持久化于 c_options JSON），默认空=不脱敏。 */
    private final java.util.Set<String> maskTables = new java.util.HashSet<>();

    public MigrationTask() {}

    public MigrationTask(String name) {
        super(name);
    }

    /** 保存到 SQLite 的不可变任务定义快照，避免后台写入与下一次编辑并发修改。 */
    public MigrationTask copyForPersistence() {
        MigrationTask copy = new MigrationTask(getName());
        copy.setId(getId());
        copy.setParentId(getParentId());
        copy.setSourceId(getSourceId());
        copy.setTargetId(getTargetId());
        copy.setSourceSqlmode(getSourceSqlmode());
        copy.setTargetSqlmode(getTargetSqlmode());
        copy.setTargetModeId(getTargetModeId());
        copy.setSourceDatabase(getSourceDatabase());
        copy.setSourceSchema(getSourceSchema());
        copy.setSourceDbLocale(getSourceDbLocale());
        copy.setTargetDatabase(getTargetDatabase());
        copy.setTargetSchema(getTargetSchema());
        copy.setTargetDbLocale(getTargetDbLocale());
        copy.setMigrateDdl(isMigrateDdl());
        copy.setMigrateData(isMigrateData());
        copy.setOverwrite(isOverwrite());
        copy.setTruncateTable(isTruncateTable());
        copy.setVerifyRows(isVerifyRows());
        copy.setVerifyData(isVerifyData());
        copy.setReadThreadCount(getReadThreadCount());
        copy.setWriteThreadCount(getWriteThreadCount());
        copy.setCommitBatchSize(getCommitBatchSize());
        copy.setCharacterLengthChange(getCharacterLengthChange());
        copy.setCharMaxLength(getCharMaxLength());
        copy.setCharOverflowType(getCharOverflowType());
        copy.setCharOverflowIncludeLength(isCharOverflowIncludeLength());
        copy.setVarcharMaxLength(getVarcharMaxLength());
        copy.setVarcharOverflowType(getVarcharOverflowType());
        copy.setVarcharOverflowIncludeLength(isVarcharOverflowIncludeLength());
        copy.setSkipTypeMapping(isSkipTypeMapping());
        copy.setExcludedMappingTypesJson(getExcludedMappingTypesJson());
        copy.setObjectsJson(getObjectsJson());
        copy.setMaskTables(getMaskTables());
        copy.setMappingsJson(getMappingsJson());
        copy.setInfo(getInfo());
        copy.setLastStartTime(getLastStartTime());
        copy.setLastEndTime(getLastEndTime());
        copy.setRunCountsJson(getRunCountsJson());
        return copy;
    }

    // --- id ---
    public int getId() { return id.get(); }
    public IntegerProperty idProperty() { return id; }
    public void setId(int id) { this.id.set(id); }

    // --- parentId ---
    public int getParentId() { return parentId.get(); }
    public IntegerProperty parentIdProperty() { return parentId; }
    public void setParentId(int parentId) { this.parentId.set(parentId); }

    // --- sourceId ---
    public int getSourceId() { return sourceId.get(); }
    public IntegerProperty sourceIdProperty() { return sourceId; }
    public void setSourceId(int sourceId) { this.sourceId.set(sourceId); }

    // --- targetId ---
    public int getTargetId() { return targetId.get(); }
    public IntegerProperty targetIdProperty() { return targetId; }
    public void setTargetId(int targetId) { this.targetId.set(targetId); }

    // --- 保存任务时的源/目标 SQLMODE 快照 ---
    public String getSourceSqlmode() { return sourceSqlmode.get(); }
    public StringProperty sourceSqlmodeProperty() { return sourceSqlmode; }
    public void setSourceSqlmode(String sourceSqlmode) {
        this.sourceSqlmode.set(sourceSqlmode == null ? "" : sourceSqlmode);
    }

    public String getTargetSqlmode() { return targetSqlmode.get(); }
    public StringProperty targetSqlmodeProperty() { return targetSqlmode; }
    public void setTargetSqlmode(String targetSqlmode) {
        this.targetSqlmode.set(targetSqlmode == null ? "" : targetSqlmode);
    }

    public String getTargetModeId() { return targetModeId.get(); }
    public StringProperty targetModeIdProperty() { return targetModeId; }
    public void setTargetModeId(String value) { this.targetModeId.set(value == null ? "" : value); }

    public String getSourceDatabase() { return sourceDatabase.get(); }
    public StringProperty sourceDatabaseProperty() { return sourceDatabase; }
    public void setSourceDatabase(String sourceDatabase) {
        this.sourceDatabase.set(sourceDatabase == null ? "" : sourceDatabase);
    }

    public String getSourceSchema() { return sourceSchema.get(); }
    public StringProperty sourceSchemaProperty() { return sourceSchema; }
    public void setSourceSchema(String sourceSchema) {
        this.sourceSchema.set(sourceSchema == null ? "" : sourceSchema);
    }

    public String getSourceDbLocale() { return sourceDbLocale.get(); }
    public StringProperty sourceDbLocaleProperty() { return sourceDbLocale; }
    public void setSourceDbLocale(String sourceDbLocale) {
        this.sourceDbLocale.set(sourceDbLocale == null ? "" : sourceDbLocale.trim());
    }

    // --- targetDatabase ---
    public String getTargetDatabase() { return targetDatabase.get(); }
    public StringProperty targetDatabaseProperty() { return targetDatabase; }
    public void setTargetDatabase(String targetDatabase) { this.targetDatabase.set(targetDatabase); }

    // --- targetSchema ---
    public String getTargetSchema() { return targetSchema.get(); }
    public StringProperty targetSchemaProperty() { return targetSchema; }
    public void setTargetSchema(String targetSchema) { this.targetSchema.set(targetSchema); }

    public String getTargetDbLocale() { return targetDbLocale.get(); }
    public StringProperty targetDbLocaleProperty() { return targetDbLocale; }
    public void setTargetDbLocale(String targetDbLocale) {
        this.targetDbLocale.set(targetDbLocale == null ? "" : targetDbLocale.trim());
    }

    // --- migrateDdl ---
    public boolean isMigrateDdl() { return migrateDdl.get(); }
    public BooleanProperty migrateDdlProperty() { return migrateDdl; }
    public void setMigrateDdl(boolean migrateDdl) { this.migrateDdl.set(migrateDdl); }

    // --- migrateData ---
    public boolean isMigrateData() { return migrateData.get(); }
    public BooleanProperty migrateDataProperty() { return migrateData; }
    public void setMigrateData(boolean migrateData) { this.migrateData.set(migrateData); }

    // --- overwrite ---
    public boolean isOverwrite() { return overwrite.get(); }
    public BooleanProperty overwriteProperty() { return overwrite; }
    public void setOverwrite(boolean overwrite) { this.overwrite.set(overwrite); }

    // --- truncateTable ---
    public boolean isTruncateTable() { return truncateTable.get(); }
    public BooleanProperty truncateTableProperty() { return truncateTable; }
    public void setTruncateTable(boolean truncateTable) { this.truncateTable.set(truncateTable); }

    // --- verifyRows / verifyData ---
    public boolean isVerifyRows() { return verifyRows.get(); }
    public BooleanProperty verifyRowsProperty() { return verifyRows; }
    public void setVerifyRows(boolean verifyRows) { this.verifyRows.set(verifyRows); }

    public boolean isVerifyData() { return verifyData.get(); }
    public BooleanProperty verifyDataProperty() { return verifyData; }
    public void setVerifyData(boolean verifyData) { this.verifyData.set(verifyData); }

    // --- readThreadCount / writeThreadCount（生产者-消费者：读线程产出行批次，写线程消费写入目标） ---
    public int getReadThreadCount() { return readThreadCount.get(); }
    public IntegerProperty readThreadCountProperty() { return readThreadCount; }
    public void setReadThreadCount(int readThreadCount) { this.readThreadCount.set(Math.max(1, readThreadCount)); }

    public int getWriteThreadCount() { return writeThreadCount.get(); }
    public IntegerProperty writeThreadCountProperty() { return writeThreadCount; }
    public void setWriteThreadCount(int writeThreadCount) { this.writeThreadCount.set(Math.max(1, writeThreadCount)); }

    public int getCommitBatchSize() { return commitBatchSize.get(); }
    public IntegerProperty commitBatchSizeProperty() { return commitBatchSize; }
    public void setCommitBatchSize(int commitBatchSize) {
        this.commitBatchSize.set(Math.max(1, commitBatchSize));
    }

    public String getCharacterLengthChange() { return characterLengthChange.get(); }
    public StringProperty characterLengthChangeProperty() { return characterLengthChange; }
    public void setCharacterLengthChange(String characterLengthChange) {
        this.characterLengthChange.set(characterLengthChange == null
                || characterLengthChange.isBlank() ? "N/A" : characterLengthChange.trim());
    }

    public String getCharMaxLength() { return charMaxLength.get(); }
    public void setCharMaxLength(String value) { charMaxLength.set(normalizeLengthSetting(value)); }
    public String getCharOverflowType() { return charOverflowType.get(); }
    public void setCharOverflowType(String value) { charOverflowType.set(normalizeLengthSetting(value)); }
    public boolean isCharOverflowIncludeLength() { return charOverflowIncludeLength.get(); }
    public void setCharOverflowIncludeLength(boolean value) { charOverflowIncludeLength.set(value); }

    public String getVarcharMaxLength() { return varcharMaxLength.get(); }
    public void setVarcharMaxLength(String value) { varcharMaxLength.set(normalizeLengthSetting(value)); }
    public String getVarcharOverflowType() { return varcharOverflowType.get(); }
    public void setVarcharOverflowType(String value) { varcharOverflowType.set(normalizeLengthSetting(value)); }
    public boolean isVarcharOverflowIncludeLength() { return varcharOverflowIncludeLength.get(); }
    public void setVarcharOverflowIncludeLength(boolean value) {
        varcharOverflowIncludeLength.set(value);
    }

    private static String normalizeLengthSetting(String value) {
        String normalized = value == null ? "" : value.trim();
        return "N/A".equalsIgnoreCase(normalized) ? "" : normalized;
    }

    // --- 配置参数（迁移结构/迁移数据/覆盖/清空表/读写线程数，持久化为单列 c_options JSON） ---
    /** 编码配置参数，包含读写线程数及每批提交行数。 */
    public String encodeOptions() {
        org.json.JSONObject obj = new org.json.JSONObject();
        obj.put("ddl", isMigrateDdl() ? 1 : 0);
        obj.put("data", isMigrateData() ? 1 : 0);
        obj.put("overwrite", isOverwrite() ? 1 : 0);
        obj.put("truncate", isTruncateTable() ? 1 : 0);
        obj.put("verifyRows", isVerifyRows() ? 1 : 0);
        obj.put("verifyData", isVerifyData() ? 1 : 0);
        obj.put("readThreads", getReadThreadCount());
        obj.put("writeThreads", getWriteThreadCount());
        obj.put("commitBatchSize", getCommitBatchSize());
        obj.put("characterLengthChange", getCharacterLengthChange());
        obj.put("charMaxLength", getCharMaxLength());
        obj.put("charOverflowType", getCharOverflowType());
        obj.put("charOverflowIncludeLength", isCharOverflowIncludeLength() ? 1 : 0);
        obj.put("varcharMaxLength", getVarcharMaxLength());
        obj.put("varcharOverflowType", getVarcharOverflowType());
        obj.put("varcharOverflowIncludeLength", isVarcharOverflowIncludeLength() ? 1 : 0);
        obj.put("skipTypeMapping", isSkipTypeMapping() ? 1 : 0);
        obj.put("excludedMappingTypes", getExcludedMappingTypesJson());
        obj.put("maskTables", new org.json.JSONArray(new java.util.TreeSet<>(maskTables)));
        obj.put("sourceSqlmode", getSourceSqlmode());
        obj.put("sourceDbLocale", getSourceDbLocale());
        obj.put("targetSqlmode", getTargetSqlmode());
        obj.put("targetModeId", getTargetModeId());
        obj.put("targetDbLocale", getTargetDbLocale());
        MigrationObjectRef first = firstObjectRef();
        obj.put("sourceDatabase", !getSourceDatabase().isBlank()
                ? getSourceDatabase() : first == null ? "" : nullToEmpty(first.catalog()));
        obj.put("sourceSchema", !getSourceSchema().isBlank()
                ? getSourceSchema() : first == null ? "" : nullToEmpty(first.schema()));
        return obj.toString();
    }

    /** 解码配置参数 JSON；字段缺失/损坏时保持当前值（默认结构+数据开、覆盖+清空关、读写各 10 线程）。
     *  兼容旧版 "threads" 键：同时回填读/写线程数。 */
    public void decodeOptions(String json) {
        if (json == null || json.isBlank()) {
            return;
        }
        try {
            org.json.JSONObject obj = new org.json.JSONObject(json);
            if (obj.has("ddl")) {
                setMigrateDdl(obj.optInt("ddl", 1) != 0);
            }
            if (obj.has("data")) {
                setMigrateData(obj.optInt("data", 1) != 0);
            }
            if (obj.has("overwrite")) {
                setOverwrite(obj.optInt("overwrite", 0) != 0);
            }
            if (obj.has("truncate")) {
                setTruncateTable(obj.optInt("truncate", 0) != 0);
            }
            if (obj.has("verifyRows")) {
                setVerifyRows(obj.optInt("verifyRows", 1) != 0);
            }
            if (obj.has("verifyData")) {
                setVerifyData(obj.optInt("verifyData", 0) != 0);
            }
            if (obj.has("readThreads")) {
                setReadThreadCount(obj.optInt("readThreads", 10));
            }
            if (obj.has("writeThreads")) {
                setWriteThreadCount(obj.optInt("writeThreads", 10));
            }
            if (obj.has("commitBatchSize")) {
                setCommitBatchSize(obj.optInt("commitBatchSize", 500));
            }
            setCharacterLengthChange(obj.optString("characterLengthChange", "N/A"));
            String legacyMax = obj.optString("characterMaxLength", "");
            String legacyOverflow = obj.optString("characterOverflowType", "");
            boolean legacyInclude = obj.optInt("characterOverflowIncludeLength", 1) != 0;
            setCharMaxLength(obj.optString("charMaxLength", legacyMax));
            setCharOverflowType(obj.optString("charOverflowType", legacyOverflow));
            setCharOverflowIncludeLength(
                    obj.optInt("charOverflowIncludeLength", legacyInclude ? 1 : 0) != 0);
            setVarcharMaxLength(obj.optString("varcharMaxLength", legacyMax));
            setVarcharOverflowType(obj.optString("varcharOverflowType", legacyOverflow));
            setVarcharOverflowIncludeLength(
                    obj.optInt("varcharOverflowIncludeLength", legacyInclude ? 1 : 0) != 0);
            setSkipTypeMapping(obj.optInt("skipTypeMapping", 0) != 0);
            setExcludedMappingTypesJson(obj.optString("excludedMappingTypes", "[]"));
            setSourceSqlmode(obj.optString("sourceSqlmode", ""));
            setSourceDbLocale(obj.optString("sourceDbLocale", ""));
            setTargetSqlmode(obj.optString("targetSqlmode", ""));
            setTargetModeId(obj.optString("targetModeId", ""));
            setTargetDbLocale(obj.optString("targetDbLocale", ""));
            setSourceDatabase(obj.optString("sourceDatabase", ""));
            setSourceSchema(obj.optString("sourceSchema", ""));
            java.util.Set<String> masks = new java.util.HashSet<>();
            org.json.JSONArray maskArr = obj.optJSONArray("maskTables");
            if (maskArr != null) {
                for (int i = 0; i < maskArr.length(); i++) {
                    String mn = maskArr.optString(i, "");
                    if (mn != null && !mn.isBlank()) masks.add(mn.trim());
                }
            }
            setMaskTables(masks);
            if (!obj.has("readThreads") && !obj.has("writeThreads") && obj.has("threads")) {
                int legacy = obj.optInt("threads", 10);
                setReadThreadCount(legacy);
                setWriteThreadCount(legacy);
            }
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            // 容忍损坏数据，保持默认值
        }
    }

    public java.util.Set<String> getMaskTables() { return java.util.Set.copyOf(maskTables); }

    public void setMaskTables(java.util.Set<String> names) {
        maskTables.clear();
        if (names != null) {
            for (String n : names) {
                if (n != null && !n.isBlank()) maskTables.add(n.trim());
            }
        }
    }

    // --- objectsJson ---
    public String getObjectsJson() { return objectsJson.get(); }
    public StringProperty objectsJsonProperty() { return objectsJson; }
    public void setObjectsJson(String objectsJson) { this.objectsJson.set(objectsJson); }

    /** 解析后的迁移对象列表（解析失败/为空返回空列表）。 */
    public List<MigrationObjectRef> getObjectRefs() {
        return MigrationObjectRef.parseJsonArray(objectsJson.get());
    }

    public void setObjectRefs(List<MigrationObjectRef> refs) {
        setObjectsJson(MigrationObjectRef.toJsonArray(refs));
    }

    public List<MigrationObjectRef> getSavePreviewObjects() {
        return savePreviewObjects;
    }

    public void setSavePreviewObjects(List<MigrationObjectRef> previewObjects) {
        this.savePreviewObjects = previewObjects == null
                ? null : List.copyOf(previewObjects);
    }

    private MigrationObjectRef firstObjectRef() {
        for (MigrationObjectRef ref : getObjectRefs()) {
            if (ref != null) {
                return ref;
            }
        }
        return null;
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    // --- mappingsJson ---
    public String getMappingsJson() { return mappingsJson.get(); }
    public StringProperty mappingsJsonProperty() { return mappingsJson; }
    public void setMappingsJson(String mappingsJson) { this.mappingsJson.set(mappingsJson); }

    /** 解析后的任务级类型映射（源类型→目标类型；解析失败返回空 Map）。 */
    public java.util.Map<String, String> getMappings() {
        return com.dbboys.service.migration.MigrationTypeMapping.fromJson(mappingsJson.get());
    }

    public void setMappings(java.util.Map<String, String> mappings) {
        setMappingsJson(com.dbboys.service.migration.MigrationTypeMapping.toJson(mappings));
    }

    public String getExcludedMappingTypesJson() { return excludedMappingTypesJson.get(); }
    public void setExcludedMappingTypesJson(String json) {
        excludedMappingTypesJson.set(json == null || json.isBlank() ? "[]" : json);
    }

    public java.util.Set<String> getExcludedMappingTypes() {
        java.util.LinkedHashSet<String> result = new java.util.LinkedHashSet<>();
        try {
            org.json.JSONArray array = new org.json.JSONArray(getExcludedMappingTypesJson());
            for (int i = 0; i < array.length(); i++) {
                String value = array.optString(i, "");
                if (!value.isBlank()) {
                    result.add(value.trim());
                }
            }
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            // Corrupt task data degrades to no exclusions.
        }
        return result;
    }

    public void setExcludedMappingTypes(java.util.Set<String> types) {
        org.json.JSONArray array = new org.json.JSONArray();
        if (types != null) {
            for (String type : types) {
                if (type != null && !type.isBlank()) {
                    array.put(type.trim());
                }
            }
        }
        setExcludedMappingTypesJson(array.toString());
    }

    /**
     * True only when the user explicitly cleared the type mapping list.
     * Leaving the default mapping rows untouched keeps default type mapping.
     */
    public boolean isSkipTypeMapping() { return skipTypeMapping.get(); }
    public BooleanProperty skipTypeMappingProperty() { return skipTypeMapping; }
    public void setSkipTypeMapping(boolean skipTypeMapping) {
        this.skipTypeMapping.set(skipTypeMapping);
    }

    // --- info ---
    public String getInfo() { return info.get(); }
    public StringProperty infoProperty() { return info; }
    public void setInfo(String info) { this.info.set(info); }

    // --- 最近运行结果（持久化） ---
    public String getLastStartTime() { return lastStartTime.get(); }
    public StringProperty lastStartTimeProperty() { return lastStartTime; }
    public void setLastStartTime(String lastStartTime) { this.lastStartTime.set(lastStartTime); }

    public String getLastEndTime() { return lastEndTime.get(); }
    public StringProperty lastEndTimeProperty() { return lastEndTime; }
    public void setLastEndTime(String lastEndTime) { this.lastEndTime.set(lastEndTime); }

    public String getRunCountsJson() { return runCountsJson.get(); }
    public StringProperty runCountsJsonProperty() { return runCountsJson; }
    public void setRunCountsJson(String runCountsJson) { this.runCountsJson.set(runCountsJson); }

    /** 保存任务配置时写入各类型对象总数，复用 c_run_counts 字段中的 OBJECT_TOTALS 键。 */
    public void setObjectTotals(java.util.Map<MigrationObjectRef.Kind, Integer> totals) {
        org.json.JSONObject root = parseObject(runCountsJson.get());
        org.json.JSONObject saved = new org.json.JSONObject();
        if (totals != null) {
            for (java.util.Map.Entry<MigrationObjectRef.Kind, Integer> entry : totals.entrySet()) {
                if (entry.getKey() != null) {
                    saved.put(entry.getKey().name(), Math.max(0,
                            entry.getValue() == null ? 0 : entry.getValue()));
                }
            }
        }
        root.put(OBJECT_TOTALS_KEY, saved);
        setRunCountsJson(root.toString());
    }

    /** 配置时保存的类型总数；没有保存记录返回 -1。 */
    public int getObjectTotal(MigrationObjectRef.Kind kind) {
        if (kind == null) {
            return -1;
        }
        org.json.JSONObject saved = parseObject(runCountsJson.get())
                .optJSONObject(OBJECT_TOTALS_KEY);
        return saved == null || !saved.has(kind.name())
                ? -1 : Math.max(0, saved.optInt(kind.name(), 0));
    }

    /** 运行结果落库时保留配置阶段保存的 OBJECT_TOTALS。 */
    public static String preserveObjectTotals(String runCountsJson, String previousJson) {
        org.json.JSONObject current = parseObject(runCountsJson);
        org.json.JSONObject previous = parseObject(previousJson);
        if (previous.has(OBJECT_TOTALS_KEY)) {
            current.put(OBJECT_TOTALS_KEY, previous.get(OBJECT_TOTALS_KEY));
        }
        return current.toString();
    }

    /** 重置最近运行结果，仅保留任务配置阶段保存的对象总数。 */
    public static String objectTotalsOnly(String runCountsJson) {
        org.json.JSONObject previous = parseObject(runCountsJson);
        org.json.JSONObject result = new org.json.JSONObject();
        if (previous.has(OBJECT_TOTALS_KEY)) {
            result.put(OBJECT_TOTALS_KEY, previous.get(OBJECT_TOTALS_KEY));
        }
        return result.toString();
    }

    private static org.json.JSONObject parseObject(String json) {
        if (json == null || json.isBlank()) {
            return new org.json.JSONObject();
        }
        try {
            return new org.json.JSONObject(json);
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            return new org.json.JSONObject();
        }
    }

    /** 编码按类型成功/失败计数：key=Kind 名或 TOTAL，value=[成功数,失败数]。 */
    public static String encodeRunCounts(java.util.Map<String, long[]> counts) {
        org.json.JSONObject root = new org.json.JSONObject();
        for (java.util.Map.Entry<String, long[]> entry : counts.entrySet()) {
            org.json.JSONObject obj = new org.json.JSONObject();
            obj.put("s", entry.getValue()[0]);
            obj.put("f", entry.getValue()[1]);
            root.put(entry.getKey(), obj);
        }
        return root.toString();
    }

    /** 从 runCountsJson 取总数：[总成功, 总失败]；无记录返回 [0,0]。 */
    public static long[] totalRunCounts(String runCountsJson) {
        long[] totals = {0, 0};
        if (runCountsJson == null || runCountsJson.isBlank()) {
            return totals;
        }
        try {
            org.json.JSONObject total = new org.json.JSONObject(runCountsJson).optJSONObject("TOTAL");
            if (total != null) {
                totals[0] = total.optLong("s", 0);
                totals[1] = total.optLong("f", 0);
            }
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
        }
        return totals;
    }

    // --- 运行状态（瞬时） ---
    public RunState getRunState() { return runState.get(); }
    public ObjectProperty<RunState> runStateProperty() { return runState; }
    public void setRunState(RunState state) { this.runState.set(state); }
    public boolean isRunning() { return runState.get() == RunState.RUNNING; }

    /** 最近一次运行的日志行（仅内存，随会话结束丢失）。 */
    public List<String> getLastRunLog() { return lastRunLog; }

    /** 明细行列表（瞬时，FX 线程更新）：明细中央 tab 的 TableView 直接绑定。 */
    public javafx.collections.ObservableList<MigrationRunItem> getRunItems() { return runItems; }

    public javafx.concurrent.Task<?> getRunningTask() { return runningTask; }
    public void setRunningTask(javafx.concurrent.Task<?> runningTask) { this.runningTask = runningTask; }

    // --- 最近运行结果（瞬时） ---
    public RunResult getLastRunResult() { return lastRunResult.get(); }
    public ObjectProperty<RunResult> lastRunResultProperty() { return lastRunResult; }
    public void setLastRunResult(RunResult result) { this.lastRunResult.set(result); }

    @Override
    public String toString() {
        return getName();
    }
}
