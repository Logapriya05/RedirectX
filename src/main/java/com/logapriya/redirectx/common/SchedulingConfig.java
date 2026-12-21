package com.logapriya.redirectx.common;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Background jobs (outbox publisher, cache-retry, purges). Integration tests switch this off
 * (app.scheduling.enabled=false) and call the jobs directly, so a job from one cached test
 * context cannot interfere with another test's data.
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "app.scheduling.enabled", havingValue = "true", matchIfMissing = true)
public class SchedulingConfig {
}
