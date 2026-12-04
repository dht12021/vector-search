package com.vectorsearch.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 图片文字识别（OCR）配置，对应 application.yml 里的 ocr 节点。
 *
 * <p>识别的结果写进 {@code material_image.ocr_text}，并并入该片段的
 * {@code content_tokens}，这样"身份证号""公章上的公司名"这类只存在于像素里的字
 * 也能被全文检索命中——正文里根本没写过这些字，靠正文是搜不到的。</p>
 */
@Data
@Component
@ConfigurationProperties(prefix = "ocr")
public class OcrProperties {

    /** 是否启用。关掉时入库照常，只是图片没有 ocr_text */
    private boolean enabled = true;

    /** 识别接口地址，multipart/form-data 上传，字段名 file */
    private String url = "https://api.aitext.cn/dxocr3/api";

    /** 接口鉴权头 x-secret */
    private String secret = "";

    /** 连接超时（毫秒） */
    private int connectTimeout = 60000;

    /** 读取超时（毫秒），单张图通常几秒，大图慢一些 */
    private int readTimeout = 60000;

    /**
     * 识别失败重试次数（不含首次）。
     *
     * <p>小图偶尔会失败，重试一次基本能过；重试太多会让大批量入库变得很慢。</p>
     */
    private int maxRetries = 1;

    /** 入库时同时识别的图片数上限，0 表示不限制（串行跑） */
    private int maxImagesPerFile = 0;

    /** 单张图识别结果截断长度，避免异常返回把字段撑爆 */
    private int maxTextLength = 2000;
}
