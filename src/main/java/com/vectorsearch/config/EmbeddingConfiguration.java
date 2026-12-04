package com.vectorsearch.config;

import com.vectorsearch.infra.embedding.EmbeddingService;
import com.vectorsearch.infra.embedding.NoopEmbeddingService;
import com.vectorsearch.infra.embedding.OpenAiEmbeddingService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

/**
 * Embedding 装配。
 *
 * <p>enabled=true 用真实接口，否则退化为占位实现，两种情况下业务代码注入的都只是 EmbeddingService 接口。</p>
 */
@Configuration
public class EmbeddingConfiguration {

    @Bean
    @ConditionalOnProperty(prefix = "embedding", name = "enabled", havingValue = "true")
    public RestTemplate embeddingRestTemplate(EmbeddingProperties props) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(props.getConnectTimeout());
        factory.setReadTimeout(props.getReadTimeout());
        return new RestTemplate(factory);
    }

    @Bean
    @ConditionalOnProperty(prefix = "embedding", name = "enabled", havingValue = "true")
    public EmbeddingService openAiEmbeddingService(EmbeddingProperties props, RestTemplate embeddingRestTemplate) {
        return new OpenAiEmbeddingService(props, embeddingRestTemplate);
    }

    @Bean
    @ConditionalOnMissingBean(EmbeddingService.class)
    public EmbeddingService noopEmbeddingService(EmbeddingProperties props) {
        return new NoopEmbeddingService(props);
    }
}
