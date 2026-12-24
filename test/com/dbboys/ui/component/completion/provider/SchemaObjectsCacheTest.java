package com.dbboys.ui.component.completion.provider;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.List;

public class SchemaObjectsCacheTest {

    @Test
    public void evictClearsOnlyMatchingConnectionEntries() {
        SchemaObjectsCache.evict(900001);
        SchemaObjectsCache.evict(900002);
        try {
            SchemaObjectsCache.put(900001, "dbA", List.of("t1", "t2"), List.of(), List.of(), List.of());
            SchemaObjectsCache.put(900001, "dbB", List.of("t3"), List.of("v1"), List.of(), List.of());
            SchemaObjectsCache.put(900002, "dbA", List.of("t9"), List.of(), List.of(), List.of());

            Assert.assertEquals(2, SchemaObjectsCache.get(900001, "dbA").size(), "dbA cached 2 tables");
            SchemaObjectsCache.evict(900001);

            Assert.assertTrue(SchemaObjectsCache.get(900001, "dbA").isEmpty(), "conn1 dbA evicted");
            Assert.assertTrue(SchemaObjectsCache.get(900001, "dbB").isEmpty(), "conn1 dbB evicted");
            Assert.assertEquals(1, SchemaObjectsCache.get(900002, "dbA").size(), "conn2 unaffected");
        } finally {
            SchemaObjectsCache.evict(900001);
            SchemaObjectsCache.evict(900002);
        }
    }

    @Test
    public void cacheSizeIsBoundedByLruLimit() {
        int base = 880000;
        for (int i = 0; i < 200; i++) {
            SchemaObjectsCache.evict(base + i);
            SchemaObjectsCache.put(base + i, "db", List.of("t"), null, null, null);
        }
        try {
            Assert.assertTrue(SchemaObjectsCache.cachedDatabaseCount() <= SchemaObjectsCache.MAX_CACHED_DATABASES,
                    "cached database entries bounded by " + SchemaObjectsCache.MAX_CACHED_DATABASES
                            + " actual=" + SchemaObjectsCache.cachedDatabaseCount());
        } finally {
            for (int i = 0; i < 200; i++) {
                SchemaObjectsCache.evict(base + i);
            }
        }
    }
}
