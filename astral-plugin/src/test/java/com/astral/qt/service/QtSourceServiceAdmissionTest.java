package com.astral.qt.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.astral.qt.common.QtException;
import com.astral.qt.dto.QtSourceReleaseCreateDto;
import com.astral.qt.dto.vo.QtPluginEntry;
import com.astral.qt.entity.QtSourceRelease;
import com.astral.qt.mapper.QtSourceReleaseMapper;
import com.astral.qt.mapper.QtSourceReportMapper;
import jakarta.validation.Validation;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import tools.jackson.databind.ObjectMapper;

class QtSourceServiceAdmissionTest {
    private final QtSourceReleaseMapper mapper = mock(QtSourceReleaseMapper.class);
    private final ObjectMapper json = new ObjectMapper();
    private final QtPluginCatalog catalog = mock(QtPluginCatalog.class);
    private final PlatformTransactionManager tx = mock(PlatformTransactionManager.class);
    private final QtSourceService service = new QtSourceService(
            mapper,
            mock(QtSourceReportMapper.class),
            json,
            catalog,
            Validation.buildDefaultValidatorFactory().getValidator(),
            tx);

    private QtSourceRelease row(String platform, long version, String channel) {
        var entry = new QtPluginEntry(
                "quietmusic." + platform,
                platform,
                platform,
                "script",
                2,
                version,
                "2",
                List.of(1101L, 1106L),
                List.of("network"),
                "https://cnb.cool/plugin",
                "a".repeat(64),
                500,
                List.of(),
                List.of());
        QtSourceRelease row = new QtSourceRelease();
        row.setId(version);
        row.setPluginId(entry.id());
        row.setSourceVersionCode(version);
        row.setSourceVersionName("2");
        row.setPlatforms("1101,1106");
        row.setHostApiVersion(2L);
        row.setChannel(channel);
        row.setAppVersionCodes("{\"1101\":[312]}");
        row.setArtifacts(json.writeValueAsString(entry));
        row.setIsBad(0);
        row.setIsPublished(1);
        return row;
    }

    @Test
    void versionGateSupportsMissingVersionAndUnconfiguredDevices() {
        when(mapper.selectList(any())).thenReturn(List.of(row("qq", 5, "stable")));
        for (Long version : new Long[] {null, 312L}) {
            assertEquals(
                    1,
                    service.buildManifest(1101L, version, 2L, Set.of("stable"))
                            .plugins()
                            .size());
        }
        assertTrue(service.buildManifest(1101L, 999L, 2L, Set.of("stable"))
                .plugins()
                .isEmpty());
        assertEquals(
                1,
                service.buildManifest(1106L, 999L, 2L, Set.of("stable"))
                        .plugins()
                        .size());
        assertTrue(service.buildManifest(1104L, 312L, 2L, Set.of("stable"))
                .plugins()
                .isEmpty());
        assertTrue(service.buildManifest(1101L, 312L, 1L, Set.of("stable"))
                .plugins()
                .isEmpty());
        assertTrue(service.buildManifest(1101L, 312L, 2L, Set.of()).plugins().isEmpty());
    }

    @Test
    void channelsRevocationsAndRollbackAreScopedPerPlugin() {
        var bad = row("wyy", 7, "stable");
        bad.setIsBad(1);
        bad.setRollbackTo(4L);
        var corrupt = row("qq", 9, "stable");
        corrupt.setAppVersionCodes("invalid");
        var legacy = row("old", 8, "stable");
        legacy.setHostApiVersion(1L);
        when(mapper.selectList(any()))
                .thenReturn(List.of(
                        corrupt,
                        legacy,
                        row("qq", 8, "beta"),
                        bad,
                        row("qq", 7, "stable"),
                        row("wyy", 6, "stable"),
                        row("wyy", 4, "stable")));
        var result = service.buildManifest(1101L, 312L, 2L, Set.of("stable"));
        assertEquals(4, result.schema());
        assertEquals(2, result.hostApiVersion());
        assertEquals(
                List.of(7L, 4L),
                result.plugins().stream().map(QtPluginEntry::versionCode).toList());
        assertEquals(List.of(7L), result.plugins().getLast().revokedVersions());
        assertTrue(result.plugins().getFirst().revokedVersions().isEmpty());
        var tester = service.buildManifest(1101L, 312L, 2L, Set.of("beta", "stable"));
        assertEquals(8L, tester.plugins().getFirst().versionCode());
        assertFalse(json.writeValueAsString(tester).contains("appVersionCodes"));
        assertThrows(UnsupportedOperationException.class, () -> result.plugins().clear());
        var plugin = result.plugins().getLast();
        assertThrows(UnsupportedOperationException.class, () -> plugin.systems().clear());
        assertThrows(
                UnsupportedOperationException.class,
                () -> plugin.revokedVersions().clear());
    }

    @Test
    void revokedVersionsAreVisibleEvenWhenNoReplacementIsAvailable() {
        var bad = row("wyy", 9, "stable");
        bad.setIsBad(1);
        when(mapper.selectList(any())).thenReturn(List.of(bad));
        var result = service.buildManifest(1101L, 312L, 2L, Set.of("stable"));
        assertTrue(result.plugins().isEmpty());
        assertEquals(Map.of("quietmusic.wyy", List.of(9L)), result.revokedVersions());
        var revoked = result.revokedVersions();
        assertThrows(UnsupportedOperationException.class, revoked.get("quietmusic.wyy")::clear);
        assertThrows(UnsupportedOperationException.class, revoked::clear);
    }

    @Test
    void draftsRejectStaleScopeAndDuplicateVersionUnderTheCatalogLock() {
        when(tx.getTransaction(any())).thenAnswer(inv -> new SimpleTransactionStatus());
        var row = row("qq", 2026122801L, "stable");
        var entry = json.readValue(row.getArtifacts(), QtPluginEntry.class);
        when(catalog.verified(any(), any(), any())).thenReturn(entry);
        var draft = new QtSourceReleaseCreateDto();
        draft.setCatalogTag("plugins-2026122801");
        draft.setSha256(entry.sha256());
        draft.setPluginId(entry.id());
        draft.setChannel("stable");
        draft.setPlatforms(List.of(1101L));
        draft.setAppVersionCodes(Map.of("1102", List.of(1L)));
        assertThrows(QtException.class, () -> service.createRelease(draft));
        draft.setAppVersionCodes(Map.of("1101", List.of(312L)));
        when(mapper.selectList(any())).thenReturn(List.of(row));
        assertThrows(QtException.class, () -> service.createRelease(draft));
        verify(mapper, times(2)).lockCatalog();
        verify(mapper, never()).insert(any(QtSourceRelease.class));
        verify(tx, times(2)).rollback(any());
        draft.setChannel("test");
        assertThrows(QtException.class, () -> service.createRelease(draft));
        verify(mapper, times(2)).lockCatalog();
    }

    @Test
    void publishedScopeCannotChangeAndRollbackRequiresAnOlderCoveredRelease() {
        when(tx.getTransaction(any())).thenAnswer(inv -> new SimpleTransactionStatus());
        var current = row("qq", 8, "stable");
        var other = row("qq", 7, "stable");
        other.setPlatforms("1101");
        when(mapper.selectOne(any())).thenReturn(current, other, current);
        assertThrows(QtException.class, () -> service.markBad(8L, 7L));
        var draft = new QtSourceReleaseCreateDto();
        draft.setPlatforms(List.of(1101L));
        draft.setChannel("beta");
        assertThrows(QtException.class, () -> service.updateRelease(8L, draft));
        verify(mapper, never()).update(isNull(), any());
    }
}
