package com.aicoach.backend.service.queue;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@ConfigurationProperties("aicoach.queue")
public record QueueSettings(
        @DefaultValue("19126") int port,
        @DefaultValue("30") int capacity,
        @DefaultValue("6") int perOwner,
        @DefaultValue("120") int waitSeconds,
        @DefaultValue("600") int jobSeconds,
        @DefaultValue("45") int leaseSeconds,
        @DefaultValue("3") int attempts) {
    public QueueSettings {
        if (port < 1 || port > 65535 || capacity < 2 || capacity > 1000 || perOwner < 1
                || perOwner >= capacity || waitSeconds < 1 || jobSeconds < waitSeconds
                || jobSeconds > 3600 || leaseSeconds < 36 || attempts < 1 || attempts > 10)
            throw new IllegalArgumentException("Invalid judge queue configuration");
    }
}

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "aicoach.queue.enabled", havingValue = "true")
@EnableConfigurationProperties(QueueSettings.class)
class QueueConfiguration {}
