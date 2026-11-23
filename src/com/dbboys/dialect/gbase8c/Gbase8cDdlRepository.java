package com.dbboys.dialect.gbase8c;

import com.dbboys.dialect.common.OpenGaussFamilyDdlRepository;

/**
 * GBase 8c DDL export repository. All shared logic lives in {@link OpenGaussFamilyDdlRepository}
 * (including the {@code public} default schema); only GBase 8c-specific hooks would remain here.
 */
public final class Gbase8cDdlRepository extends OpenGaussFamilyDdlRepository {
}
