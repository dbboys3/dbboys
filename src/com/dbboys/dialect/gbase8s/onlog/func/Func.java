package com.dbboys.dialect.gbase8s.onlog.func;

import java.io.UnsupportedEncodingException;
import java.nio.ByteBuffer;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


public class Func {
    private static final Logger log = LogManager.getLogger(Func.class);

    /**
     * LTRIM函数
     * @param str
     * @param del
     * @return
     */
    public static String lrim(String str, String del){
        if (del.equals(null)){
            del = " ";
        }
        int strlen = str.length();
        for (int i = 0; i<strlen; i++){
            if(! str.substring(i, i+1).equals(del)) {
                str = str.substring(i);
                break;
            }
        }
        return str;
    }

    /**
     * RTRIM函数
     * @param str
     * @param del
     * @return
     */
    public static String rtrim(String str, String del){
        if (del.equals(null)){
            del = " ";
        }
        int strlen = str.length();
        int i = strlen;
        for (; i > -1; i--){
            if(! str.substring(i, i+1).equals(del)) {
                str = str.substring(0,i+1);
                break;
            }
        }
        return str;
    }

    /**
     * RPAD 函数
     * @param str
     * @param n
     * @param pad
     * @return
     */
    public static String rpad(String str, int n, String pad){
        while(str.length() < n){
            str = str + pad;
        }
        return str;
    }

    /**
     * LPAD函数
     * @param str
     * @param n
     * @param pad
     * @return
     */
    public static String lpad(String str, int n, String pad){
        while(str.length() < n){
            str = pad + str;
        }
        return str;
    }

    public static String hex2bin(String str){
        StringBuilder sb = new StringBuilder();
        int len = str.length();
        for (int i = 0; i < len; i++){
            //每1个十六进制位转换为4个二进制位
            String temp = str.substring(i, i + 1);
            int tempInt = Integer.parseInt(temp, 16);
            String tempBin = Integer.toBinaryString(tempInt);
            //如果二进制数不足4位，补0
            if (tempBin.length() < 4){
                int num = 4 - tempBin.length();
                for (int j = 0; j < num; j++){
                    sb.append("0");
                }
            }
            sb.append(tempBin);
        }
        return sb.toString();
    }

    public static byte[] hexStr2Byte(String hex) {
        ByteBuffer bf = ByteBuffer.allocate(hex.length() / 2);
        for (int i = 0; i < hex.length(); i++) {
            String hexStr = hex.charAt(i) + "";
            i++;
            hexStr += hex.charAt(i);
            byte b = (byte) Integer.parseInt(hexStr, 16);
            bf.put(b);
        }
        return bf.array();
    }

    /**
     * 功能：将16进制字符串根据charset转换成文本输出
     * @param str 原始16进制字符串
     * @param charset 字符集类型
     * @return string
     * @author liaosnet@gbasedbt.com 2017-11-22
     */
    public static String hexString2String(String str, String charset) {
        String temp = null;
        if(charset.equals(null) || charset.equals("")) {
            charset = "UTF-8";
        }

        try {
            temp = new String(hexStr2Byte(str), charset);
            //temp = new String(hexString2Bytes(str), charseintt);
        } catch (UnsupportedEncodingException e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            e.printStackTrace();
        }
        // 2025-03-22，增加字段内换行时的转义符（\\)
        return temp.replace("\n","\\\n");
    }

    /**
     * 功能：返回16进制，下一个位置
     * @param cur 当前位置
     * @param len 字符串长度
     * @return nextp
     * @author liaosnet@gbasedbt.com 2017-11-30
     */
    public static int Nextp(int cur, int len) {
        return cur + len * 2;
    }
}
