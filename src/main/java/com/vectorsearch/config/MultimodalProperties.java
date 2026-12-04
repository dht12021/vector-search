package com.vectorsearch.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 多模态图片描述配置，对应 application.yml 里的 multimodal 节点。
 *
 * <p>与 OCR 的分工：OCR 负责"把字读出来"，多模态负责"看懂这是什么图"。
 * 公章、手写签名、施工现场照片、复杂的流程图，OCR 一个字也拿不到（公章实测返回 901），
 * 只有多模态能给出"XX 公司红色圆形印章""外墙脚手架搭设现场"这类描述。</p>
 *
 * <p>接口是 OpenAI 兼容的 chat/completions，请求头 {@code Authorization: Bearer <secret>}，
 * 图片走 {@code image_url} 字段传 base64 data URL，不需要先把图传到公网。</p>
 *
 * <p>结果写进 {@code material_image.caption} 和 {@code image_kind}，
 * caption 同样并入该片段的 {@code content_tokens}，和 OCR 文本互补。</p>
 */
@Data
@Component
@ConfigurationProperties(prefix = "multimodal")
public class MultimodalProperties {

    /** 是否启用。关掉时入库照常，只是图片没有 caption */
    private boolean enabled = true;

    /** 接口地址，OpenAI 兼容的 chat/completions */
    private String url = "https://api.aitext.cn/vllmgw/v1/chat/completions";

    /** 鉴权密钥，放进 Authorization: Bearer */
    private String secret = "";

    /** 模型名，网关侧传 general 由它自己路由 */
    private String model = "general";

    /** 连接超时（毫秒） */
    private int connectTimeout = 30000;

    /** 读取超时（毫秒），实测单张图 0.7 秒左右，留足余量 */
    private int readTimeout = 60000;

    /** 失败重试次数（不含首次） */
    private int maxRetries = 1;

    /**
     * 单个文件最多描述几张图，超过的只跑 OCR。
     *
     * <p>防的是"一份 200 页标书里有 50 张图"：每张 0.7 秒虽不多，
     * 但叠加 OCR 和裁片会让入库从分钟级拖到十分钟以上，而且大部分是装饰图。</p>
     */
    private int maxImagesPerFile = 10;

    /** 单条 caption 截断长度，对应表字段 nvarchar(500) */
    private int maxTextLength = 500;

    /** 传给模型前把长边缩到这个像素，防大图 base64 撑爆请求体 */
    private int maxImageSide = 1600;

    /** 宽或高小于该像素视为装饰图，两张都不跑 */
    private int minImageSide = 64;

    /** 面积小于该像素数视为装饰图（logo、分隔线） */
    private int minImageArea = 8000;

    /**
     * OCR 已经拿到足够文字时用的提问模板：只问用途/类型，别复述文字。
     *
     * <p>实测直接用"描述这张图"，对身份证会回"姓名陆扬，号码 xxx"——这些 OCR 全有，
     * caption 白白占了 500 字空间，对检索零增量。改成问"在投标文件里用来证明什么"，
     * 才能产出"法定代表人身份证明用的身份证扫描件"这种真正补充的信息。</p>
     */
    private String promptWhenText =
            "这张图里的文字已经被 OCR 识别过了，请不要复述文字内容。"
            + "请判断它在投标文件里的用途或类型，只输出 JSON，格式为 "
            + "{\"kind\":\"text\",\"caption\":\"不超过40字的中文说明\"}。"
            + "kind 只能是 text / seal / photo / diagram / table / other 之一；"
            + "caption 写用途和类型，例如\"法定代表人身份证明用的身份证扫描件\"。只输出 JSON，不要任何解释。";

    /**
     * OCR 没拿到字（或只有零星几个字）时用的提问模板：让它描述内容。
     *
     * <p>这一类正是 OCR 的盲区：公章是全艺术字（接口直接 901），
     * 施工现场照片根本没有字，流程图只有框里的标签、没有箭头关系。</p>
     */
    private String promptWhenNoText =
            "请判断这张图是什么，只输出 JSON，格式为 "
            + "{\"kind\":\"seal\",\"caption\":\"不超过40字的中文说明\"}。"
            + "kind 只能是 text / seal / photo / diagram / table / other 之一。"
            + "若是印章，caption 必须写出印章上的公司全称；"
            + "若是照片，写清拍摄对象和场景；"
            + "若是流程图或结构图，写清主题和层级关系。只输出 JSON，不要任何解释。";

    /**
     * OCR 结果有效字数达到这个数，就认为"字已经读全了"，走 promptWhenText。
     *
     * <p>15 是实测定的：公章可能零散识别出一两个字（"公"），
     * 证件、证书、合同扫描页都在 30 字以上。</p>
     */
    private int textEnoughChars = 15;
}
