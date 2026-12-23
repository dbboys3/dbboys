package com.dbboys.remote;

import java.util.List;

public final class RemoteInstallField {
    private final String id;
    private final String label;
    private String value;
    private final String description;
    private final List<String> options;

    public RemoteInstallField(String id, String label, String value, String description) {
        this(id, label, value, description, List.of());
    }

    public RemoteInstallField(String id, String label, String value, String description,
                              List<String> options) {
        this.id = id;
        this.label = label;
        this.value = value;
        this.description = description;
        this.options = options == null ? List.of() : List.copyOf(options);
    }

    public String getId() {
        return id;
    }

    public String getLabel() {
        return label;
    }

    public String getValue() {
        return value;
    }

    public void setValue(String value) {
        this.value = value;
    }

    public String getDescription() {
        return description;
    }

    public List<String> getOptions() {
        return options;
    }
}
