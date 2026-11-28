package com.dbboys.dialect.gbase8s.onlog.dbtype;

/**
 * Rawtype，在Lvarchar的基本上扩展，仅toString不一样
 */
public class RawType extends LvarcharType {
    public static String toString(String str){
        return str.substring(6);
    };
}
