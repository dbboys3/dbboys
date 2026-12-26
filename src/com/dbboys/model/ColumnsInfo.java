package com.dbboys.model;

import javafx.beans.property.BooleanProperty;
import javafx.beans.property.IntegerProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleIntegerProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;

public class ColumnsInfo {
    private IntegerProperty tabId;
    private IntegerProperty colNo;
    private StringProperty colName;
    private StringProperty colType;
    private IntegerProperty colLength;
    private IntegerProperty typeP;
    private IntegerProperty typeS;
    private BooleanProperty isNullable;
    private BooleanProperty isPK;
    private StringProperty colDefType;
    private StringProperty colDef;
    private StringProperty colComm;
    private BooleanProperty isAutoincrement;
    private BooleanProperty onUpdateCurrentTimestamp;
    private StringProperty generationExpression;
    private BooleanProperty generatedColumn;
    private StringProperty generationStorage;
    private StringProperty colCollate;

    public ColumnsInfo() {
        this.tabId = new SimpleIntegerProperty();
        this.colNo = new SimpleIntegerProperty();
        this.colName = new SimpleStringProperty();
        this.colType = new SimpleStringProperty();
        this.colLength = new SimpleIntegerProperty();
        this.typeP = new SimpleIntegerProperty();
        this.typeS = new SimpleIntegerProperty();
        this.isNullable = new SimpleBooleanProperty();
        // 未使用该字段来判断是否为主键，而是使用 PrimaryKeyInfo
        this.isPK = new SimpleBooleanProperty();
        this.colDefType = new SimpleStringProperty();
        this.colDef = new SimpleStringProperty();
        this.colComm = new SimpleStringProperty();
        this.isAutoincrement = new SimpleBooleanProperty();
        this.onUpdateCurrentTimestamp = new SimpleBooleanProperty();
        this.generationExpression = new SimpleStringProperty("");
        this.generatedColumn = new SimpleBooleanProperty(false);
        this.generationStorage = new SimpleStringProperty("");
        this.colCollate = new SimpleStringProperty();
    }

    public int getTabId() {
        return tabId.get();
    }
    
    public IntegerProperty tabIdProperty() {
        return tabId;
    }

    public void setTabId(int tabId) {
        this.tabId.set(tabId);
    }

    public int getColNo() {
        return colNo.get();
    }

    public IntegerProperty colNoProperty() {
        return colNo;
    }

    public void setColNo(int colNo) {
        this.colNo.set(colNo);
    }

    public String getColName() {
        return colName.get();
    }

    public StringProperty colNameProperty() {
        return colName;
    }

    public void setColName(String colName) {
        this.colName.set(colName);
    }

    public String getColType() {
        return colType.get();
    }

    public StringProperty colTypeProperty() {
        return colType;
    }

    public void setColType(String colType) {
        this.colType.set(colType);
    }

    public int getColLength() {
        return colLength.get();
    }

    public IntegerProperty colLengthProperty() {
        return colLength;
    }

    public void setColLength(int colLength) {
        this.colLength.set(colLength);
    }

    /**
     * 设置TypeP和TypeS
     * @param colLength
     * @param colType
     */
    public void setColTypePS(int colLength,String colType,int dbVersion){
        // this.colLength.set(colLength);
        this.typeP.set(getPrecision(colType,colLength,dbVersion));
        switch (colType) {
            case "DECIMAL":
            case "MONEY":
                // GBase/Informix 用低字节 255 表示"未指定小数位"，归一为 0，避免转成 DECIMAL(p,255)
                int scale = colLength % 256;
                this.typeS.set(scale == 255 ? 0 : scale);
                break;
            case "VARCHAR":
            case "NVARCHAR":
            case "VARCHAR2":
            case "NVARCHAR2":
                this.typeS.set(colLength/65536);
                break;
            default:
                break;
        }
    }

    public int getTypeP() {
        return typeP.get();
    }

    public IntegerProperty typePProperty() {
        return typeP;
    }

    public void setTypeP(int typeP) {
        this.typeP.set(typeP);
    }

    public int getTypeS() {
        return typeS.get();
    }

    public IntegerProperty typeSProperty() {
        return typeS;
    }

    public void setTypeS(int typeS) {
        this.typeS.set(typeS);
    }

    public boolean isIsNullable() {
        return isNullable.get();
    }

    public BooleanProperty isNullableProperty() {
        return isNullable;
    }

    public void setIsNullable(boolean isNullable) {
        this.isNullable.set(isNullable);
    }

    public boolean isIsPK() {
        return isPK.get();
    }

    public BooleanProperty isPKProperty() {
        return isPK;
    }

    public void setIsPK(boolean isPK) {
        this.isPK.set(isPK);
    }

    public String getColDefType() {
        return colDefType.get();
    }

    public StringProperty colDefTypeProperty() {
        return colDefType;
    }

    public void setColDefType(String colDefType) {
        this.colDefType.set(colDefType);
    }

    // 修复默认值current year to second的显示 2026-04-02
    public String getColDef() {
        String def = colDef.get();
        if (def != null && def.startsWith("current")){
            String type = colType.get();
            // MySQL模式下DATETIME/TIMESTAMP不带"year to second"后缀，默认值应为CURRENT_TIMESTAMP
            if ("DATETIME".equals(type) || "TIMESTAMP".equals(type)) {
                return "CURRENT_TIMESTAMP";
            }
            if ("DATE".equals(type)) {
                return "CURRENT_DATE";
            }
            if (type != null) {
                return type.replace("DATETIME", "CURRENT");
            }
        }
        return def;
    }

    /** Raw default/expression text as stored in the GBase system catalog. */
    public String getRawColDef() {
        return colDef.get();
    }

    public StringProperty colDefProperty() {
        return colDef;
    }

    public void setColDef(String colDef) {
        this.colDef.set(colDef);
    }

    public String getColComm() {
        return colComm.get();
    }

    public StringProperty colCommProperty() {
        return colComm;
    }

    public void setColComm(String colComm) {
        this.colComm.set(colComm);
    }

    public boolean isIsAutoincrement() {
        return isAutoincrement.get();
    }

    public BooleanProperty isAutoincrementProperty() {
        return isAutoincrement;
    }

    public void setIsAutoincrement(boolean isAutoincrement) {
        this.isAutoincrement.set(isAutoincrement);
    }

    public boolean isOnUpdateCurrentTimestamp() {
        return onUpdateCurrentTimestamp.get();
    }

    public BooleanProperty onUpdateCurrentTimestampProperty() {
        return onUpdateCurrentTimestamp;
    }

    public void setOnUpdateCurrentTimestamp(boolean onUpdateCurrentTimestamp) {
        this.onUpdateCurrentTimestamp.set(onUpdateCurrentTimestamp);
    }

    public String getGenerationExpression() {
        return generationExpression.get();
    }

    public StringProperty generationExpressionProperty() {
        return generationExpression;
    }

    public void setGenerationExpression(String generationExpression) {
        this.generationExpression.set(generationExpression == null ? "" : generationExpression);
    }

    public boolean isGeneratedColumn() {
        return generatedColumn.get();
    }

    public BooleanProperty generatedColumnProperty() {
        return generatedColumn;
    }

    public void setGeneratedColumn(boolean generatedColumn) {
        this.generatedColumn.set(generatedColumn);
    }

    public String getGenerationStorage() {
        return generationStorage.get();
    }

    public StringProperty generationStorageProperty() {
        return generationStorage;
    }

    public void setGenerationStorage(String generationStorage) {
        this.generationStorage.set(generationStorage == null ? "" : generationStorage);
    }

    public String getColCollate() {
        return colCollate.get();
    }

    public StringProperty colCollateProperty(){
        return colCollate;
    }

    public void setColCollate(String colCollate){
        this.colCollate.set(colCollate);
    }

    @Override
    public String toString() {
        return "ColNo: " + this.colNo.get() + "\n" +
                "ColName: " + this.colName.get() + "\n" +
                "ColType: " + this.colType.get() + "\n" +
                "ColLength: " + this.colLength.get() + "\n" +
                "TypeP: " + this.typeP.get() + "\n" +
                "TypeS: " + this.typeS.get() + "\n" +
                "isNullable: " + this.isNullable.get() + "\n" +
                "isPK: " + this.isPK.get() + "\n" +
                "ColDefType: " + this.colDefType.get() + "\n" +
                "ColDef: " + this.colDef.get() + "\n" +
                "ColComm: " + this.colComm.get() + "\n" +
                "isAutoincrement: " + this.isAutoincrement.get() + "\n\n";
    }

    /**
     * 获取Precision，改写成switch方式。。  需补充及测试
     * @param coltype
     * @param collength
     * @return
     */
    private static int getPrecision(String coltype, int collength, int dbver){
        int myp = 0;
        switch (coltype) {
            case "DECIMAL":
            case "MONEY":
            case "BIT":
                myp=collength/256;
                break;
            case "FLOAT":
            case "SMALLFLOAT":
                myp=2;
            case "VARCHAR": 
            case "NVARCHAR": 
            case "VARCHAR2":
            case "NVARCHAR2":
            case "LVARCHAR":
            case "RAW":
                if (dbver > 30000) {
                    if(collength > 0){
                        myp = collength%65536;
                    } else {
                        myp = Long.valueOf((collength + 4294967296L) % 65536).intValue();
                    }
                } else {
                    if(collength > 0){
                        myp=collength%256;
                    } else {
                        myp = (collength + 65536) % 256;
                    }
                }
                break;
            default:
                myp=collength;
                break;
        }
        return myp;
    }
}
