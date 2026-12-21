package com.logapriya.redirectx.support;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * One container of each kind per test JVM (singleton pattern), shared by every integration test
 * class. Started lazily so test classes that do not need Kafka never pay for it.
 */
public final class Containers {

    private Containers() {}

    public static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>(DockerImageName.parse("postgres:16-alpine")).withDatabaseName("redirectx");

    public static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:7-alpine")).withExposedPorts(6379);

    private static KafkaContainer kafka;

    static {
        POSTGRES.start();
        REDIS.start();
    }

    public static synchronized KafkaContainer kafka() {
        if (kafka == null) {
            kafka = new KafkaContainer(DockerImageName.parse("apache/kafka:3.9.1"));
            kafka.start();
        }
        return kafka;
    }
}
