package com.astral.qt.dto.vo;

import java.util.List;

public record QtSourceManifestVo(int schema, int hostApiVersion, List<QtPluginEntry> plugins) {
    public QtSourceManifestVo(List<QtPluginEntry> plugins) {
        this(4, 2, List.copyOf(plugins));
    }
}
