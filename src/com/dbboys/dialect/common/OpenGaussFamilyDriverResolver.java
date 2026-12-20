package com.dbboys.dialect.common;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.JarFile;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


/**
 * openGauss 系驱动的类名解析。openGauss 系数据库的官方驱动 jar 各自使用
 * 不同的驱动类（opengauss-jdbc: org.opengauss.Driver；gsjdbc4:
 * org.postgresql.Driver；gbase8c-jdbc: com.gbase8c.Driver），以 jar 内
 * META-INF/services/java.sql.Driver 的声明为准；声明缺失时按已知类名探测，
 * jar 缺失/不可读时返回方言默认驱动类。
 */
public final class OpenGaussFamilyDriverResolver {
    private static final Logger log = LogManager.getLogger(OpenGaussFamilyDriverResolver.class);

    private OpenGaussFamilyDriverResolver() {
    }

    /**
     * 从驱动 jar 的 services 声明解析驱动类。
     *
     * @param dbTypeFolder         extlib 下的方言目录名（如 "GBASE 8C"、"OPENGAUSS"）
     * @param defaultDriverClass   方言默认驱动类（jar 缺失/不可读/声明缺失时的兜底）
     * @param driverJarName        连接配置的驱动 jar 文件名
     * @param additionalCandidates 无 services 声明时按类名探测的额外候选（默认类已含首位）
     */
    public static String resolveDriverClassName(String dbTypeFolder, String defaultDriverClass,
                                                String driverJarName, String... additionalCandidates) {
        if (driverJarName == null || driverJarName.isBlank()) {
            return defaultDriverClass;
        }
        Path jarPath = Path.of("extlib", dbTypeFolder, driverJarName.trim());
        try (JarFile jarFile = new JarFile(jarPath.toFile())) {
            var serviceEntry = jarFile.getJarEntry("META-INF/services/java.sql.Driver");
            if (serviceEntry != null) {
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                        jarFile.getInputStream(serviceEntry), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        String className = line.strip();
                        int comment = className.indexOf('#');
                        if (comment >= 0) {
                            className = className.substring(0, comment).strip();
                        }
                        if (!className.isEmpty()) {
                            return className;
                        }
                    }
                }
            }
            // 无 services 声明时按已知类名探测
            List<String> candidates = new ArrayList<>();
            candidates.add(defaultDriverClass);
            if (additionalCandidates != null) {
                candidates.addAll(List.of(additionalCandidates));
            }
            for (String candidate : candidates) {
                if (jarFile.getJarEntry(candidate.replace('.', '/') + ".class") != null) {
                    return candidate;
                }
            }
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            // 驱动文件缺失/不可读：按默认类名返回，加载阶段的报错信息更准确
        }
        return defaultDriverClass;
    }
}
