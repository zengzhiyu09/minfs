package com.ksyun.campus.metaserver;

import lombok.extern.slf4j.Slf4j;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

@Slf4j
@EnableAsync
@EnableScheduling
@SpringBootApplication
@MapperScan("com.ksyun.campus.metaserver.mapper")
public class MetaServerApplication {
    public static void main(String[] args) {
        SpringApplication.run(MetaServerApplication.class,args);
    }

}
