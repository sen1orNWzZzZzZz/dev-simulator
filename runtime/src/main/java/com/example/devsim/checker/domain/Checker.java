package com.example.devsim.checker.domain;

/**
 * Checker SPI. Implementations are trusted platform code (Spring components or signed
 * plugins); task YAML can only reference a registered {@link #type()} and
 * {@link #apiVersion()} pair.
 *
 * @param <P> strongly typed parameter object, bound from YAML params via its schema
 */
public interface Checker<P> {

    /** Registered type, e.g. {@code redis.config}. */
    String type();

    /** Parameter contract version; combined with {@link #type()} for exact resolution. */
    int apiVersion();

    /** Strongly typed params class used to bind and validate YAML {@code params}. */
    Class<P> parameterType();

    /** Executes the check. Must be idempotent and respect ctx limits. */
    CheckResult execute(CheckContext context, P params);
}
