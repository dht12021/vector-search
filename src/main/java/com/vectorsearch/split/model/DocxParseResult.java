package com.vectorsearch.split.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 一次 docx 解析的全部产物。
 *
 * <p>为什么不只返回元素列表：要裁片段就得知道"原文一共有几个 body 元素"
 * （最后一个片段的终点是它），要检索图片就得拿到图片本身。
 * 这些信息都比文字低一层，单独装在这里，不污染切分逻辑。</p>
 */
public class DocxParseResult {

    /** 按文档顺序摊平的元素（只含有内容的，以及含图的空段落） */
    private List<DocElement> elements = new ArrayList<>();

    /** 文档里的所有图片，按出现顺序 */
    private List<DocImage> images = new ArrayList<>();

    /** 原始文档 body 元素总数，含被跳过的空段落 */
    private int bodyElementCount;

    public List<DocElement> getElements() {
        return elements;
    }

    public void setElements(List<DocElement> elements) {
        this.elements = elements;
    }

    public List<DocImage> getImages() {
        return images;
    }

    public void setImages(List<DocImage> images) {
        this.images = images;
    }

    public int getBodyElementCount() {
        return bodyElementCount;
    }

    public void setBodyElementCount(int bodyElementCount) {
        this.bodyElementCount = bodyElementCount;
    }

    /** 找不到任何内容的文档至少要有一个元素，否则下游全空 */
    public boolean isEmpty() {
        return elements.isEmpty();
    }
}
