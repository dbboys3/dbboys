package com.dbboys.test;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a public no-arg method as a test case. Test classes are discovered
 * automatically by {@link TestRunner} from compiled classes ending in
 * {@code Test.class}.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Test {
}
