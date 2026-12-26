package com.dbboys.test;

import com.dbboys.core.DatabasePlatform;
import com.dbboys.dialect.dameng.DamengDialect;
import com.dbboys.dialect.db2.Db2Dialect;
import com.dbboys.dialect.gbase8c.Gbase8cDialect;
import com.dbboys.dialect.informix.InformixDialect;
import com.dbboys.dialect.gbase8s.Gbase8sDialect;
import com.dbboys.dialect.kingbase.KingbaseDialect;
import com.dbboys.dialect.mysql.MysqlDialect;
import com.dbboys.dialect.opengauss.OpenGaussDialect;
import com.dbboys.dialect.oracle.OracleDialect;
import com.dbboys.dialect.postgresql.PostgresqlDialect;
import com.dbboys.model.*;
import com.dbboys.test.Test;

import java.util.List;

public class TooltipFieldDefinitionsTest {

    private static boolean hasPropAccessor(Class<?> cls, String prop) {
        try {
            cls.getMethod(prop + "Property");
            return true;
        } catch (Exception ignored) {}
        String suffix = Character.toUpperCase(prop.charAt(0)) + prop.substring(1);
        for (String mn : new String[]{"get" + suffix, "is" + suffix}) {
            try {
                cls.getMethod(mn);
                return true;
            } catch (Exception ignored) {}
        }
        return false;
    }

    private static Class<?> beanClassFor(DatabasePlatform.MetadataObjectType type) {
        return switch (type) {
            case DATABASE -> Database.class;
            case SYS_TABLE, TABLE -> Table.class;
            case VIEW -> View.class;
            case INDEX -> Index.class;
            case SEQUENCE -> Sequence.class;
            case TYPE -> Type.class;
            case QUEUE -> Queue.class;
            case SYNONYM -> Synonym.class;
            case TRIGGER -> Trigger.class;
            case FUNCTION -> Function.class;
            case PROCEDURE -> Procedure.class;
            case PACKAGE -> DBPackage.class;
        };
    }

    @Test
    public void gbase8sTableTooltipEndsWithCommentButInformixHasNone() {
        List<DatabasePlatform.TooltipFieldDef> g8Fields = new Gbase8sDialect().tooltipFields(DatabasePlatform.MetadataObjectType.TABLE);
        DatabasePlatform.TooltipFieldDef last = g8Fields.get(g8Fields.size() - 1);
        Assert.assertEquals("COMMENT", last.label(), "GBase 8s table tooltip last field label is COMMENT");
        Assert.assertEquals("tableComm", last.propertyName(), "GBase 8s table tooltip last field binds tableComm");

        for (DatabasePlatform.TooltipFieldDef f : new InformixDialect().tooltipFields(DatabasePlatform.MetadataObjectType.TABLE)) {
            Assert.assertTrue(!"tableComm".equals(f.propertyName()), "Informix table tooltip must not include comment field");
        }
    }

    @Test
    public void allTooltipPropertyNamesExistOnModelBeans() {
        List<DatabasePlatform> platforms = List.of(
                new OracleDialect(), new DamengDialect(), new MysqlDialect(), new Db2Dialect(),
                new PostgresqlDialect(), new KingbaseDialect(), new OpenGaussDialect(),
                new Gbase8cDialect(), new Gbase8sDialect());
        for (DatabasePlatform p : platforms) {
            for (DatabasePlatform.MetadataObjectType type : DatabasePlatform.MetadataObjectType.values()) {
                List<DatabasePlatform.TooltipFieldDef> fields = p.tooltipFields(type);
                Assert.assertNotNull(fields, p.getClass().getSimpleName() + " tooltip fields non-null for " + type);
                for (DatabasePlatform.TooltipFieldDef f : fields) {
                    Assert.assertTrue(hasPropAccessor(beanClassFor(type), f.propertyName()),
                            p.getClass().getSimpleName() + " " + type + " tooltip field " + f.label()
                                    + " property '" + f.propertyName() + "' has no Property/getter on " + beanClassFor(type).getSimpleName());
                }
            }
        }
    }
}
