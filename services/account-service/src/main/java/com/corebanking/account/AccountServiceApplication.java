package com.corebanking.account;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class AccountServiceApplication {

    public static void main(String[] args) {
        // A bank service must not phone home: switch off Liquibase usage analytics unless set explicitly.
        if (System.getProperty("liquibase.analytics.enabled") == null && System.getenv("LIQUIBASE_ANALYTICS_ENABLED") == null) {
            System.setProperty("liquibase.analytics.enabled", "false");
        }
        SpringApplication.run(AccountServiceApplication.class, args);
    }
}
