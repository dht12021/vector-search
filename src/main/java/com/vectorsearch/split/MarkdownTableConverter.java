package com.vectorsearch.split;

import java.util.ArrayList;
import java.util.List;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;

/**
 * Word 表格转 Markdown。
 *
 * <p>为什么转 Markdown：纯文本会把一张表压成“序号 服务项目 响应时限 1 电话响应 2 小时”，
 * 行列关系全丢。Markdown 表格能被大模型正确理解，也方便前端渲染。</p>
 *
 * <p>合并单元格的处理：本轮不做行列补偿，只保证同一行单元格数量按最大值补齐，
 * 因此合并单元格会出现空列。检索场景下这点信息损失可接受；若后续要精确还原，
 * 需要读 gridSpan / vMerge 做展开。</p>
 */
public class MarkdownTableConverter {

    /**
     * 转换整张表。
     *
     * @param table POI 表格
     * @return Markdown 文本；空表返回空串
     */
    public String convert(XWPFTable table) {
        if (table == null || table.getRows().isEmpty()) {
            return "";
        }

        List<String[]> rows = new ArrayList<>();
        int maxCols = 0;
        for (XWPFTableRow row : table.getRows()) {
            List<String> cells = new ArrayList<>();
            for (XWPFTableCell cell : row.getTableCells()) {
                cells.add(escape(cell.getText()));
            }
            maxCols = Math.max(maxCols, cells.size());
            rows.add(cells.toArray(new String[0]));
        }
        if (maxCols == 0) {
            return "";
        }

        StringBuilder sb = new StringBuilder();
        for (int r = 0; r < rows.size(); r++) {
            String[] cells = rows.get(r);
            sb.append('|');
            for (int c = 0; c < maxCols; c++) {
                sb.append(' ').append(c < cells.length ? cells[c] : "").append(" |");
            }
            sb.append('\n');
            // 第一行后面补分隔行，Markdown 语法要求
            if (r == 0) {
                sb.append('|');
                for (int c = 0; c < maxCols; c++) {
                    sb.append(" --- |");
                }
                sb.append('\n');
            }
        }
        return sb.toString().trim();
    }

    /** 单元格内的换行在 Markdown 里会破坏行结构，压成空格；竖线要转义 */
    private String escape(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("\r", " ")
                .replace("\n", " ")
                .replace("|", "\\|")
                .replaceAll("\\s+", " ")
                .trim();
    }
}
