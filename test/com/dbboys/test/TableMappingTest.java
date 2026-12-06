package com.dbboys.test;

import com.dbboys.service.migration.TableMapping;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Tests for {@link TableMapping}: 任务级 JSON 编解码、大小写不敏感查找与坏数据容忍。
 */
public class TableMappingTest {

    // ------------------------------------------------------------------
    // JSON 往返
    // ------------------------------------------------------------------

    @Test
    public void jsonRoundTrip() {
        Map<String, TableMapping> mappings = new LinkedHashMap<>();
        mappings.put("t_user", new TableMapping(Set.of("secret"), Map.of("name", "VARCHAR(200)")));
        mappings.put("T_ORDER", new TableMapping(Set.of("c1", "c2"), Map.of()));

        Map<String, TableMapping> parsed = TableMapping.fromJson(TableMapping.toJson(mappings));
        Assert.assertEquals(2, parsed.size(), "两个表映射都保留");
        TableMapping user = parsed.get("t_user");
        Assert.assertNotNull(user, "t_user 映射存在");
        Assert.assertTrue(user.isExcluded("secret"), "排除列保留");
        Assert.assertEquals("VARCHAR(200)", user.overrideType("name"), "覆盖类型保留");
        TableMapping order = parsed.get("T_ORDER");
        Assert.assertNotNull(order, "T_ORDER 映射存在");
        Assert.assertTrue(order.isExcluded("c1") && order.isExcluded("c2"), "多排除列保留");
    }

    @Test
    public void excludedColumnsNormalizedToLowerCase() {
        // 序列化时排除列归一小写（isExcluded 大小写不敏感的前提）
        TableMapping mapping = new TableMapping(Set.of("Secret"), Map.of());
        TableMapping parsed = TableMapping.fromJson(
                TableMapping.toJson(Map.of("t", mapping))).get("t");
        Assert.assertTrue(parsed.isExcluded("secret"), "小写命中");
        Assert.assertTrue(parsed.isExcluded("SECRET"), "大写命中");
        Assert.assertTrue(parsed.isExcluded("Secret"), "混合大小写命中");
        Assert.assertFalse(parsed.isExcluded("other"), "未排除列不命中");
    }

    @Test
    public void emptyMappingSerializesToEmptyObject() {
        Assert.assertEquals("{}", TableMapping.toJson(null), "null 序列化为 {}");
        Assert.assertEquals("{}", TableMapping.toJson(Map.of()), "空 Map 序列化为 {}");
        Map<String, TableMapping> mappings = new LinkedHashMap<>();
        mappings.put("t", new TableMapping(Set.of(), Map.of()));
        Assert.assertEquals("{}", TableMapping.toJson(mappings), "空映射条目不写入");
    }

    // ------------------------------------------------------------------
    // 大小写不敏感查找
    // ------------------------------------------------------------------

    @Test
    public void forTableCaseInsensitive() {
        Map<String, TableMapping> mappings = new LinkedHashMap<>();
        mappings.put("T_User", new TableMapping(Set.of("c"), Map.of()));
        Assert.assertNotNull(TableMapping.forTable(mappings, "t_user"), "小写表名命中");
        Assert.assertNotNull(TableMapping.forTable(mappings, "T_USER"), "大写表名命中");
        Assert.assertNotNull(TableMapping.forTable(mappings, "T_User"), "精确命中");
        Assert.assertNull(TableMapping.forTable(mappings, "other"), "未配置表返回 null");
        Assert.assertNull(TableMapping.forTable(null, "t_user"), "null Map 返回 null");
        Assert.assertNull(TableMapping.forTable(mappings, null), "null 表名返回 null");
    }

    @Test
    public void overrideTypeCaseInsensitive() {
        TableMapping mapping = new TableMapping(Set.of(), Map.of("Name", "VARCHAR(200)"));
        Assert.assertEquals("VARCHAR(200)", mapping.overrideType("name"), "小写列名命中");
        Assert.assertEquals("VARCHAR(200)", mapping.overrideType("NAME"), "大写列名命中");
        Assert.assertEquals("VARCHAR(200)", mapping.overrideType("Name"), "精确命中");
        Assert.assertNull(mapping.overrideType("other"), "未覆盖列返回 null");
        Assert.assertNull(mapping.overrideType(null), "null 列名返回 null");
    }

    @Test
    public void isEmptySemantics() {
        Assert.assertTrue(new TableMapping(null, null).isEmpty(), "null 分量归一为空");
        Assert.assertTrue(new TableMapping(Set.of(), Map.of()).isEmpty(), "空集合为空映射");
        Assert.assertFalse(new TableMapping(Set.of("c"), Map.of()).isEmpty(), "有排除列非空");
        Assert.assertFalse(new TableMapping(Set.of(), Map.of("c", "INT")).isEmpty(), "有覆盖非空");
    }

    // ------------------------------------------------------------------
    // 坏数据容忍
    // ------------------------------------------------------------------

    @Test
    public void fromJsonToleratesBrokenInput() {
        Assert.assertTrue(TableMapping.fromJson(null).isEmpty(), "null 返回空 Map");
        Assert.assertTrue(TableMapping.fromJson("").isEmpty(), "空串返回空 Map");
        Assert.assertTrue(TableMapping.fromJson("   ").isEmpty(), "空白串返回空 Map");
        Assert.assertTrue(TableMapping.fromJson("not json").isEmpty(), "非 JSON 返回空 Map");
        Assert.assertTrue(TableMapping.fromJson("{\"t\":").isEmpty(), "截断 JSON 返回空 Map");
    }

    @Test
    public void fromJsonSkipsBadEntries() {
        // 非对象条目跳过；exclude 非数组/types 非对象容忍；空值剔除
        String json = "{"
                + "\"good\":{\"exclude\":[\"c1\"],\"types\":{\"c2\":\"INT\"}},"
                + "\"bad\":42,"
                + "\"blank\":{\"exclude\":[\"  \"],\"types\":{\"c3\":\" \"}}"
                + "}";
        Map<String, TableMapping> parsed = TableMapping.fromJson(json);
        TableMapping good = parsed.get("good");
        Assert.assertNotNull(good, "好条目保留");
        Assert.assertTrue(good.isExcluded("c1"), "排除列解析");
        Assert.assertEquals("INT", good.overrideType("c2"), "覆盖类型解析");
        TableMapping bad = parsed.get("bad");
        Assert.assertTrue(bad == null || bad.isEmpty(), "非对象条目跳过或为空");
        TableMapping blank = parsed.get("blank");
        Assert.assertNotNull(blank, "空白值条目本身保留");
        Assert.assertTrue(blank.isEmpty(), "空白列名/类型被剔除");
    }

    // ------------------------------------------------------------------
    // 全局类型映射（保留键 "*"）
    // ------------------------------------------------------------------

    @Test
    public void globalTypeOverridesExtraction() {
        // JSON 路径：保留键 "*" 就是普通 map 键
        String json = "{\"*\":{\"types\":{\"NUMBER\":\"DECIMAL(10,0)\",\"VARCHAR2\":\"VARCHAR(4000)\"}},"
                + "\"t1\":{\"exclude\":[\"c1\"]}}";
        Map<String, TableMapping> mappings = TableMapping.fromJson(json);
        Map<String, String> global = TableMapping.globalTypeOverrides(mappings);
        Assert.assertEquals(2, global.size(), "全局类型覆盖条目数");
        Assert.assertEquals("DECIMAL(10,0)", global.get("NUMBER"), "NUMBER 覆盖");
        Assert.assertEquals("VARCHAR(4000)", global.get("VARCHAR2"), "VARCHAR2 覆盖");
        // 逐表映射不受全局键干扰
        Assert.assertNotNull(TableMapping.forTable(mappings, "t1"), "t1 per-table 条目仍在");
        Assert.assertNull(TableMapping.forTable(mappings, "t2"), "未配置表返回 null");
    }

    @Test
    public void globalTypeOverridesAbsent() {
        Assert.assertTrue(TableMapping.globalTypeOverrides(null).isEmpty(), "null → 空 Map");
        Assert.assertTrue(TableMapping.globalTypeOverrides(Map.of()).isEmpty(), "空 Map → 空 Map");
        Map<String, TableMapping> mappings = TableMapping.fromJson("{\"t1\":{\"exclude\":[\"c1\"]}}");
        Assert.assertTrue(TableMapping.globalTypeOverrides(mappings).isEmpty(), "无 * 条目 → 空 Map");
        Assert.assertTrue(TableMapping.globalTypeOverrides(
                Map.of(TableMapping.GLOBAL_TABLE_KEY, new TableMapping(Set.of("c"), Map.of())))
                        .isEmpty(),
                "* 条目无 types → 空 Map");
    }
}
