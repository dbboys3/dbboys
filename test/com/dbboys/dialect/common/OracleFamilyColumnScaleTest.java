package com.dbboys.dialect.common;

import com.dbboys.model.ColumnsInfo;
import com.dbboys.service.migration.type.TypeMapper;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.ArrayList;

public class OracleFamilyColumnScaleTest {

    private static ColumnsInfo col(String name, String type, int scale) {
        ColumnsInfo c = new ColumnsInfo();
        c.setColName(name);
        c.setColType(type);
        c.setTypeS(scale);
        c.setIsNullable(true);
        return c;
    }

    @Test
    public void scaleSanitizesPackedDamengFlagsAndNonNumericScale() {
        Assert.assertEquals(6, OracleFamilyMetadataRepository.scaleForColumn("TIMESTAMP WITH LOCAL TIME ZONE", 4102),
                "DM packed 0x1006 scale decoded to fractional precision 6");
        Assert.assertEquals(3, OracleFamilyMetadataRepository.scaleForColumn("TIMESTAMP WITH LOCAL TIME ZONE", 4099),
                "DM packed 0x1003 scale decoded to fractional precision 3");
        Assert.assertEquals(0, OracleFamilyMetadataRepository.scaleForColumn("NVARCHAR2", 7),
                "non-timestamp NVARCHAR2 scale zeroed");
        Assert.assertEquals(0, OracleFamilyMetadataRepository.scaleForColumn("INTERVAL YEAR TO MONTH", 294),
                "interval packed scale zeroed");
        Assert.assertEquals(-2, OracleFamilyMetadataRepository.scaleForColumn("NUMBER", -2),
                "negative numeric scale preserved");
        Assert.assertEquals(6, OracleFamilyMetadataRepository.scaleForColumn("TIMESTAMP WITH TIME ZONE", 6),
                "valid timestamp scale preserved");
    }

    @Test
    public void damengDatetimeAndZoneTypesKeepFractionAndZone() {
        ColumnsInfo dt = col("T_DATETIME", "DATETIME", 6);
        Assert.assertEquals("TIMESTAMP(6)",
                TypeMapper.mapDefaultType("ORACLE", "ORACLE", "DAMENG", "ORACLE", dt, new ArrayList<>()),
                "DM DATETIME(6) maps to Oracle TIMESTAMP(6) instead of DATE");
        Assert.assertEquals("TIMESTAMP(6)",
                TypeMapper.mapDefaultType("ORACLE", "ORACLE", "DAMENG", "DAMENG", dt, new ArrayList<>()),
                "DM DATETIME(6) keeps scale on DM Oracle-mode target");

        ColumnsInfo tz = col("T_TIMESTAMP_TZ", "TIMESTAMP WITH TIME ZONE", 6);
        Assert.assertEquals("TIMESTAMP(6) WITH TIME ZONE",
                TypeMapper.mapDefaultType("ORACLE", "ORACLE", "DAMENG", "DAMENG", tz, new ArrayList<>()),
                "DM TSTZ keeps WITH TIME ZONE on DM target");
        Assert.assertEquals("TIMESTAMP(6) WITH TIME ZONE",
                TypeMapper.mapDefaultType("ORACLE", "ORACLE", "DAMENG", "ORACLE", tz, new ArrayList<>()),
                "DM TSTZ keeps WITH TIME ZONE on Oracle target");

        ColumnsInfo ltz = col("T_TIMESTAMP_LTZ", "TIMESTAMP WITH LOCAL TIME ZONE", 6);
        Assert.assertEquals("TIMESTAMP(6) WITH LOCAL TIME ZONE",
                TypeMapper.mapDefaultType("ORACLE", "ORACLE", "DAMENG", "ORACLE", ltz, new ArrayList<>()),
                "DM LTZ uses sanitized scale 6 on Oracle target");
        Assert.assertEquals(TypeMapper.GenericType.TIMESTAMP,
                TypeMapper.normalize("DAMENG", col("c", "DATETIME WITH TIME ZONE", 6)),
                "raw DM DATETIME WITH TIME ZONE normalizes to TIMESTAMP family");
    }
}
