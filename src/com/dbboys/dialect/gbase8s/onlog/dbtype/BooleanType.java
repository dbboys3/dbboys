package com.dbboys.dialect.gbase8s.onlog.dbtype;

public class BooleanType implements DbType{
    public static int LENGTH = 2;

    public static int getLength(){
        return LENGTH;
    };

    public static String toString(String str){
        if(str.equals("0001")){
            str = "t";
        }else if(str.equals("0000")){
            str = "f";
        }else{
            // 0100 表示空
            str = "";
        }
        return str;
    };
}
