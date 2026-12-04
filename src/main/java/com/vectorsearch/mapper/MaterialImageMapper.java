package com.vectorsearch.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.vectorsearch.domain.entity.MaterialImage;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 片段图片 Mapper。
 *
 * <p>批量插入与主键回填写在 XML 里，其余单表操作走 BaseMapper。</p>
 */
@Mapper
public interface MaterialImageMapper extends BaseMapper<MaterialImage> {

    /**
     * 批量插入图片记录。
     *
     * @param list 图片列表，长度 ≤ 80
     * @return 影响行数
     */
    int batchInsert(@Param("list") List<MaterialImage> list);

    /**
     * 入库后把片段主键回填到图片记录。
     *
     * @param list 每项含 chunkId / fileId / version / chunkNo（同一片段只传一条）
     * @return 影响行数
     */
    int bindChunkIds(@Param("list") List<MaterialImage> list);
}
