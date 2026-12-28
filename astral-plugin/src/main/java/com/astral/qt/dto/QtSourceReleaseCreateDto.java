package com.astral.qt.dto;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import lombok.Data;

/** 创建时需提供目录标签或本地官方文件，以及插件 ID 和预览摘要。编辑仅提交投放条件及说明。 */
@Data
public class QtSourceReleaseCreateDto {
    @Pattern(regexp = "plugins-[0-9]{10,12}")
    private String catalogTag;

    @Pattern(regexp = "quietmusic\\.[a-z][a-z0-9_-]{0,31}")
    private String pluginId;

    @Pattern(regexp = "[a-f0-9]{64}")
    private String sha256;

    @lombok.ToString.Exclude
    @Size(max = 5592408)
    private String localFile;

    @NotEmpty
    @Size(max = 6)
    private List<Long> platforms;

    @Size(max = 6)
    private Map<String, List<Long>> appVersionCodes;

    @NotNull
    @Pattern(regexp = "stable|beta")
    private String channel;

    @Size(max = 1024)
    private String notes;
}
