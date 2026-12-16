package com.dbboys.service;

import com.dbboys.core.DatabasePlatformResolver;
import com.dbboys.model.Connect;
import com.dbboys.model.MetadataObjectKind;
import com.dbboys.model.MetadataObjectRef;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Shared lightweight metadata reference entry point for both the metadata tree
 * and migration object lists.
 */
public final class MetadataReferenceService {
    private final DatabasePlatformResolver platformResolver;

    public MetadataReferenceService(DatabasePlatformResolver platformResolver) {
        this.platformResolver = platformResolver;
    }

    public List<MetadataObjectRef> load(Connect connect,
                                        Connection connection,
                                        String databaseName,
                                        MetadataObjectKind kind) throws SQLException {
        if (connect == null || connection == null || kind == null) {
            return List.of();
        }
        List<MetadataObjectRef> references = platformResolver.metadata(connect)
                .getObjectReferences(connection, databaseName, kind);
        return references == null ? List.of() : references;
    }

    public List<String> loadNames(Connect connect,
                                  Connection connection,
                                  String databaseName,
                                  MetadataObjectKind kind) throws SQLException {
        List<String> names = new ArrayList<>();
        for (MetadataObjectRef reference : load(connect, connection, databaseName, kind)) {
            if (reference != null
                    && reference.name() != null
                    && !reference.name().isBlank()) {
                names.add(reference.name());
            }
        }
        return names;
    }
}
