package com.astral.qt.dto.vo;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/** Catalog entry stored with its signed envelope. Strip the envelope before returning any public view. */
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
        List<Long> revokedVersions,
        String seal,
        @JsonInclude(JsonInclude.Include.NON_NULL) Integer grantVersion,
        @JsonInclude(JsonInclude.Include.NON_NULL) Envelope envelope) {
    /** Signed public ciphertext only. Kept in the release record, omitted from client and admin responses. */
    public record Envelope(String proof, String receipt) {}

    public QtPluginEntry publicEntry() {
        return envelope == null ? this : forDevices(systems, null, revokedVersions);
    }

    public QtPluginEntry {
        if (envelope != null) grantVersion = 1;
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
                revoked,
                seal,
                grantVersion,
                null);
    }
}
