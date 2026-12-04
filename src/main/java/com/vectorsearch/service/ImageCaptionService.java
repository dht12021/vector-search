package com.vectorsearch.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.vectorsearch.config.MultimodalProperties;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import javax.imageio.ImageIO;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

/**
 * 图片语义描述（多模态）。
 *
 * <p>与 {@link ImageOcrService} 的分工：OCR 负责"把字读出来"，本类负责"看懂这是什么图"。
 * 公章、手写签名、施工现场照片、复杂的流程图，OCR 一个字也拿不到（公章实测返回 901），
 * 只有本类能给出"XX 公司红色圆形印章""外墙脚手架搭设现场"这类描述。</p>
 *
 * <p>接口是 OpenAI 兼容的 chat/completions，图片以 base64 data URL 塞进 {@code image_url}，
 * 不需要先把图传到公网——标书素材库的图全在本地磁盘上，这一点是能不能用的前提。</p>
 *
 * <p>提问方式按 OCR 结果分成两套：OCR 已经把字读全的图，只问"用途/类型"，
 * 不让它复述文字；OCR 读不出字的，才让它描述内容。原因见
 * {@link MultimodalProperties#getPromptWhenText()}。</p>
 *
 * <p>任何失败都返回空 caption，绝不抛异常打断入库——一张图看不懂，不该让整份文档入不了库。</p>
 */
@Slf4j
@Service
public class ImageCaptionService {

    /** 原图小于这个字节数且格式通用时，直接原样上传，省一次重编码 */
    private static final long RAW_PASSTHROUGH_BYTES = 3L * 1024 * 1024;

    private final MultimodalProperties props;

    private final RestTemplate restTemplate;

    private final ObjectMapper objectMapper = new ObjectMapper();

    public ImageCaptionService(MultimodalProperties props) {
        this.props = props;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(props.getConnectTimeout());
        factory.setReadTimeout(props.getReadTimeout());
        this.restTemplate = new RestTemplate(factory);
    }

    /** 单个文件最多描述几张图，供入库流程做配额控制 */
    public int maxImagesPerFile() {
        return props.getMaxImagesPerFile();
    }

    /**
     * 描述一张图。
     *
     * @param data     图片字节
     * @param mimeType 内容类型，如 image/png，用于 data URL 前缀
     * @param width    像素宽，未知传 null 或 0
     * @param height   像素高，未知传 null 或 0
     * @param ocrText  这张图的 OCR 结果，用来决定提问方式（可为空串）
     * @return 描述结果，含 kind 和 caption；跳过或失败时两者都为空
     */
    public CaptionResult describe(byte[] data, String mimeType, Integer width, Integer height, String ocrText) {
        CaptionResult result = new CaptionResult();
        if (!props.isEnabled() || data == null || data.length == 0) {
            return result;
        }
        // 装饰图直接跳过：logo、分隔线、小图标跑多模态只会产出"这是一个小图标"这种噪声
        if (isDecoration(width, height)) {
            result.setKind("skip");
            return result;
        }

        Prepared prepared = prepare(data, mimeType);
        if (prepared == null) {
            // EMF/WMF 等 AWT 解不了的格式，网关也不认，直接标记
            log.debug("图片格式无法解码，跳过多模态：{}", mimeType);
            result.setKind("unsupported");
            return result;
        }

        boolean textEnough = meaningfulLength(ocrText) >= props.getTextEnoughChars();
        String prompt = textEnough ? props.getPromptWhenText() : props.getPromptWhenNoText();

        for (int attempt = 0; attempt <= props.getMaxRetries(); attempt++) {
            try {
                long start = System.currentTimeMillis();
                String body = post(prepared, prompt);
                long cost = System.currentTimeMillis() - start;
                String content = parseContent(body);
                if (content == null || content.isEmpty()) {
                    log.debug("多模态返回空内容，跳过该图");
                    return result;
                }
                fill(result, content);
                // OCR 已经读出足够文字，本质就是"文字型图"。模型偶尔会把证件扫描件说成 photo，
                // 这时以 OCR 的事实为准：只有印章、表格这两种情况它比 OCR 更可靠，才采信模型。
                if (textEnough && !"seal".equals(result.getKind()) && !"table".equals(result.getKind())) {
                    result.setKind("text");
                }
                log.info("多模态描述完成：kind={} 耗时 {}ms caption={}", result.getKind(), cost, result.getCaption());
                return result;
            } catch (Exception e) {
                if (attempt == props.getMaxRetries()) {
                    log.warn("多模态描述失败，跳过该图：{}", e.getMessage());
                    return result;
                }
                log.debug("多模态第 {} 次失败，重试：{}", attempt + 1, e.getMessage());
            }
        }
        return result;
    }

    /** 是否装饰图：尺寸已知且过小时判定 */
    private boolean isDecoration(Integer width, Integer height) {
        if (width == null || height == null || width <= 0 || height <= 0) {
            return false;
        }
        if (width < props.getMinImageSide() || height < props.getMinImageSide()) {
            return true;
        }
        return (long) width * height < props.getMinImageArea();
    }

    /** OCR 有效字数：去掉空白和标点后的字符数 */
    private int meaningfulLength(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        int count = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (!Character.isWhitespace(c) && c != '，' && c != '。' && c != ',' && c != '.'
                    && c != '、' && c != '；' && c != ';' && c != '：' && c != ':') {
                count++;
            }
        }
        return count;
    }

    /**
     * 准备上传用的字节：小图且格式通用就原样传，大图缩到长边上限再编码成 PNG。
     *
     * <p>为什么要缩：439MB 那类标书里的图可能有几 MB，base64 后体积再涨 1.4 倍，
     * 直接把请求体撑爆、连接超时。</p>
     *
     * @return null 表示格式无法解码
     */
    private Prepared prepare(byte[] data, String mimeType) {
        String mime = normalizeMime(mimeType);
        int maxSide = props.getMaxImageSide();
        if (data.length <= RAW_PASSTHROUGH_BYTES && mime != null) {
            try {
                BufferedImage img = ImageIO.read(new ByteArrayInputStream(data));
                if (img != null && Math.max(img.getWidth(), img.getHeight()) <= maxSide) {
                    return new Prepared(data, mime);
                }
            } catch (Exception ignored) {
                // 读不出来就走下面的重编码路径
            }
        }
        try {
            BufferedImage src = ImageIO.read(new ByteArrayInputStream(data));
            if (src == null) {
                return null;
            }
            int w = src.getWidth();
            int h = src.getHeight();
            int longSide = Math.max(w, h);
            BufferedImage target = src;
            if (longSide > maxSide) {
                double scale = (double) maxSide / longSide;
                int nw = Math.max(1, (int) Math.round(w * scale));
                int nh = Math.max(1, (int) Math.round(h * scale));
                target = new BufferedImage(nw, nh, BufferedImage.TYPE_INT_RGB);
                target.getGraphics().drawImage(src, 0, 0, nw, nh, null);
                log.debug("图片过大已缩放：{}x{} -> {}x{}", w, h, nw, nh);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(target, "png", out);
            return new Prepared(out.toByteArray(), "image/png");
        } catch (Exception e) {
            log.debug("图片预处理失败：{}", e.getMessage());
            return mime != null ? new Prepared(data, mime) : null;
        }
    }

    /** 把内容类型收敛成 data URL 能用的几种 */
    private String normalizeMime(String mimeType) {
        if (mimeType == null || mimeType.isEmpty()) {
            return null;
        }
        String lower = mimeType.toLowerCase();
        if (lower.startsWith("image/")) {
            return lower;
        }
        return null;
    }

    /** 发请求，拿回原始响应 */
    private String post(Prepared prepared, String prompt) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("model", props.getModel());
        root.put("stream", false);
        ArrayNode messages = root.putArray("messages");
        ObjectNode message = messages.addObject();
        message.put("role", "user");
        ArrayNode content = message.putArray("content");
        ObjectNode textPart = content.addObject();
        textPart.put("type", "text");
        textPart.put("text", prompt);
        ObjectNode imagePart = content.addObject();
        imagePart.put("type", "image_url");
        String dataUrl = "data:" + prepared.getMime() + ";base64,"
                + Base64.getEncoder().encodeToString(prepared.getBytes());
        imagePart.putObject("image_url").put("url", dataUrl);

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (props.getSecret() != null && !props.getSecret().isEmpty()) {
            headers.set("Authorization", "Bearer " + props.getSecret());
        }
        HttpEntity<String> request = new HttpEntity<>(
                new String(root.toString().getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8), headers);

        ResponseEntity<String> response = restTemplate.postForEntity(props.getUrl(), request, String.class);
        if (response.getBody() == null) {
            throw new IllegalStateException("多模态接口没有返回内容");
        }
        return response.getBody();
    }

    /** 取 choices[0].message.content */
    private String parseContent(String body) throws Exception {
        JsonNode root = objectMapper.readTree(body.getBytes(StandardCharsets.UTF_8));
        JsonNode choices = root.path("choices");
        if (!choices.isArray() || choices.size() == 0) {
            return null;
        }
        String content = choices.get(0).path("message").path("content").asText("");
        return content.trim();
    }

    /**
     * 把模型输出填进结果。
     *
     * <p>模型偶尔会套 markdown 代码块或用中文引号，所以先剥壳再取第一个
     * {@code {} 区间；实在解析不出来，就把整段当 caption、kind 记 other，
     * 宁可标签不准也不能丢掉描述。</p>
     */
    private void fill(CaptionResult result, String content) {
        String json = extractJson(content);
        if (json != null) {
            try {
                JsonNode node = objectMapper.readTree(json);
                String kind = node.path("kind").asText("").trim().toLowerCase();
                String caption = node.path("caption").asText("").trim();
                if (!kind.isEmpty()) {
                    result.setKind(kind);
                }
                if (!caption.isEmpty()) {
                    result.setCaption(truncate(caption));
                    return;
                }
            } catch (Exception ignored) {
                // 落到下面的兜底
            }
        }
        result.setKind(result.getKind().isEmpty() ? "other" : result.getKind());
        result.setCaption(truncate(stripFence(content)));
    }

    /** 从回复里抠出第一个 {...} 片段 */
    private String extractJson(String content) {
        String s = stripFence(content);
        int from = s.indexOf('{');
        int to = s.lastIndexOf('}');
        if (from < 0 || to <= from) {
            return null;
        }
        return s.substring(from, to + 1);
    }

    /** 去掉 ```json ... ``` 包裹 */
    private String stripFence(String content) {
        String s = content.trim();
        if (s.startsWith("```")) {
            int first = s.indexOf('\n');
            if (first > 0) {
                s = s.substring(first + 1);
            }
            if (s.endsWith("```")) {
                s = s.substring(0, s.length() - 3);
            }
        }
        return s.trim();
    }

    private String truncate(String text) {
        String t = text.trim();
        int max = props.getMaxTextLength();
        return t.length() <= max ? t : t.substring(0, max);
    }

    /** 预处理后的上传素材 */
    private static class Prepared {

        private final byte[] bytes;

        private final String mime;

        Prepared(byte[] bytes, String mime) {
            this.bytes = bytes;
            this.mime = mime;
        }

        byte[] getBytes() {
            return bytes;
        }

        String getMime() {
            return mime;
        }
    }

    /** 描述结果 */
    @Data
    public static class CaptionResult {

        /** 图片类型：text/seal/photo/diagram/table/other/skip/unsupported */
        private String kind = "";

        /** 一句话描述，失败或跳过时为空 */
        private String caption = "";
    }
}
