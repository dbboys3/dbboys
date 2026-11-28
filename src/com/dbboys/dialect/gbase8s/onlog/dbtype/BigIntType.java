package com.dbboys.dialect.gbase8s.onlog.dbtype;

import java.math.BigInteger;

/**
 * 包含bigint和bigserial
 */
public class BigIntType implements DbType {
    public static int LENGTH = 8;
    public static int getLength(){
        return LENGTH;
    };

    /**
     * 使用更在值范围的BitInteger
     * @param str
     * @return
     */
    public static String toString(String str){
        // null 值
        if("8000000000000000".equals(str)) {
            str = "";
        } else if (str.compareTo("8000000000000000") > 0){
            // 存储的是补码
            BigInteger interNum1 = new BigInteger(str,16);
            interNum1 = interNum1.subtract(new BigInteger("18446744073709551616"));
            str = String.format("%d",interNum1.longValueExact());
        } else {
            str = String.format("%d", Long.valueOf(str,16));
        }
        return str;
    };
}
