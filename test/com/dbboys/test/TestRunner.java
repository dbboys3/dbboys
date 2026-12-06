package com.dbboys.test;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Self-contained test runner: scans a compiled-classes directory for classes
 * whose name ends in {@code Test}, instantiates them, and invokes every public
 * method annotated with {@link Test}. Exits with a non-zero status when any
 * test fails.
 */
public final class TestRunner {

    private TestRunner() {
    }

    public static void main(String[] args) throws Exception {
        Path root = args.length > 0 ? Paths.get(args[0]) : Paths.get("test/build/classes");
        List<Class<?>> testClasses = discover(root);

        int passed = 0;
        int failed = 0;
        List<String> failures = new ArrayList<>();

        for (Class<?> testClass : testClasses) {
            Object instance = instantiate(testClass, failures);
            if (instance == null) {
                failed++;
                continue;
            }

            Method setup = findLifecycleMethod(testClass, "setUp");
            Method tearDown = findLifecycleMethod(testClass, "tearDown");
            List<Method> testMethods = testMethods(testClass);
            if (testMethods.isEmpty()) {
                failed++;
                failures.add(testClass.getName() + " [no public @Test methods]");
                continue;
            }

            for (Method method : testMethods) {
                String name = testClass.getName() + "#" + method.getName();
                try {
                    invoke(setup, instance);
                    method.invoke(instance);
                    passed++;
                } catch (Throwable t) {
                    failed++;
                    failures.add(name + ": " + describe(t));
                } finally {
                    try {
                        invoke(tearDown, instance);
                    } catch (Throwable ignored) {
                        // lifecycle cleanup failures should not mask the test result
                    }
                }
            }
        }

        System.out.println();
        System.out.println("========================================");
        System.out.println("SQL parser test suite");
        System.out.println("Classes : " + testClasses.size());
        System.out.println("Tests   : " + (passed + failed));
        System.out.println("Passed  : " + passed);
        System.out.println("Failed  : " + failed);
        System.out.println("========================================");

        if (!failures.isEmpty()) {
            System.out.println();
            System.out.println("Failures:");
            for (String failure : failures) {
                System.out.println("- " + failure);
            }
            System.exit(1);
        }
    }

    private static List<Class<?>> discover(Path root) throws IOException, ClassNotFoundException {
        if (!Files.isDirectory(root)) {
            throw new IOException("Test class directory not found: " + root.toAbsolutePath());
        }
        List<Class<?>> classes = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(root)) {
            List<Path> files = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith("Test.class"))
                    .sorted(Comparator.comparing(Path::toString))
                    .toList();
            for (Path file : files) {
                String relative = root.relativize(file).toString();
                String className = relative
                        .substring(0, relative.length() - ".class".length())
                        .replace(java.io.File.separatorChar, '.')
                        .replace('/', '.');
                Class<?> type = Class.forName(className);
                if (Modifier.isInterface(type.getModifiers())
                        || Modifier.isAbstract(type.getModifiers())
                        || type.getEnclosingClass() != null) {
                    continue;
                }
                classes.add(type);
            }
        }
        return classes;
    }

    private static Object instantiate(Class<?> type, List<String> failures) {
        try {
            return type.getDeclaredConstructor().newInstance();
        } catch (Throwable t) {
            failures.add(type.getName() + " [cannot instantiate: " + describe(t) + "]");
            return null;
        }
    }

    private static List<Method> testMethods(Class<?> type) {
        List<Method> methods = new ArrayList<>();
        for (Method method : type.getDeclaredMethods()) {
            if (method.getAnnotation(Test.class) == null) {
                continue;
            }
            if (!Modifier.isPublic(method.getModifiers()) || method.getParameterCount() != 0) {
                continue;
            }
            methods.add(method);
        }
        methods.sort(Comparator.comparing(Method::getName));
        return methods;
    }

    private static Method findLifecycleMethod(Class<?> type, String name) {
        try {
            Method method = type.getDeclaredMethod(name);
            method.setAccessible(true);
            return method;
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    private static void invoke(Method method, Object target) throws Throwable {
        if (method != null) {
            method.invoke(target);
        }
    }

    private static String describe(Throwable t) {
        Throwable cause = t;
        while (cause instanceof InvocationTargetException && cause.getCause() != null) {
            cause = cause.getCause();
        }
        StringBuilder sb = new StringBuilder();
        sb.append(cause.getClass().getSimpleName())
                .append(": ")
                .append(cause.getMessage() == null ? "(no message)" : cause.getMessage());
        StackTraceElement[] trace = cause.getStackTrace();
        int shown = 0;
        for (StackTraceElement element : trace) {
            if (element.getClassName().startsWith("com.dbboys.") || element.getClassName().startsWith("java.base.")) {
                sb.append("\n    at ").append(element);
                if (++shown >= 12) {
                    break;
                }
            }
        }
        return sb.toString();
    }
}
