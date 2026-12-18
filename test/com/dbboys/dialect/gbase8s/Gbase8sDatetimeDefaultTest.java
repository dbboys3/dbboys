package com.dbboys.dialect.gbase8s;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.Method;

public class Gbase8sDatetimeDefaultTest {

    @Test
    public void oracleModeRemovesQualifierAfterSysdateDefault() throws Exception {
        Assert.assertEquals("SYSDATE",
                getDefaults("DATETIME YEAR TO SECOND", "E",
                        "SYSDATE year to second", "Oracle"),
                "Oracle mode SYSDATE default must not repeat the column qualifier");
        Assert.assertEquals("SYSDATE",
                getDefaults("DATETIME YEAR TO FRACTION(5)", "E",
                        "sysdate YEAR TO FRACTION(5)", "Oracle"),
                "Oracle mode strips any datetime qualifier after SYSDATE");
        Assert.assertEquals("SYSDATE",
                getDefaults("DATETIME YEAR TO SECOND", "C", null, "Oracle"),
                "Oracle mode CURRENT metadata default uses bare SYSDATE");
    }

    @Test
    public void otherModesCanonicalizeTemporalDefaultsWithoutDroppingExpressions()
            throws Exception {
        Assert.assertEquals("CURRENT YEAR TO SECOND",
                getDefaults("DATETIME YEAR TO SECOND", "E",
                        "SYSDATE year to second", "GBase"),
                "GBase mode renders a valid qualified CURRENT default");
        Assert.assertEquals("SYSDATE + 1",
                getDefaults("DATETIME YEAR TO SECOND", "E",
                        "SYSDATE + 1", "Oracle"),
                "only a datetime qualifier after SYSDATE is removed");
    }

    private static String getDefaults(String coltype, String coldeftype,
                                      String coldef, String sqlmode) throws Exception {
        Method method = Gbase8sDdlRepository.class.getDeclaredMethod(
                "getDefaults", String.class, String.class, String.class, String.class);
        method.setAccessible(true);
        return (String) method.invoke(null, coltype, coldeftype, coldef, sqlmode);
    }
}
