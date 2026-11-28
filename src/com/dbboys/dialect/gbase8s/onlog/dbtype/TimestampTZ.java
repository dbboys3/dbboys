package com.dbboys.dialect.gbase8s.onlog.dbtype;

/**
 * 参考datetime 类型
 * 2024-09-12 01:02:03[.45678] +08:00
 */
public class TimestampTZ implements DbType {

    public static int LENGTH = -1;

    public static int getLength(){
        return LENGTH;
    };

    public static int getLength(String str){
        // str 是ColProp
        int len = 13;
        switch (str){
            case "year to second":
                len = 10;           break;
            case "year to fraction(1)":
            case "year to fraction(2)":
                len = 11;           break;
            case "year to fraction(3)":
            case "year to fraction(4)":
                len = 12;           break;
            default:
                len = 13;
        }
        return len;
    }

    public static String toString(String str, String typedef){
        String tmpstr = "";
        tmpstr = DatetimeType.toString(str.substring(0,str.length()-4), getDatetimeType(typedef))
                + getTz(str.substring(str.length()-4));
        return tmpstr;
    }

    public static String getDatetimeType(String str){
        String[] t = str.toLowerCase().split("\\s+");
        String dttype;
        switch (t[0]){
            case "timestamp(0)" :
            case "timestmp" :
                dttype = "year to second"; break;
            case "timestamp(1)":
                dttype = "year to fraction(1)"; break;
            case "timestamp(2)":
                dttype = "year to fraction(2)"; break;
            case "timestamp(3)":
                dttype = "year to fraction(3)"; break;
            case "timestamp(4)":
                dttype = "year to fraction(4)"; break;
            default:
                dttype = "year to fraction(5)";
        }
        return dttype;
    }

    /**
     * 返回time zone， +08:00  ( 08  00)
     * @param str
     * @return
     */
    public static String getTz(String str){
        String tmptz;
        int hh = Integer.valueOf(str.substring(0,2),16);
        int mm = Integer.valueOf(str.substring(2,4),16);
        tmptz = (hh > 32)?" -":" +";
        tmptz = String.format("%s%02d:%02d",tmptz,(hh > 32)?(hh-32):hh,mm);
        return tmptz;
    }
}
