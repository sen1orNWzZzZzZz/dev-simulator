package com.example.devsim.shared.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableAsync;

/** Async executor for sandbox provisioning (off the request thread, outside DB transactions). */
@Configuration
@EnableAsync
@Profile("!cli")
public class AsyncConfig {
}
