package com.payonce;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class PayOnceApplication {
    public static void main(String[] args) {
        SpringApplication.run(PayOnceApplication.class, args);
    }
}
