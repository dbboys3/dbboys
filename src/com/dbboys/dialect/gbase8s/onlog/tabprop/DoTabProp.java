package com.dbboys.dialect.gbase8s.onlog.tabprop;

import com.dbboys.dialect.gbase8s.onlog.dbtype.*;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


public class DoTabProp {
    private static final Logger log = LogManager.getLogger(DoTabProp.class);

    /**
     * 功能：从文件中获取表字段类型及附加属性，增加最大行长
     * @param filePath 源文件路径
     * @return ArrayList, 使用类TabProp
     * @author liaosnet@gbasedbt.com 2024-01-09
     */
    public static ArrayList<TabProp> readTabPropByLines(String filePath, Boolean support32k) {
        File file = new File(filePath);
        BufferedReader reader = null;
        ArrayList<TabProp> tablist = new ArrayList<TabProp>();
        try {
            reader = new BufferedReader(new FileReader(file));
            String tempString = null;
            Integer maxrowlen = 0;
            while ((tempString = reader.readLine()) != null) {
                String mytemp[] = tempString.toLowerCase().split("\\s+");
                String coltemp = "";
                for(int j = 1; j < mytemp.length; j++) {
                    coltemp += mytemp[j] + " ";
                }
                TabProp tabProp = new TabProp();
                tabProp.colname = mytemp[0];
                tabProp.coltype = ColType(mytemp[1]);                       // 数据类型与DataType对应
                tabProp.colprop = ColProp(tabProp.coltype, coltemp);
                if ("varchar".equals(tabProp.coltype)) {
                    maxrowlen = maxrowlen + ((support32k ? 2 : 1) + Integer.valueOf(tabProp.colprop));
                } else if ("lvarchar".equals(tabProp.coltype) || "raw".equals(tabProp.coltype)) {
                    maxrowlen = maxrowlen + 3 + Integer.valueOf(tabProp.colprop);
                } else if ("text".equals(tabProp.coltype)) {
                    maxrowlen = maxrowlen + TextType.getLength(maxrowlen);
                } else {
                    maxrowlen = maxrowlen + DoTabProp.ColLength(tabProp.coltype, tabProp.colprop, maxrowlen);
                }
                tabProp.colmaxlen = maxrowlen;

                tablist.add(tabProp);
            }
            reader.close();
        } catch (Exception e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            e.printStackTrace();
        } finally {
            if (reader != null) {
                try {
                    reader.close();
                } catch (IOException e1) {
                    log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", e1);
                }
            }
        }

        return tablist;
    }

    /**
     * 功能：字段类型附加属性处理：
     * @param coltype
     * @param coltemp
     * @return
     */
    private static String ColProp(String coltype, String coltemp) {
        String tmpstr = "";
        if ("char".equals(coltype) || "lvarchar".equals(coltype) || "decimal".equals(coltype)
                || "varchar".equals(coltype) || "text".equals(coltype) || "raw".equals(coltype)) {
            if (coltemp.indexOf("(") > 0) {
                tmpstr = coltemp.substring(coltemp.indexOf("(") + 1, coltemp.indexOf(")"));
            }
        } else if (coltype.equals("datetime") ) {
            String mytemp[] = coltemp.split("\\s+");
            tmpstr = mytemp[1] + " to " + mytemp[3];
        } else if (coltype.equals("timestamptz")){
            if (coltemp.indexOf("(") > 0) {
                tmpstr = coltemp.substring(coltemp.indexOf("(") + 1, coltemp.indexOf(")"));
                switch (tmpstr){
                    case "0":
                        tmpstr = "year to second";         break;
                    case "1":
                        tmpstr = "year to fraction(1)";    break;
                    case "2":
                        tmpstr = "year to fraction(2)";    break;
                    case "3":
                        tmpstr = "year to fraction(3)";    break;
                    case "4":
                        tmpstr = "year to fraction(4)";    break;
                    default:
                        tmpstr = "year to fraction(5)";
                }
            } else {
                tmpstr = "year to second";
            }

        }
        return tmpstr;
    }

    /**
     * 功能：将输入的字段类型转换成可认别的内部类型，如bigint/bigserial均对应为bigint
     * @param str
     * @return string
     * @author liaosnet@gbasedbt.com 2024-01-09
     */
    private static String ColType(String str) {
        String tmpstr = "";
        if ( str.indexOf("bigint") == 0 || str.indexOf("bigserial") == 0 ){
            tmpstr = "bigint";
        } else if ( str.indexOf("int8") == 0 || str.indexOf("serial8") == 0){
            tmpstr = "int8";
        } else if ( str.indexOf("char") ==  0 || str.indexOf("nchar") == 0 ){
            tmpstr = "char";
        } else if ( str.indexOf("datetime") == 0 || str.indexOf("interval") == 0 ){
            tmpstr = "datetime";
        } else if ( str.indexOf("date") == 0 ){
            tmpstr = "date";
        } else if ( str.indexOf("int") == 0 || str.indexOf("serial") == 0 || str.indexOf("integer") == 0 ){
            tmpstr = "int";
        } else if ( str.indexOf("varchar") == 0 || str.indexOf("nvarchar") == 0 ){
            tmpstr = "varchar";
        } else if ( str.indexOf("text") == 0 || str.indexOf("byte") == 0 ){
            tmpstr = "text";
        } else if ( str.indexOf("blob") == 0 || str.indexOf("clob") == 0 ) {
            tmpstr = "clob";
        } else if ( str.indexOf("lvarchar") == 0 ) {
            tmpstr = "lvarchar";
        } else if ( str.indexOf("raw") == 0) {
            tmpstr = "raw";
        } else if ( str.indexOf("timestamp") == 0) {
            tmpstr = "timestamptz";
        } else {
            tmpstr = "NA";
        }
        return tmpstr;
    }

    /**
     * 功能：数据类型转换为长度包装一层
     * 注意：可变成字符型varchar/lvarchar需要从原始数据中读取长度，不适用该函数
     * @param coltype 原始16进制字符串
     * @param colprop 字段附加属性
     * @return integer
     * @author liaosnet@gbasedbt.com 2024-01-09
     */
    public static int ColLength(String coltype, String colprop, int maxrowlen) {
        int len = 0;
        if ("".equals(colprop) || colprop == null) {
            if ("text".equals(coltype)) {
                // 大对象/智能大对象根据maxrowlen计算长度
                len = TextType.getLength(maxrowlen);
            } else if ("clob".equals(coltype)) {
                len = ClobType.getLength(maxrowlen);
            }else {
                len = staitcLength.get(coltype);
            }
        } else {
            if("char".equals(coltype)) {
                len = CharType.getLength(colprop);
            } else if ("datetime".equals(coltype)) {
                len = DatetimeType.getLength(colprop);
            } else if ("timestamptz".equals(coltype)) {
                len = TimestampTZ.getLength(colprop);
            } else if ("decimal".equals(coltype)) {
                len = DecimalType.getLength(colprop);
            } else if ("text".equals(coltype) ) {
                // 大对象/智能大对象中指定长度
                len = TextType.getLength(maxrowlen);
            } else {
                len = 0;
            }
        }
        return len;
    }

    private static final Map<String, Integer> staitcLength = new HashMap<>();
    static {
        staitcLength.put("bigint",   8); staitcLength.put("float",    8);
        staitcLength.put("int8",    10); staitcLength.put("date",     4);
        staitcLength.put("int",      4); staitcLength.put("smallint", 2);
        staitcLength.put("boolean",  2);
    }

    /**
     * 功能：数据类型转换字符串 包装一层
     * 修改：增加rowid映射， liaosnet@gbasedbt.com 2024-01-09
     * @param coltype 字段类型
     * @param str 原始16进制字符串
     * @param charset 字符集类型
     * @param colprop 字段附加属性
     * @param support32k varchar支持超过32K限制标识
     * @return string
     */
    public static String  Col2String(String coltype, String str, String charset, String colprop, Boolean support32k) {

        String tmpstr = "";
        switch (coltype){
            case "bigint":
                tmpstr = BigIntType.toString(str);                      break;
            case "int8":
                tmpstr = Int8Type.toString(str);                        break;
            case "char":
                tmpstr = CharType.toString(str, charset);               break;
            case "datetime":
                tmpstr = DatetimeType.toString(str,colprop);            break;
            case "timestamptz":
                tmpstr = TimestampTZ.toString(str,colprop);             break;
            case "date":
                tmpstr = DateType.toString(str);                        break;
            case "decimal":
                tmpstr = DecimalType.toString(str,colprop);             break;
            case "float":
                tmpstr = FloatType.toString(str);                       break;
            case "int":
                tmpstr = IntType.toString(str);                         break;
            case "lvarchar":
                tmpstr = LvarcharType.toString(str, charset);           break;
            case "raw":
                tmpstr = RawType.toString(str);                         break;
            case "smallint":
                tmpstr = SmallIntType.toString(str);                    break;
            case "smallfloat":
                tmpstr = SmallFloatType.toString(str);                  break;
            case "varchar":
                tmpstr = VarcharType.toString(str,support32k,charset);  break;
            case "boolean":
                tmpstr = BooleanType.toString(str);                     break;
            case "text":
                tmpstr = TextType.toString(str,charset);                break;
            default:
                tmpstr = "NA";
        }
        return tmpstr;
    }

}

