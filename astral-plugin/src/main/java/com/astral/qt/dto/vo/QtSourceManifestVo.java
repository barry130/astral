package com.astral.qt.dto.vo;

import java.util.List;
import java.util.Map;

public record QtSourceManifestVo(
        int schema, int hostApiVersion, List<QtPluginEntry> plugins, Map<String, List<Long>> revokedVersions) {
    public QtSourceManifestVo(List<QtPluginEntry> plugins) {
        this(4, 2, List.copyOf(plugins), Map.of());
    }
}
