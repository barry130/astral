package com.astral.qt.dto.vo;

import com.fasterxml.jackson.annotation.JsonFormat;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import lombok.Data;

/** 管理端独立插件版本及其投放范围。 */
@Data
public class QtSourceReleaseVo {
    // Astral IDs may exceed the JavaScript safe integer range.
    private String id;
    private String pluginId;
    private Long sourceVersionCode;
    private String sourceVersionName;
    private List<Long> platforms;
    private Long hostApiVersion;
    private Map<String, List<Long>> appVersionCodes;
    private String channel;
    private String notes;
    private QtPluginEntry plugin;
    private Long rollbackTo;
    private Boolean bad;
    private Boolean published;

    @JsonFormat(pattern = "yyyy-MM-dd'T'HH:mm:ss")
    private LocalDateTime publishedAt;

    @JsonFormat(pattern = "yyyy-MM-dd'T'HH:mm:ss")
    private LocalDateTime createTime;
}
