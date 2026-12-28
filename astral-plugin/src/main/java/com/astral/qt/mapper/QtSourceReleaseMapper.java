package com.astral.qt.mapper;

import com.astral.qt.entity.QtSourceRelease;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface QtSourceReleaseMapper extends BaseMapper<QtSourceRelease> {
    // All administrative mutations take the same transaction-scoped lock before re-reading state.
    @Select("SELECT pg_advisory_xact_lock(hashtextextended('qt:plugin-releases', 0))")
    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    String lockCatalog();
}
