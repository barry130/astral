package com.astral.qt.mapper;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** Settings are attached to the current authenticated user, never a caller-selected uid. */
@Mapper
public interface QtPluginRoutesMapper {
    record Snapshot(long revision, String routes) {}

    @Select("SELECT revision, routes FROM qt_plugin_routes WHERE uid = #{uid}")
    Snapshot read(@Param("uid") long uid);

    @Select("SELECT id FROM sys_user WHERE id = #{uid} AND deleted = 0 AND status = 1 FOR UPDATE")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Long lockActiveUser(@Param("uid") long uid);

    @Insert(
            "INSERT INTO qt_plugin_routes (uid, revision, routes) VALUES (#{uid}, 1, #{routes}) ON CONFLICT (uid) DO NOTHING")
    int create(@Param("uid") long uid, @Param("routes") String routes);

    @Update("""
            UPDATE qt_plugin_routes
               SET revision = revision + 1, routes = #{routes}, update_time = CURRENT_TIMESTAMP
             WHERE uid = #{uid} AND revision = #{revision}
            """)
    int replace(@Param("uid") long uid, @Param("revision") long revision, @Param("routes") String routes);

    @Delete("DELETE FROM qt_plugin_routes WHERE uid = #{uid}")
    int remove(@Param("uid") long uid);
}
