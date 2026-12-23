package com.dbboys.ui.controller;

import javafx.collections.ObservableList;
import javafx.collections.ObservableListBase;

import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Backed by String[] instead of ArrayList + ObservableListWrapper; carries edit state,
 * lazy snapshot, changed-column bitset and binary edits directly on the row.
 */
public final class ResultSetRow extends ObservableListBase<String> {
    static final int FLAG_INSERT = 1;
    static final int FLAG_UPDATE = 1 << 1;
    static final int FLAG_DELETE = 1 << 2;

    private String[] values;
    private int editFlags;
    private String[] snapshot;
    private BitSet updatedColumns;
    private Map<Integer, byte[]> binaryEdits;

    public ResultSetRow(int size) {
        this.values = new String[Math.max(0, size)];
    }

    public ResultSetRow(String[] initialValues) {
        this.values = initialValues != null ? initialValues.clone() : new String[0];
    }

    public static ResultSetRow copyOf(ObservableList<String> source) {
        int n = source == null ? 0 : source.size();
        ResultSetRow copy = new ResultSetRow(n);
        for (int i = 0; i < n; i++) {
            copy.values[i] = source.get(i);
        }
        return copy;
    }

    @Override
    public String get(int index) {
        return values[index];
    }

    @Override
    public int size() {
        return values.length;
    }

    @Override
    public String set(int index, String element) {
        String old = values[index];
        values[index] = element;
        modCount++;
        if (!Objects.equals(old, element)) {
            beginChange();
            try {
                nextUpdate(index);
            } finally {
                endChange();
            }
        }
        return old;
    }

    @Override
    public void add(int index, String element) {
        int n = values.length;
        String[] next = new String[n + 1];
        System.arraycopy(values, 0, next, 0, index);
        next[index] = element;
        System.arraycopy(values, index, next, index + 1, n - index);
        values = next;
        modCount++;
        beginChange();
        try {
            nextAdd(index, index + 1);
        } finally {
            endChange();
        }
    }

    @Override
    public String remove(int index) {
        String old = values[index];
        int n = values.length;
        String[] next = new String[n - 1];
        System.arraycopy(values, 0, next, 0, index);
        System.arraycopy(values, index + 1, next, index, n - index - 1);
        values = next;
        modCount++;
        beginChange();
        try {
            nextRemove(index, java.util.Collections.singletonList(old));
        } finally {
            endChange();
        }
        return old;
    }

    @Override
    public void clear() {
        if (values.length > 0) {
            List<String> removed = Arrays.asList(values.clone());
            values = new String[0];
            modCount++;
            beginChange();
            try {
                nextRemove(0, removed);
            } finally {
                endChange();
            }
        }
    }

    void setValueDirect(int index, String value) {
        values[index] = value;
    }

    boolean isPendingInsert() {
        return (editFlags & FLAG_INSERT) != 0;
    }

    boolean isPendingUpdate() {
        return (editFlags & FLAG_UPDATE) != 0;
    }

    boolean isPendingDelete() {
        return (editFlags & FLAG_DELETE) != 0;
    }

    boolean hasPendingDml() {
        return editFlags != 0;
    }

    void markInsert() {
        editFlags |= FLAG_INSERT;
    }

    void markPendingDelete() {
        editFlags = (editFlags & ~FLAG_UPDATE) | FLAG_DELETE;
        updatedColumns = null;
    }

    private void captureSnapshotIfNeeded() {
        if (!isPendingInsert() && snapshot == null) {
            snapshot = values.clone();
        }
    }

    void applyTextEdit(int columnIndex, String newValue) {
        captureSnapshotIfNeeded();
        values[columnIndex] = newValue;
        modCount++;
        editFlags &= ~FLAG_DELETE;
        if (!isPendingInsert()) {
            editFlags |= FLAG_UPDATE;
            if (updatedColumns == null) {
                updatedColumns = new BitSet(Math.max(values.length, columnIndex + 1));
            }
            updatedColumns.set(columnIndex);
        }
    }

    void applyBinaryEdit(int columnIndex, byte[] bytes, String marker) {
        captureSnapshotIfNeeded();
        if (binaryEdits == null) {
            binaryEdits = new HashMap<>();
        }
        binaryEdits.put(columnIndex, bytes);
        values[columnIndex] = marker;
        modCount++;
        if (!isPendingInsert()) {
            editFlags |= FLAG_UPDATE;
            if (updatedColumns == null) {
                updatedColumns = new BitSet(Math.max(values.length, columnIndex + 1));
            }
            updatedColumns.set(columnIndex);
        }
    }

    byte[] binaryEdit(int columnIndex) {
        return binaryEdits == null ? null : binaryEdits.get(columnIndex);
    }

    boolean hasPendingBinaryEdit(int columnIndex) {
        return binaryEdits != null && binaryEdits.containsKey(columnIndex);
    }

    Map<Integer, byte[]> binaryEditsMap() {
        return binaryEdits;
    }

    List<String> snapshotAsList() {
        return snapshot == null ? null : Arrays.asList(snapshot);
    }

    boolean hasPendingUpdatedColumn(int columnIndex) {
        return updatedColumns != null && updatedColumns.get(columnIndex);
    }

    void clearStateAfterSave() {
        editFlags = 0;
        snapshot = null;
        updatedColumns = null;
        binaryEdits = null;
    }

    void revertOnCancel() {
        if (!isPendingInsert()) {
            if (snapshot != null) {
                System.arraycopy(snapshot, 0, values, 0, values.length);
            }
            clearStateAfterSave();
        }
    }
}
