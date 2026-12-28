package com.astral.qt.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.astral.qt.common.QtException;
import com.astral.qt.dto.QtSourceReportDto;
import com.astral.qt.entity.QtSourceReport;
import com.astral.qt.mapper.QtSourceReleaseMapper;
import com.astral.qt.mapper.QtSourceReportMapper;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.ObjectMapper;

class QtSourceServiceReportTest {
    private final QtSourceReportMapper reports = mock(QtSourceReportMapper.class);
    private final QtSourceReleaseMapper releases = mock(QtSourceReleaseMapper.class);
    private final QtSourceService service = new QtSourceService(
            releases,
            reports,
            new ObjectMapper(),
            null,
            Validation.buildDefaultValidatorFactory().getValidator(),
            null);

    private QtSourceReportDto request() {
        var request = new QtSourceReportDto();
        request.setPlatform(1106L);
        request.setPluginId("quietmusic.wyy");
        request.setSourceVersionCode(2026122801L);
        request.setAppVersionCode(0L);
        request.setResult("success");
        request.setDetail("loaded");
        return request;
    }

    @Test
    void countsOnlyKnownReleasesWithMatchingResultAndStage() {
        var req = request();
        assertThrows(QtException.class, () -> service.recordReport(req));
        when(releases.exists(any())).thenReturn(true);
        service.recordReport(req);
        var capture = ArgumentCaptor.forClass(QtSourceReport.class);
        verify(reports).insert(capture.capture());
        assertEquals(req.getPluginId(), capture.getValue().getPluginId());
        assertEquals("success", capture.getValue().getResult());
        req.setResult("failed");
        assertThrows(QtException.class, () -> service.recordReport(req));
        req.setDetail("load_error");
        service.recordReport(req);
        verify(reports, times(2)).insert(any(QtSourceReport.class));
    }

    @Test
    void rejectsArbitraryDetailsOldPackBodiesAndUnknownSystemsBeforeWriting() {
        var req = request();
        req.setDetail("x".repeat(1200));
        assertThrows(QtException.class, () -> service.recordReport(req));
        req.setDetail("loaded");
        req.setPlatform(9999L);
        assertThrows(QtException.class, () -> service.recordReport(req));
        req.setPlatform(1103L);
        req.setPluginId(null);
        assertThrows(QtException.class, () -> service.recordReport(req));
        verifyNoInteractions(reports);
    }
}
