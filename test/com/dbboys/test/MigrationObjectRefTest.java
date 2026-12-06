package com.dbboys.test;

import com.dbboys.model.MigrationObjectRef;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.List;

/**
 * Tests for {@link MigrationObjectRef}: JSON 编解码往返、损坏数据容忍与 displayName 格式。
 */
public class MigrationObjectRefTest {

    // ------------------------------------------------------------------
    // JSON 往返
    // ------------------------------------------------------------------

    @Test
    public void jsonRoundTripFullObject() {
        MigrationObjectRef ref = new MigrationObjectRef("mydb", "myschema",
                MigrationObjectRef.Kind.TABLE, "t_user");
        MigrationObjectRef parsed = MigrationObjectRef.fromJson(ref.toJson());
        Assert.assertEquals(ref, parsed, "完整对象 JSON 往返");
        Assert.assertEquals("mydb", parsed.catalog(), "catalog");
        Assert.assertEquals("myschema", parsed.schema(), "schema");
        Assert.assertEquals(MigrationObjectRef.Kind.TABLE, parsed.kind(), "kind");
        Assert.assertEquals("t_user", parsed.name(), "name");
    }

    @Test
    public void jsonRoundTripWithWhereClause() {
        MigrationObjectRef ref = new MigrationObjectRef("mydb", null,
                MigrationObjectRef.Kind.TABLE, "t_order", "create_time > '2024-01-01'");
        MigrationObjectRef parsed = MigrationObjectRef.fromJson(ref.toJson());
        Assert.assertEquals(ref, parsed, "带 WHERE 条件对象 JSON 往返");
        Assert.assertEquals("create_time > '2024-01-01'", parsed.where(), "where");
        // 不带 where 的旧格式解析为 null
        MigrationObjectRef legacy = MigrationObjectRef.fromJson(
                new JSONObject("{\"catalog\":\"mydb\",\"kind\":\"TABLE\",\"name\":\"t1\"}"));
        Assert.assertNull(legacy.where(), "旧格式 where 为 null");
    }

    @Test
    public void jsonRoundTripWithoutCatalogAndSchema() {
        MigrationObjectRef ref = new MigrationObjectRef(null, null,
                MigrationObjectRef.Kind.VIEW, "v_stat");
        JSONObject json = ref.toJson();
        Assert.assertFalse(json.has("catalog"), "catalog 为 null 时不写入 JSON");
        Assert.assertFalse(json.has("schema"), "schema 为 null 时不写入 JSON");
        Assert.assertEquals(ref, MigrationObjectRef.fromJson(json), "空 catalog/schema JSON 往返");
    }

    @Test
    public void jsonRoundTripWildcard() {
        MigrationObjectRef ref = MigrationObjectRef.wildcard("mydb", "myschema");
        Assert.assertTrue(ref.isWildcard(), "wildcard 判定");
        Assert.assertNull(ref.name(), "通配无 name");
        JSONObject json = ref.toJson();
        Assert.assertEquals("ALL", json.getString("kind"), "通配 kind=ALL");
        Assert.assertFalse(json.has("name"), "通配不写入 name");
        MigrationObjectRef parsed = MigrationObjectRef.fromJson(json);
        Assert.assertEquals(ref, parsed, "通配 JSON 往返");
        Assert.assertTrue(parsed.isWildcard(), "解析后仍为通配");
    }

    @Test
    public void blankFieldsNormalizedToNull() {
        MigrationObjectRef ref = new MigrationObjectRef("  ", "", MigrationObjectRef.Kind.TABLE, " t ");
        Assert.assertNull(ref.catalog(), "空白 catalog 归一为 null");
        Assert.assertNull(ref.schema(), "空白 schema 归一为 null");
        Assert.assertEquals("t", ref.name(), "name 去首尾空白");
    }

    @Test
    public void jsonArrayRoundTrip() {
        List<MigrationObjectRef> refs = Arrays.asList(
                new MigrationObjectRef("db1", "s1", MigrationObjectRef.Kind.TABLE, "t1"),
                new MigrationObjectRef(null, "s2", MigrationObjectRef.Kind.SEQUENCE, "seq1"),
                MigrationObjectRef.wildcard("db2", null));
        String json = MigrationObjectRef.toJsonArray(refs);
        Assert.assertEquals(refs, MigrationObjectRef.parseJsonArray(json), "数组 JSON 往返");
    }

    @Test
    public void toJsonArrayOfNullAndEmpty() {
        Assert.assertEquals("[]", MigrationObjectRef.toJsonArray(null), "null 列表序列化为空数组");
        Assert.assertEquals("[]", MigrationObjectRef.toJsonArray(List.of()), "空列表序列化为空数组");
    }

    // ------------------------------------------------------------------
    // 损坏/异常输入容忍
    // ------------------------------------------------------------------

    @Test
    public void parseSkipsBadEntriesAndKeepsGood() {
        // 非对象条目、未知 kind 条目被跳过；kind 大小写不敏感
        String json = "["
                + "{\"catalog\":\"c\",\"schema\":\"s\",\"kind\":\"TABLE\",\"name\":\"a\"},"
                + "42,"
                + "{\"kind\":\"NO_SUCH_KIND\",\"name\":\"b\"},"
                + "{\"kind\":\"view\",\"name\":\"v\"}"
                + "]";
        List<MigrationObjectRef> parsed = MigrationObjectRef.parseJsonArray(json);
        Assert.assertEquals(2, parsed.size(), "坏条目跳过，保留已解析部分");
        Assert.assertEquals(new MigrationObjectRef("c", "s", MigrationObjectRef.Kind.TABLE, "a"),
                parsed.get(0), "第一条");
        Assert.assertEquals(new MigrationObjectRef(null, null, MigrationObjectRef.Kind.VIEW, "v"),
                parsed.get(1), "小写 kind 归一为大写");
    }

    @Test
    public void parseBrokenJsonReturnsEmpty() {
        Assert.assertTrue(MigrationObjectRef.parseJsonArray("not json at all").isEmpty(),
                "非 JSON 文本返回空列表");
        Assert.assertTrue(MigrationObjectRef.parseJsonArray("[{\"kind\":\"TABLE\"").isEmpty(),
                "截断 JSON 返回空列表");
    }

    @Test
    public void parseNullAndBlankReturnsEmpty() {
        Assert.assertTrue(MigrationObjectRef.parseJsonArray(null).isEmpty(), "null 返回空列表");
        Assert.assertTrue(MigrationObjectRef.parseJsonArray("").isEmpty(), "空串返回空列表");
        Assert.assertTrue(MigrationObjectRef.parseJsonArray("   ").isEmpty(), "空白串返回空列表");
        Assert.assertTrue(MigrationObjectRef.parseJsonArray("[]").isEmpty(), "空数组返回空列表");
    }

    @Test
    public void fromJsonToleratesUnknownKindAndNull() {
        Assert.assertNull(MigrationObjectRef.fromJson(null), "fromJson(null) 返回 null");
        JSONObject unknownKind = new JSONObject().put("kind", "WHATEVER").put("name", "x");
        Assert.assertNull(MigrationObjectRef.fromJson(unknownKind), "未知 kind 返回 null");
        JSONObject noKind = new JSONObject().put("name", "t");
        Assert.assertEquals(MigrationObjectRef.Kind.TABLE,
                MigrationObjectRef.fromJson(noKind).kind(), "缺省 kind 回退 TABLE");
    }

    // ------------------------------------------------------------------
    // displayName
    // ------------------------------------------------------------------

    @Test
    public void displayNameFormats() {
        Assert.assertEquals("c.s.t",
                new MigrationObjectRef("c", "s", MigrationObjectRef.Kind.TABLE, "t").displayName(),
                "catalog.schema.name");
        Assert.assertEquals("s.t",
                new MigrationObjectRef(null, "s", MigrationObjectRef.Kind.TABLE, "t").displayName(),
                "schema.name");
        Assert.assertEquals("c.t",
                new MigrationObjectRef("c", null, MigrationObjectRef.Kind.TABLE, "t").displayName(),
                "catalog.name");
        Assert.assertEquals("t",
                new MigrationObjectRef(null, null, MigrationObjectRef.Kind.TABLE, "t").displayName(),
                "仅 name");
        Assert.assertEquals("c.s", MigrationObjectRef.wildcard("c", "s").displayName(),
                "通配 catalog.schema");
        Assert.assertEquals("c", MigrationObjectRef.wildcard("c", null).displayName(),
                "通配仅 catalog");
    }

    // ------------------------------------------------------------------
    // 类型级通配（kindWildcard / needsExpansion）
    // ------------------------------------------------------------------

    @Test
    public void kindWildcardJsonRoundTrip() {
        MigrationObjectRef ref = MigrationObjectRef.kindWildcard("db1", "s1", MigrationObjectRef.Kind.VIEW);
        Assert.assertEquals(MigrationObjectRef.Kind.VIEW, ref.kind(), "类型级通配保留 kind");
        Assert.assertNull(ref.name(), "类型级通配 name 为 null");
        org.json.JSONObject json = ref.toJson();
        Assert.assertFalse(json.has("name"), "name 缺省不写入 JSON");
        Assert.assertEquals("VIEW", json.getString("kind"), "kind 写入 JSON");
        Assert.assertEquals(ref, MigrationObjectRef.fromJson(json), "类型级通配 JSON 往返");
    }

    @Test
    public void kindWildcardRejectsAllKind() {
        // kind 为 ALL 或 null 时退化为整节点通配
        Assert.assertEquals(MigrationObjectRef.wildcard("c", "s"),
                MigrationObjectRef.kindWildcard("c", "s", MigrationObjectRef.Kind.ALL),
                "kind=ALL 退化为整节点通配");
        Assert.assertEquals(MigrationObjectRef.wildcard("c", "s"),
                MigrationObjectRef.kindWildcard("c", "s", null),
                "kind=null 退化为整节点通配");
    }

    @Test
    public void needsExpansionTruthTable() {
        Assert.assertTrue(MigrationObjectRef.wildcard("c", "s").needsExpansion(),
                "整节点通配需要展开");
        Assert.assertTrue(MigrationObjectRef.kindWildcard("c", "s", MigrationObjectRef.Kind.TABLE)
                        .needsExpansion(),
                "类型级通配需要展开");
        Assert.assertFalse(new MigrationObjectRef("c", "s", MigrationObjectRef.Kind.TABLE, "t")
                        .needsExpansion(),
                "显式对象不需要展开");
        Assert.assertFalse(new MigrationObjectRef(null, null, MigrationObjectRef.Kind.SEQUENCE, "seq")
                        .needsExpansion(),
                "无 catalog/schema 的显式对象不需要展开");
    }

    @Test
    public void isWildcardDistinguishesKindWildcard() {
        MigrationObjectRef allWildcard = MigrationObjectRef.wildcard("c", "s");
        MigrationObjectRef kindWildcard = MigrationObjectRef.kindWildcard("c", "s",
                MigrationObjectRef.Kind.PROCEDURE);
        Assert.assertTrue(allWildcard.isWildcard(), "整节点通配 isWildcard=true");
        Assert.assertFalse(kindWildcard.isWildcard(), "类型级通配 isWildcard=false");
        Assert.assertTrue(kindWildcard.needsExpansion(), "类型级通配仍需展开");
        Assert.assertTrue(allWildcard.needsExpansion(), "整节点通配也需展开");
    }
}
