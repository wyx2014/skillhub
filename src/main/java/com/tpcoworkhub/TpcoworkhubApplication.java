package com.tpcoworkhub;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@MapperScan("com.tpcoworkhub.mapper")
public class TpcoworkhubApplication {

    public static void main(String[] args) {
        SpringApplication.run(TpcoworkhubApplication.class, args);
    }
}
