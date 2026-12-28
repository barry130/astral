package com.astral.qt.dto.vo;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

public record QtSourceManifestVo(
        int schema, int hostApiVersion, List<QtPluginEntry> plugins, Map<String, List<Long>> revokedVersions) {
    public QtSourceManifestVo {
        plugins = List.copyOf(plugins);
        Map<String, List<Long>> snapshot = new TreeMap<>();
        revokedVersions.forEach((id, versions) -> snapshot.put(id, List.copyOf(versions)));
        revokedVersions = Map.copyOf(snapshot);
    }

    public QtSourceManifestVo(List<QtPluginEntry> plugins) {
        this(4, 2, plugins, Map.of());
    }
}
