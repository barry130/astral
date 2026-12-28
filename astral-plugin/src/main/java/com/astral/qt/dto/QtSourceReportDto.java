package com.astral.qt.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import lombok.Data;

@Data
public class QtSourceReportDto {
    @NotNull
    @Pattern(regexp = "quietmusic\\.[a-z][a-z0-9_-]{0,31}")
    private String pluginId;

    @NotNull
    private Long platform;

    @NotNull
    @PositiveOrZero
    private Long appVersionCode;

    @NotNull
    @Positive
    private Long sourceVersionCode;

    @NotNull
    @Pattern(regexp = "success|failed")
    private String result;

    @NotNull
    @Pattern(regexp = "loaded|load_error")
    private String detail;
}
