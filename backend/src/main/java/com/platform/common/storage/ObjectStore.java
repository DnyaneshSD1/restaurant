package com.platform.common.storage;

/** Where files live. The database keeps only their keys. */
public interface ObjectStore {
    void put(String key, byte[] content, String contentType);

    byte[] get(String key);
}
