package com.astral.qt.dto.vo;

import java.util.List;

/** Only public catalog fields. The full manifest and line definitions live in the signed file. */
public record QtPluginEntry(
        String id,
        String name,
        String platform,
        String format,
        int apiVersion,
        long versionCode,
        String versionName,
        List<Long> systems,
        List<String> permissions,
        String url,
        String sha256,
        long size,
        List<String> notes,
        List<Long> revokedVersions) {
    public QtPluginEntry {
        systems = List.copyOf(systems);
        permissions = List.copyOf(permissions);
        notes = List.copyOf(notes);
        revokedVersions = List.copyOf(revokedVersions);
    }

    public QtPluginEntry forDevices(List<Long> devices, String message, List<Long> revoked) {
        return new QtPluginEntry(
                id,
                name,
                platform,
                format,
                apiVersion,
                versionCode,
                versionName,
                devices,
                permissions,
                url,
                sha256,
                size,
                message == null || message.isBlank() ? notes : List.of(message),
                revoked);
    }
}
