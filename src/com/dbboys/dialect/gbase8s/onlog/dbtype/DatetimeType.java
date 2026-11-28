package com.dbboys.dialect.gbase8s.onlog.dbtype;

import java.util.HashMap;
import java.util.Map;

/**
 * 包含datetime 和 interval
 */
public class DatetimeType implements DbType{
    public static int LENGTH = -1;

    public static int getLength(){
        return LENGTH;
    };

    public static int getLength(String str){
        // str 是datetime的格式定义，如：year to second
        String[] t = str.toLowerCase().split("\\s+");
        return (dt.get(t[2].trim()) - dt.get(t[0].trim()) + 4)/2;
    }

    public static String toString(String str){
        return toString(str,"year to second");
    }

    public static String toString(String str, String typedef){
        String temp = "";
        //String[] type = typedef.toLowerCase().split("\\s+");
        // 以每字节分割字符串
        String[] split = {"","-","-"," ",":",":",".","","","X"};
        String head2 = str.substring(0,2).toLowerCase();
        // null
        if("00".equals(head2)) {
            return "";
        // 两位年，应对应XX>69指19,否则20
        }else if("c6".equals(head2)){
            temp = (Integer.valueOf(str.substring(2,4),16) >69)?"13":"14";
            str = "c6" + temp + str.substring(2);
            temp = "";
        }
        int len = str.length();
        //int len = dt.get(type[2].trim());
        int i = st.get(head2);

        for(int j=2;j<len;j+=2) {
            temp += String.format("%02d",Integer.valueOf(str.substring(j,j+2),16));
            if(j < len - 2) {
                temp += split[i++];
            }
        }

        String yd[] = temp.split("\\.");
        String ft[] = typedef.split("\\s+");
        if(yd.length == 2 && ft[2].equals("fraction(5)")) {
            str = yd[0] + "." + yd[1].substring(0, 5);
        } else if(yd.length == 2 && ft[2].equals("fraction(3)")) {
            str = yd[0] + "." + yd[1].substring(0, 3);
        } else if(yd.length == 2 && ft[2].equals("fraction(1)")){
            str = yd[0] + "." + yd[1].substring(0, 1);
        // 仅用月日
        } else if(yd.length == 1 && yd[0].length() == 6) {
            str = yd[0].substring(0, 5);
        } else {
            i = temp.indexOf("X");
            if (i>0){
                str = temp.substring(0,i);
            } else {
                str = temp;
            }
        }
        return str;
    };

    // 字符串开头的日期时间类型
    private static final Map<String, Integer> st = new HashMap<>();
    static {
        st.put("c7",0);  // 4位年，2字节
        st.put("c6",0);  // 2位年  1字节，需要前补00或者13
        st.put("c5",2);  // 2位月
        st.put("c4",3);  // 日
        st.put("c3",4);  // 时
        st.put("c2",5);  // 分
        st.put("c1",6);  // 秒
    }

    // datetime的first和last对应的长度 c7 14 18 01 05 0c 22 38 0c 22 32
    // 注：这里的含义跟first_qualifier/last_qualifier没有关系
    private static final Map<String, Integer> dt = new HashMap<>();
    static {
        dt.put("year",0);
        dt.put("month",4);
        dt.put("day",6);
        dt.put("hour",8);
        dt.put("minute",10);
        dt.put("second",12);
        dt.put("fraction(1)",14);
        dt.put("fraction(2)",14);
        dt.put("fraction(3)",16);
        dt.put("fraction(4)",16);
        dt.put("fraction(5)",18);
    }
}
