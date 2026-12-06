package com.dbboys.test;

import java.util.List;
import java.util.Objects;

/**
 * Minimal assertion helpers so the SQL parser tests have no third-party
 * test-framework dependency.
 */
public final class Assert {

    private Assert() {
    }

    public static void fail(String message) {
        throw new AssertionError(message);
    }

    public static void assertTrue(boolean condition, String message) {
        if (!condition) {
            fail(message);
        }
    }

    public static void assertFalse(boolean condition, String message) {
        if (condition) {
            fail(message);
        }
    }

    public static void assertEquals(Object expected, Object actual, String message) {
        if (!Objects.equals(expected, actual)) {
            fail(message + " expected=<" + expected + "> but was=<" + actual + ">");
        }
    }

    public static void assertNotEquals(Object unexpected, Object actual, String message) {
        if (Objects.equals(unexpected, actual)) {
            fail(message + " expected something different from <" + unexpected + ">");
        }
    }

    public static void assertNull(Object value, String message) {
        if (value != null) {
            fail(message + " expected null but was <" + value + ">");
        }
    }

    public static void assertNotNull(Object value, String message) {
        if (value == null) {
            fail(message + " expected non-null value");
        }
    }

    public static void assertContains(String haystack, String needle, String message) {
        if (haystack == null || !haystack.contains(needle)) {
            fail(message + " expected text to contain <" + needle + "> but was <" + haystack + ">");
        }
    }

    public static void assertNotContains(String haystack, String needle, String message) {
        if (haystack != null && haystack.contains(needle)) {
            fail(message + " expected text NOT to contain <" + needle + "> but was <" + haystack + ">");
        }
    }

    public static void assertListEquals(List<?> expected, List<?> actual, String message) {
        if (!expected.equals(actual)) {
            fail(message + " expected=" + expected + " but was=" + actual);
        }
    }
}
