package com.dbboys.test;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.LoggerConfig;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

public final class LogCapture implements AutoCloseable {
    private final LoggerContext context;
    private final LoggerConfig loggerConfig;
    private final AbstractAppender appender;
    private final List<LogEvent> events = new CopyOnWriteArrayList<>();

    private LogCapture(String loggerName) {
        this.context = (LoggerContext) LogManager.getContext(false);
        Configuration config = context.getConfiguration();
        this.loggerConfig = config.getLoggerConfig(loggerName);
        this.appender = new AbstractAppender(
                "test-capture-" + UUID.randomUUID(), null, null, true, null) {
            @Override
            public void append(LogEvent event) {
                events.add(event.toImmutable());
            }
        };
        appender.start();
        config.addAppender(appender);
        loggerConfig.addAppender(appender, Level.ALL, null);
        context.updateLoggers();
    }

    public static LogCapture start(String loggerName) {
        return new LogCapture(loggerName);
    }

    public List<LogEvent> errorEvents() {
        return events.stream().filter(e -> Level.ERROR.equals(e.getLevel())).toList();
    }

    @Override
    public void close() {
        loggerConfig.removeAppender(appender.getName());
        appender.stop();
        context.updateLoggers();
    }
}
