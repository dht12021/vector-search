package com.vectorsearch.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Embedding 相关配置，对应 application.yml 里的 embedding 节点。
 */
@Data
@Component
@ConfigurationProperties(prefix = "embedding")
public class EmbeddingProperties {

    /**
     * 是否启用真实向量化。false 时使用 NoopEmbeddingService（返回零向量），
     * 方便没拿到 key 时先把链路跑通。
     */
    private boolean enabled = false;

    /** 接口地址，OpenAI 官方是 https://api.openai.com/v1，中转站则填它的 /v1 前缀 */
    private String baseUrl = "https://api.openai.com/v1";

    /** API Key，形如 sk-xxx */
    private String apiKey = "";

    /** 模型名，如 text-embedding-3-small / text-embedding-3-large */
    private String model = "text-embedding-3-small";

    /**
     * 向量维度。text-embedding-3 系列支持通过 dimensions 参数裁剪，
     * 与数据库列长度强相关：维度的字节数 = 维度 × 4，必须 ≤ 列定义长度。
     */
    private int dimensions = 1536;

    /** 单次请求打包多少条文本，OpenAI 建议 16~64 */
    private int batchSize = 32;

    /**
     * 是否在请求体里带 dimensions 参数。
     *
     * <p>text-embedding-3 系列、qwen3 系列支持按需裁剪维度，但 bge-m3 这类模型
     * 不接受该参数，传了会直接返回 400。换模型时记得同步关掉。</p>
     */
    private boolean sendDimensions = true;

    /** 连接超时（毫秒） */
    private int connectTimeout = 10000;

    /** 读取超时（毫秒），批量向量化耗时不短，别给太小 */
    private int readTimeout = 60000;

    /** 失败重试次数（不含首次） */
    private int maxRetries = 2;
}
