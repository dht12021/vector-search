package com.vectorsearch.infra.embedding;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.vectorsearch.config.EmbeddingProperties;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

/**
 * OpenAI 兼容接口的向量化客户端测试。
 *
 * <p>用 MockRestServiceServer 模拟服务端，不需要真实 key，也不产生调用费用。</p>
 */
class OpenAiEmbeddingServiceTest {

    private EmbeddingProperties props;
    private RestTemplate restTemplate;
    private MockRestServiceServer server;
    private OpenAiEmbeddingService service;

    @BeforeEach
    void setUp() {
        props = new EmbeddingProperties();
        props.setEnabled(true);
        props.setBaseUrl("https://mock.example.com/v1");
        props.setApiKey("sk-test-key");
        props.setModel("text-embedding-3-small");
        props.setDimensions(4);
        props.setBatchSize(2);
        props.setMaxRetries(0);

        restTemplate = new RestTemplate();
        server = MockRestServiceServer.bindTo(restTemplate).build();
        service = new OpenAiEmbeddingService(props, restTemplate);
    }

    @Test
    void embedBatch_shouldSplitIntoBatchesAndKeepOrder() {
        // 3 条文本、batchSize=2，应拆成 2 次请求
        server.expect(requestTo("https://mock.example.com/v1/embeddings"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer sk-test-key"))
                .andRespond(withSuccess(
                        "{\"data\":[{\"index\":0,\"embedding\":[1,0,0,0]},{\"index\":1,\"embedding\":[0,1,0,0]}]}",
                        MediaType.APPLICATION_JSON));

        server.expect(requestTo("https://mock.example.com/v1/embeddings"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(
                        "{\"data\":[{\"index\":0,\"embedding\":[0,0,1,0]}]}",
                        MediaType.APPLICATION_JSON));

        List<float[]> vectors = service.embedBatch(Arrays.asList("第一段", "第二段", "第三段"));

        assertEquals(3, vectors.size());
        assertEquals(1f, vectors.get(0)[0], 1e-6);
        assertEquals(1f, vectors.get(1)[1], 1e-6);
        assertEquals(1f, vectors.get(2)[2], 1e-6);
        server.verify();
    }

    @Test
    void embedBatch_emptyInput_shouldNotCallApi() {
        List<float[]> vectors = service.embedBatch(Collections.<String>emptyList());
        assertEquals(0, vectors.size());
        server.verify();
    }

    @Test
    void dimension_shouldFollowConfig() {
        assertEquals(4, service.dimension());
    }
}
