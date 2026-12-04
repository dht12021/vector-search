package com.vectorsearch.infra.embedding;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vectorsearch.config.EmbeddingProperties;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;

/**
 * OpenAI 兼容接口的向量化实现。
 *
 * <p>兼容 OpenAI 官方、以及各类 /v1/embeddings 风格的中转站。</p>
 */
@Slf4j
public class OpenAiEmbeddingService implements EmbeddingService {

    private static final String EMBEDDINGS_PATH = "/embeddings";

    private final EmbeddingProperties props;
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public OpenAiEmbeddingService(EmbeddingProperties props, RestTemplate restTemplate) {
        this.props = props;
        this.restTemplate = restTemplate;
    }

    @Override
    public float[] embed(String text) {
        if (!StringUtils.hasText(text)) {
            throw new IllegalArgumentException("待向量化文本不能为空");
        }
        List<float[]> result = embedBatch(Collections.singletonList(text));
        return result.get(0);
    }

    @Override
    public List<float[]> embedBatch(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return Collections.emptyList();
        }
        // 过滤空文本会打乱顺序，因此这里保留占位：空文本用空格代替，保证下标一一对应
        List<float[]> vectors = new ArrayList<>(texts.size());
        int batchSize = props.getBatchSize() > 0 ? props.getBatchSize() : 32;

        for (int from = 0; from < texts.size(); from += batchSize) {
            int to = Math.min(from + batchSize, texts.size());
            List<String> batch = new ArrayList<>(to - from);
            for (int i = from; i < to; i++) {
                String t = texts.get(i);
                batch.add(StringUtils.hasText(t) ? t : " ");
            }
            vectors.addAll(requestWithRetry(batch));
        }
        log.debug("批量向量化完成，共 {} 条，维度 {}", texts.size(), props.getDimensions());
        return vectors;
    }

    @Override
    public int dimension() {
        return props.getDimensions();
    }

    /**
     * 带重试的批量请求。
     *
     * <p>只对限流（429）和服务端错误（5xx）重试，参数错误（400/401）重试没有意义。</p>
     */
    private List<float[]> requestWithRetry(List<String> batch) {
        int attempts = props.getMaxRetries() + 1;
        RuntimeException last = null;

        for (int i = 0; i < attempts; i++) {
            try {
                return doRequest(batch);
            } catch (HttpStatusCodeException e) {
                int status = e.getRawStatusCode();
                last = e;
                boolean retryable = status == HttpStatus.TOO_MANY_REQUESTS.value() || status >= 500;
                log.warn("向量化请求失败 status={}，第 {}/{} 次", status, i + 1, attempts);
                if (!retryable || i == attempts - 1) {
                    throw new IllegalStateException("向量化接口返回 " + status + "：" + brief(e.getResponseBodyAsString()), e);
                }
            } catch (Exception e) {
                last = new IllegalStateException("向量化请求异常：" + e.getMessage(), e);
                log.warn("向量化请求异常，第 {}/{} 次：{}", i + 1, attempts, e.getMessage());
                if (i == attempts - 1) {
                    throw last;
                }
            }
            sleepBackoff(i);
        }
        throw last == null ? new IllegalStateException("向量化失败") : last;
    }

    /** 单次 HTTP 调用 */
    private List<float[]> doRequest(List<String> batch) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", props.getModel());
        body.put("input", batch);
        // text-embedding-3 系列支持用 dimensions 裁剪维度；bge-m3 等模型传了会 400，用配置开关控制
        if (props.isSendDimensions() && props.getDimensions() > 0) {
            body.put("dimensions", props.getDimensions());
        }
        // 明确要浮点数组，避免部分网关默认返回 base64 的 float 编码
        body.put("encoding_format", "float");

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(props.getApiKey());

        HttpEntity<String> request = new HttpEntity<>(objectMapper.writeValueAsString(body), headers);
        String url = trimTrailingSlash(props.getBaseUrl()) + EMBEDDINGS_PATH;

        ResponseEntity<String> response = restTemplate.postForEntity(url, request, String.class);
        return parse(response.getBody(), batch.size());
    }

    /** 解析响应，按 index 排序后返回，防止网关乱序 */
    private List<float[]> parse(String json, int expectedSize) throws Exception {
        JsonNode root = objectMapper.readTree(json);
        JsonNode data = root.get("data");
        if (data == null || !data.isArray() || data.size() != expectedSize) {
            throw new IllegalStateException("向量化返回条数与请求不一致：" + (data == null ? "null" : data.size())
                    + " / " + expectedSize + "，响应片段：" + brief(json));
        }

        List<float[]> result = new ArrayList<>(Collections.nCopies(expectedSize, (float[]) null));
        for (JsonNode item : data) {
            int index = item.has("index") ? item.get("index").asInt() : 0;
            JsonNode embedding = item.get("embedding");
            if (embedding == null || !embedding.isArray()) {
                throw new IllegalStateException("响应缺少 embedding 字段：" + brief(json));
            }
            float[] vec = new float[embedding.size()];
            for (int i = 0; i < vec.length; i++) {
                vec[i] = (float) embedding.get(i).asDouble();
            }
            if (props.getDimensions() > 0 && vec.length != props.getDimensions()) {
                throw new IllegalStateException("向量维度不符：期望 " + props.getDimensions() + "，实际 " + vec.length);
            }
            // index 可能缺省，按顺序回填
            int target = (index >= 0 && index < expectedSize) ? index : 0;
            while (target < expectedSize && result.get(target) != null) {
                target++;
            }
            if (target >= expectedSize) {
                throw new IllegalStateException("响应 index 异常，无法定位向量位置");
            }
            result.set(target, vec);
        }

        for (int i = 0; i < result.size(); i++) {
            if (result.get(i) == null) {
                throw new IllegalStateException("第 " + i + " 条向量缺失");
            }
        }
        return result;
    }

    private static String trimTrailingSlash(String url) {
        return url != null && url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    private static String brief(String text) {
        if (text == null) {
            return "";
        }
        return text.length() <= 200 ? text : text.substring(0, 200) + "...";
    }

    private static void sleepBackoff(int attempt) {
        try {
            Thread.sleep(500L * (1L << attempt));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
