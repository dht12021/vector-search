package com.vectorsearch.split.model;

/**
 * 文档里的一张图片。
 *
 * <p>记下它属于哪个 body 元素，是为了做两件事：</p>
 * <ol>
 *   <li>切分时判断某个片段是否含图、含几张；</li>
 *   <li>入库时把图导出成独立文件，并和图所在的段落文字绑定，
 *       这样"要盖公章的授权书"这类查询才能命中图片本身。</li>
 * </ol>
 */
public class DocImage {

    /** 第几张（从 1 开始，全文顺序） */
    private int seq;

    /** 所在的 body 元素下标 */
    private int bodyIndex;

    /** 包内媒体名，如 image1.png */
    private String mediaName;

    /** 文件扩展名，png/jpeg/emf 等 */
    private String extension;

    /** 内容类型，如 image/png */
    private String contentType;

    /** 图片二进制 */
    private byte[] data;

    /** 像素宽，读不出来（EMF/WMF）时为 0 */
    private int width;

    /** 像素高，读不出来时为 0 */
    private int height;

    /** 图所在段落的文字（可能为空，比如整段只有一张图） */
    private String paragraphText;

    public int getSeq() {
        return seq;
    }

    public void setSeq(int seq) {
        this.seq = seq;
    }

    public int getBodyIndex() {
        return bodyIndex;
    }

    public void setBodyIndex(int bodyIndex) {
        this.bodyIndex = bodyIndex;
    }

    public String getMediaName() {
        return mediaName;
    }

    public void setMediaName(String mediaName) {
        this.mediaName = mediaName;
    }

    public String getExtension() {
        return extension;
    }

    public void setExtension(String extension) {
        this.extension = extension;
    }

    public String getContentType() {
        return contentType;
    }

    public void setContentType(String contentType) {
        this.contentType = contentType;
    }

    public byte[] getData() {
        return data;
    }

    public void setData(byte[] data) {
        this.data = data;
    }

    public int getWidth() {
        return width;
    }

    public void setWidth(int width) {
        this.width = width;
    }

    public int getHeight() {
        return height;
    }

    public void setHeight(int height) {
        this.height = height;
    }

    public String getParagraphText() {
        return paragraphText;
    }

    public void setParagraphText(String paragraphText) {
        this.paragraphText = paragraphText;
    }

    public long getBytes() {
        return data == null ? 0 : data.length;
    }
}
