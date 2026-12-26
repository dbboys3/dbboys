package com.dbboys.model;

import javafx.beans.property.LongProperty;
import javafx.beans.property.DoubleProperty;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.beans.property.SimpleLongProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;

/**
 * 迁移任务明细行（瞬时不落库）：一个待迁移对象在一次运行中的状态记录，
 * 供任务明细中央 tab 的 TableView 直接绑定。
 */
public class MigrationRunItem {

    public enum Status { PENDING, RUNNING, SUCCESS, FAILED, CANCELLED }

    private final ObjectProperty<MigrationObjectRef.Kind> kind = new SimpleObjectProperty<>();
    private final StringProperty name = new SimpleStringProperty();
    /** 行对应的完整对象引用；用于启动时直接复用已生成的明细列表。 */
    private transient MigrationObjectRef objectRef;
    private final ObjectProperty<Status> status = new SimpleObjectProperty<>(Status.PENDING);
    private final StringProperty startTime = new SimpleStringProperty("");
    private final StringProperty endTime = new SimpleStringProperty("");
    /** 耗时（毫秒，-1 未知/未开始）。 */
    private final LongProperty durationMillis = new SimpleLongProperty(-1);
    /** 进度（百分比 0-100，-1 未知）。 */
    private final DoubleProperty progress = new SimpleDoubleProperty(-1);
    /** 行数=源表行数（-1 未知，复制开始时统计）；由 runner/明细 tab 在 FX 线程维护。 */
    private final LongProperty rows = new SimpleLongProperty(-1);
    /** 迁移行数=实际复制行数（-1 未知/未复制）；运行中每秒刷新，完成时写终值。 */
    private final LongProperty migratedRows = new SimpleLongProperty(-1);
    private final StringProperty errorMessage = new SimpleStringProperty("");
    /** 实时源表行数（工作线程写、FX 每秒读；-1 未知）。 */
    private volatile long sourceRowsLive = -1;
    /** 实时已复制行数（工作线程写、FX 每秒读；-1 未知）。 */
    private volatile long copiedRowsLive = -1;

    public MigrationRunItem(MigrationObjectRef.Kind kind, String name) {
        this.kind.set(kind);
        this.name.set(name);
    }

    public MigrationRunItem(MigrationObjectRef objectRef) {
        this(objectRef == null ? null : objectRef.kind(),
                objectRef == null ? null : objectRef.name());
        this.objectRef = objectRef;
    }

    // --- kind ---
    public MigrationObjectRef.Kind getKind() { return kind.get(); }
    public ObjectProperty<MigrationObjectRef.Kind> kindProperty() { return kind; }
    public void setKind(MigrationObjectRef.Kind kind) { this.kind.set(kind); }

    // --- name ---
    public String getName() { return name.get(); }
    public StringProperty nameProperty() { return name; }
    public void setName(String name) { this.name.set(name); }

    public MigrationObjectRef getObjectRef() { return objectRef; }
    public void setObjectRef(MigrationObjectRef objectRef) { this.objectRef = objectRef; }

    /** 本次运行该表是否启用脱敏（快照随运行明细持久化）。 */
    private boolean mask;
    public boolean isMask() { return mask; }
    public void setMask(boolean mask) { this.mask = mask; }

    // --- status ---
    public Status getStatus() { return status.get(); }
    public ObjectProperty<Status> statusProperty() { return status; }
    public void setStatus(Status status) { this.status.set(status); }

    // --- startTime ---
    public String getStartTime() { return startTime.get(); }
    public StringProperty startTimeProperty() { return startTime; }
    public void setStartTime(String startTime) { this.startTime.set(startTime); }

    // --- endTime ---
    public String getEndTime() { return endTime.get(); }
    public StringProperty endTimeProperty() { return endTime; }
    public void setEndTime(String endTime) { this.endTime.set(endTime); }

    // --- durationMillis ---
    public long getDurationMillis() { return durationMillis.get(); }
    public LongProperty durationMillisProperty() { return durationMillis; }
    public void setDurationMillis(long durationMillis) { this.durationMillis.set(durationMillis); }

    // --- progress ---
    public double getProgress() { return progress.get(); }
    public DoubleProperty progressProperty() { return progress; }
    public void setProgress(double progress) { this.progress.set(progress); }

    // --- rows ---
    public long getRows() { return rows.get(); }
    public LongProperty rowsProperty() { return rows; }
    public void setRows(long rows) { this.rows.set(rows); }

    // --- migratedRows ---
    public long getMigratedRows() { return migratedRows.get(); }
    public LongProperty migratedRowsProperty() { return migratedRows; }
    public void setMigratedRows(long migratedRows) { this.migratedRows.set(migratedRows); }

    // --- 实时进度（volatile 字段，工作线程写、FX 线程读） ---
    public long getSourceRowsLive() { return sourceRowsLive; }
    public void setSourceRowsLive(long sourceRowsLive) { this.sourceRowsLive = sourceRowsLive; }
    public long getCopiedRowsLive() { return copiedRowsLive; }
    public void setCopiedRowsLive(long copiedRowsLive) { this.copiedRowsLive = copiedRowsLive; }

    // --- errorMessage ---
    public String getErrorMessage() { return errorMessage.get(); }
    public StringProperty errorMessageProperty() { return errorMessage; }
    public void setErrorMessage(String errorMessage) { this.errorMessage.set(errorMessage); }

    // --- speed（复制速度，行/秒，-1 未知；由 runner 计算写入，展示格式化在明细 tab 按当前语言进行） ---
    private final LongProperty speed = new SimpleLongProperty(-1);
    public long getSpeed() { return speed.get(); }
    public LongProperty speedProperty() { return speed; }
    public void setSpeed(long speed) { this.speed.set(speed); }

    // --- errorSql（出错时正在执行的 SQL，瞬时；双击错误列弹出详情用） ---
    private final StringProperty errorSql = new SimpleStringProperty("");
    public String getErrorSql() { return errorSql.get(); }
    public StringProperty errorSqlProperty() { return errorSql; }
    public void setErrorSql(String errorSql) { this.errorSql.set(errorSql); }

    // --- errorCode（数据库错误号：vendor code 或 SQLState，瞬时） ---
    private final StringProperty errorCode = new SimpleStringProperty("");
    public String getErrorCode() { return errorCode.get(); }
    public StringProperty errorCodeProperty() { return errorCode; }
    public void setErrorCode(String errorCode) { this.errorCode.set(errorCode); }

    /** 校验展示状态（独立于迁移 status：NONE 时状态列显示原迁移状态；不写 SQLite 状态列）。 */
    public enum VerifyState { NONE, VERIFYING, PASSED, FAILED }

    private final javafx.beans.property.ObjectProperty<VerifyState> verifyState =
            new javafx.beans.property.SimpleObjectProperty<>(VerifyState.NONE);
    public VerifyState getVerifyState() { return verifyState.get(); }
    public javafx.beans.property.ObjectProperty<VerifyState> verifyStateProperty() { return verifyState; }
    public void setVerifyState(VerifyState state) {
        verifyState.set(state == null ? VerifyState.NONE : state);
    }

    /** 校验明细（源/目标行数、摘要值或失败原因；仅内存，悬停 tooltip 展示）。 */
    private transient String verifyDetail = "";
    public String getVerifyDetail() { return verifyDetail; }
    public void setVerifyDetail(String verifyDetail) { this.verifyDetail = verifyDetail == null ? "" : verifyDetail; }

    // --- checksum（数据校验结果摘要，持久化 c_checksum） ---
    private final StringProperty checksum = new SimpleStringProperty("");
    public String getChecksum() { return checksum.get(); }
    public StringProperty checksumProperty() { return checksum; }
    public void setChecksum(String checksum) { this.checksum.set(checksum); }

    // --- 起止时刻毫秒（瞬时不落库；速度计算用，0=未知） ---
    private transient long startMillis;
    private transient long endMillis;
    public long getStartMillis() { return startMillis; }
    public void setStartMillis(long startMillis) { this.startMillis = startMillis; }
    public long getEndMillis() { return endMillis; }
    public void setEndMillis(long endMillis) { this.endMillis = endMillis; }
}
