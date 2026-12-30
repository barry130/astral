package com.astral.qt.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;

/** The client supplies its one-use P-256 public key, never a release envelope or a download URL. */
public record QtPluginGrantDto(
        @NotNull @Pattern(regexp = "quietmusic\\.[a-z][a-z0-9_-]{0,31}")
        String pluginId,

        @NotNull @Positive Long sourceVersionCode,
        @NotNull @Pattern(regexp = "[0-9a-f]{64}") String sha256,
        @NotNull @Positive Long platform,
        @NotNull @PositiveOrZero Long appVersionCode,
        @NotNull @Positive Long hostApiVersion,
        @NotNull @Pattern(regexp = "[A-Za-z0-9+/]{87}=") String publicKey) {}
