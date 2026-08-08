package com.reaper;

import com.reaper.config.ReaperProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 韭菜收割机 - Binance 现代版。
 * 运行: mvn spring-boot:run -Dspring-boot.run.profiles=paper
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class ReaperApplication {

    public static void main(String[] args) {
        SpringApplication.run(ReaperApplication.class, args);
    }
}
