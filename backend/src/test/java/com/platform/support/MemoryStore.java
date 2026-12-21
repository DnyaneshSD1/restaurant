package com.platform.support;

import com.platform.common.storage.ObjectStore;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/** Stands in for object storage, which belongs to another company and is not what these tests check. */
public class MemoryStore implements ObjectStore {
    public final Map<String, byte[]> files = new ConcurrentHashMap<>();

    @Override
    public void put(String key, byte[] content, String contentType) {
        files.put(key, content);
    }

    @Override
    public byte[] get(String key) {
        return files.get(key);
    }

    @TestConfiguration
    public static class Config {
        @Bean
        @Primary
        MemoryStore memoryStore() {
            return new MemoryStore();
        }
    }
}
