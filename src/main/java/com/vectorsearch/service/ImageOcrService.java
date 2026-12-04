package com.vectorsearch.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vectorsearch.config.OcrProperties;
import java.nio.charset.StandardCharsets;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestTemplate;

/**
 * 图片文字识别。
 *
 * <p>标书里"身份证复印件""营业执照""公章"这类图，真正有用的字全在像素里，
 * 正文一个字都没写。不做识别的话，搜"身份证号""某某公司"根本搜不到这张图。</p>
 *
 * <p>接口是 multipart/form-data 上传，字段名 {@code file}，鉴权走请求头 {@code x-secret}，
 * 返回里 {@code status="000"} 表示成功，{@code results} 是"按行分组"的识别结果数组。</p>
 *
 * <p>识别失败一律返回空串，绝不抛异常打断入库——一张图识别不出来，
 * 不该让整份文档入不了库。</p>
 */
@Slf4j
@Service
public class ImageOcrService {

    private final OcrProperties props;

    private final RestTemplate restTemplate;

    private final ObjectMapper objectMapper = new ObjectMapper();

    public ImageOcrService(OcrProperties props) {
        this.props = props;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(props.getConnectTimeout());
        factory.setReadTimeout(props.getReadTimeout());
        this.restTemplate = new RestTemplate(factory);
    }

    /**
     * 识别一张图里的文字。
     *
     * @param data     图片字节
     * @param fileName 文件名（接口按扩展名判断格式，必须带对的后缀）
     * @return 识别出的文字，按行用空格连起来；识别不出来返回空串
     */
    public String recognize(byte[] data, String fileName) {
        if (!props.isEnabled() || data == null || data.length == 0) {
            return "";
        }
        for (int attempt = 0; attempt <= props.getMaxRetries(); attempt++) {
            try {
                String body = post(data, fileName);
                String text = parse(body);
                if (!text.isEmpty()) {
                    return text;
                }
                log.debug("图片 OCR 返回空结果：{}", fileName);
                return "";
            } catch (Exception e) {
                if (attempt == props.getMaxRetries()) {
                    log.warn("图片 OCR 失败，跳过该图 {}：{}", fileName, e.getMessage());
                    return "";
                }
            }
        }
        return "";
    }

    /** multipart 上传并拿回原始响应 */
    private String post(byte[] data, String fileName) {
        MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
        form.add("file", new ByteArrayResource(data) {
            @Override
            public String getFilename() {
                return fileName;
            }
        });

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        if (props.getSecret() != null && !props.getSecret().isEmpty()) {
            headers.set("x-secret", props.getSecret());
        }

        HttpEntity<MultiValueMap<String, Object>> request = new HttpEntity<>(form, headers);
        ResponseEntity<String> response = restTemplate.postForEntity(props.getUrl(), request, String.class);
        if (response.getBody() == null) {
            throw new IllegalStateException("OCR 接口没有返回内容");
        }
        return response.getBody();
    }

    /**
     * 解析识别结果。
     *
     * <p>实际返回形如 {@code {"status":"000","results":[[{"text":"中华人民共和国"},…],…]}}，
     * 外层数组按行分组，但也见过直接摊平成一维数组的实现，两种都兼容。</p>
     */
    private String parse(String body) throws Exception {
        JsonNode root = objectMapper.readTree(body.getBytes(StandardCharsets.UTF_8));
        String status = root.path("status").asText("");
        if (!"000".equals(status)) {
            log.debug("OCR 返回状态异常：{}，msg={}", status, root.path("msg").asText(""));
            return "";
        }

        StringBuilder sb = new StringBuilder();
        JsonNode results = root.path("results");
        if (results.isArray()) {
            for (JsonNode block : results) {
                if (block.isArray()) {
                    for (JsonNode item : block) {
                        appendText(sb, item.path("text").asText(""));
                    }
                } else {
                    appendText(sb, block.path("text").asText(""));
                }
            }
        }

        String text = sb.toString().trim();
        int max = props.getMaxTextLength();
        return text.length() <= max ? text : text.substring(0, max);
    }

    private void appendText(StringBuilder sb, String text) {
        if (text != null && !text.trim().isEmpty()) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(text.trim());
        }
    }
}
