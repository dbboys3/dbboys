package com.dbboys.dialect.gbase8s.onlog.dbtype;

import com.dbboys.dialect.gbase8s.onlog.func.Func;

/*
 *  包含decimal(p,s)及decimal(p)
 */
public class DecimalType implements DbType {
    public static int LENGTH = -1;

    public static int getLength(){
        return LENGTH;
    };

    /**
     * 功能：获取decimal(p,s)类型的长度,若s为奇数时(p+4)/2向下取整，s为偶数时(p+3)/2向下取整 decimal(12.6) - > 7, decimal(12,5) -> 8
     *      如果是decimal(p)类型，长度为(p+4)/2向下取整
     * @param ps decimal(p,s) 中的"p,s"
     * @return integer
     * @author liaosnet@gbasedbt.com 2024-01-09
     * 如果输入是decimal(p), 得考虑数组问题。
     */
    public static int getLength(String ps){
        String[] temp = ps.split(",");
        Integer p = Integer.valueOf(temp[0].trim());
        if (temp.length == 1){
            return (int) Math.floor((p+4)/2);
        } else {
            Integer s = Integer.valueOf(temp[1].trim());
            if(s%2 == 1) {
                return (int) Math.floor((p+4)/2);
            }else{
                return (int) Math.floor((p+3)/2);
            }
        }
    }

    /**
     * 功能：返回decimal对应的字符串
     * @param str
     * @param ps
     * @return
     * @author liaosnet@gbasedbt.com 2024-08-07
     */
    public static String toString(String str, String ps){
        int strlen = getLength(ps) * 2; // 存储字符长度
        int scale  = -1;                // 小数位长度，-1表示无小数位
        int flag   = 0;                 // 数据标识
        String tmpstr = "";
        String[] tmpps =  ps.split(",");
        if (tmpps.length == 2){
            scale  = Integer.valueOf(tmpps[1].trim());
        }
        flag = Integer.valueOf(str.substring(0,2),16);

        if (flag==0){               // null值
            tmpstr="";
        } else if (flag==128) {     // 0值
            tmpstr="0";
        } else if (flag>128 ){      // 正数
            int precision = (flag - 192) * 2;
            String tmp = "";
            for (int i=2;i<strlen;i+=2){
                tmp = tmp + String.format("%02d",Integer.valueOf(str.substring(i,i+2),16));
            }
            // 对于decimal(p)类型后补0
            tmp = Func.rpad(tmp,precision,"0");
            // 去除可能的前导0
            tmpstr = Func.lrim(tmp.substring(0,precision),"0");
            if (scale > 0){
                tmpstr = tmpstr + "." + tmp.substring(precision,precision + scale);
            }
        } else {                    // 负数
            int precision = (63 - flag) * 2;
            String tmp = "";
            int tmplen = 0;
            for (int i=2;i<strlen;i+=2){
                tmp = tmp + String.format("%02d",99-Integer.valueOf(str.substring(i,i+2),16));
            }
            tmplen = tmp.length();
            //处理加1
            for(int i=tmplen-2;i>-1;i-=2){
                if("99".equals(tmp.substring(i,i+2))){
                    tmp = tmp.substring(0,i) + Func.rpad("0",tmplen-i,"0");
                }else{
                    tmp = tmp.substring(0,i) + String.format("%02d",Integer.valueOf(tmp.substring(i,i+2)) + 1) + Func.rpad("0",tmplen-i,"0");
                    break;
                }
            }
            // 对于decimal(p)类型后补0
            tmp = Func.rpad(tmp,precision,"0");
            // 去除可能的前导0
            tmpstr = Func.lrim(tmp.substring(0,precision),"0");
            // 换精度截取
            if (scale > 0){
                tmpstr = tmpstr + "." + tmp.substring(precision,precision + scale);
            }
            tmpstr = "-" + tmpstr;
        }
        return tmpstr;
    }
}
