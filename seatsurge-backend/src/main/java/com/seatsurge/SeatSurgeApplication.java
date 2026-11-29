package com.seatsurge;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class SeatSurgeApplication {
    public static void main(String[] args) {
        SpringApplication.run(SeatSurgeApplication.class, args);
    }
}
