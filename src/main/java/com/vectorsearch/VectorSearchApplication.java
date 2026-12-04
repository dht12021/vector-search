package com.vectorsearch;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 素材库向量检索服务启动类。
 *
 * <p>当前仅包含健康检测接口，后续的文档解析、分片、检索能力在此基础上扩展。</p>
 */
@SpringBootApplication
public class VectorSearchApplication {

    public static void main(String[] args) {
        SpringApplication.run(VectorSearchApplication.class, args);
    }
}
