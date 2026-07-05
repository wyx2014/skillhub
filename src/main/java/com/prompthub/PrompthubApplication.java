package com.prompthub;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
@MapperScan("com.prompthub.mapper")
public class PrompthubApplication {

    public static void main(String[] args) {
        SpringApplication.run(PrompthubApplication.class, args);
    }
}
