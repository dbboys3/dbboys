package com.dbboys.core;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;

/**
 * DDL 导出输出端：逐段接收 DDL 文本（内存拼接或文件写入等实现）。
 * 写失败抛 {@link UncheckedIOException}，由导出边界统一解包处理。
 */
@FunctionalInterface
public interface DdlSink {

    void append(String text);

    static DdlSink of(StringBuilder target) {
        return target::append;
    }

    static DdlSink of(Writer writer) {
        return text -> {
            try {
                writer.write(text);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        };
    }

    /**
     * pre 块逐块拆分外键到 post（与整库导出的 separateForeignKeys 同口径，按产出块应用）；
     * 不支持拆分的库（SQLite）原样透传。
     */
    static DdlSink separatingForeignKeys(String dbType, DdlSink preSink, DdlSink postSink) {
        if (!ForeignKeyDdlSplitter.supportsSeparatedForeignKeys(dbType)) {
            return preSink;
        }
        return text -> {
            ForeignKeyDdlSplitter.Parts parts = ForeignKeyDdlSplitter.split(text);
            if (!parts.preDataSql().isEmpty()) {
                preSink.append(parts.preDataSql());
            }
            if (!parts.postDataSql().isEmpty()) {
                postSink.append(parts.postDataSql());
            }
        };
    }
}
