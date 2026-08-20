package com.example.devsim.shared.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Enables @Scheduled jobs (auth session purge, lease reaper). CLI mode never schedules. */
@Configuration
@EnableScheduling
@Profile("!cli")
public class SchedulingConfig {
}
