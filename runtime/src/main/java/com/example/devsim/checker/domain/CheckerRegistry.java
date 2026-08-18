package com.example.devsim.checker.domain;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Exact-resolution registry: a check is runnable only if {@code type + checkerVersion}
 * resolves to a registered implementation.
 */
@Component
public class CheckerRegistry {

    private final Map<Key, Checker<?>> checkers = new ConcurrentHashMap<>();

    public CheckerRegistry(List<Checker<?>> discovered) {
        discovered.forEach(this::register);
    }

    public void register(Checker<?> checker) {
        Key key = new Key(checker.type(), checker.apiVersion());
        Checker<?> previous = checkers.putIfAbsent(key, checker);
        if (previous != null && previous != checker) {
            throw new IllegalStateException("Duplicate checker registration for " + key);
        }
    }

    public Optional<Checker<?>> resolve(String type, int version) {
        return Optional.ofNullable(checkers.get(new Key(type, version)));
    }

    public boolean exists(String type, int version) {
        return checkers.containsKey(new Key(type, version));
    }

    public Map<Key, Checker<?>> all() {
        return Map.copyOf(checkers);
    }

    public record Key(String type, int version) {
        @Override
        public String toString() {
            return type + "@" + version;
        }
    }
}
