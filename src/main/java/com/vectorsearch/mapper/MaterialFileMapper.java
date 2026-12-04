package com.vectorsearch.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.vectorsearch.domain.entity.MaterialFile;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;

/**
 * 源文档 Mapper。
 */
@Mapper
public interface MaterialFileMapper extends BaseMapper<MaterialFile> {

    /**
     * 查某个文件当前生效版本的留档记录。
     *
     * <p>原来用 {@code SELECT TOP 1 ... ORDER BY version DESC}，TOP 是 SQL Server 专有语法。
     * 文件表每个文件只有几条版本记录，直接把该文件的记录按版本倒序取回来、取第一条即可，
     * 这样换库不用改 SQL。</p>
     *
     * @param fileId 文件ID
     * @return 最新版本的记录，没有返回 null
     */
    default MaterialFile selectLatest(Long fileId) {
        List<MaterialFile> list = selectList(Wrappers.<MaterialFile>lambdaQuery()
                .eq(MaterialFile::getFileId, fileId)
                .orderByDesc(MaterialFile::getVersion));
        return list.isEmpty() ? null : list.get(0);
    }
}
