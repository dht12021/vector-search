package com.vectorsearch.split;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 切分参数，对应 application.yml 的 split 节点。
 *
 * <p>这几个值是拍脑袋的起点，必须拿真实文档跑完看 SplitReport 再调。</p>
 */
@Data
@Component
@ConfigurationProperties(prefix = "split")
public class SplitProperties {

    /** 小于该字数的片段并入前一个片段，避免出现“详见附件。”这种碎片 */
    private int minChars = 80;

    /** 大于该字数的片段二次切分，避免一个向量代表几千字 */
    private int maxChars = 1200;

    /** 二次切分时的重叠字数，防止关键句正好落在切口上 */
    private int overlapChars = 120;

    /** 标题路径是否以文件名开头，如 "售后服务方案 > 2、响应时效" */
    private boolean includeFileName = true;

    /**
     * 认作标题的最大字数，超过就按正文处理。
     *
     * <p>原来设 40，实测标书标题经常更啰嗦——"（三）投标人资格要求及需提供的证明材料清单及格式"
     * 就已经 33 字，再加个后缀就破 40，于是整节被打回正文、并进上一节，层级错位。
     * 60 字足够覆盖绝大多数标题，同时靠"句尾不得有句读"继续挡住长句。</p>
     */
    private int maxHeadingLength = 60;

    /**
     * 交付整章时的字数上限。
     *
     * <p>检索按末级小节切，便于精确命中；但用户真正要复用的是"一整节"——
     * 说"供货方案"时，他要的是（1）(2)(3) 全带上，不是其中三段话。
     * 下载时会沿标题路径向上合并，直到再加一层就超过这个字数为止。</p>
     *
     * <p>3000 字约等于 A4 三页，是"一次性拿走能用"的合理体量。
     * 太大的章（几万字）会退回到更深的层级，避免甩给用户一份看不完的文件。</p>
     */
    private int chapterMaxChars = 3000;
}
