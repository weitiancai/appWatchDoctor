package com.appwatchdoctor;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

import com.appwatchdoctor.config.AppProperties;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(AppProperties.class)
public class WatchDoctorApplication {
    public static void main(String[] args) {
        SpringApplication.run(WatchDoctorApplication.class, args);
    }
}
