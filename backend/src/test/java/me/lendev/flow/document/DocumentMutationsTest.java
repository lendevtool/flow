package me.lendev.flow.document;

import static me.lendev.flow.document.DocumentRepository.Status.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.InputStream;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import me.lendev.flow.common.exception.BadRequestException;
import me.lendev.flow.document.DocumentCenter.BusinessRecord;
import me.lendev.flow.document.DocumentCenter.Upload;
import me.lendev.flow.document.DocumentRepository.Status;
import me.lendev.flow.document.entity.DocumentRow;
import me.lendev.flow.document.entity.DocumentVersionRow;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.springframework.http.HttpStatus;

/**
 * 固定 UTC 时间，验证文档版本状态转换、业务绑定与清理租约的写入条件。
 */
class DocumentMutationsTest {
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 13, 1, 0);
    private static final LocalDateTime RETRY = NOW.minusMinutes(5);
    private static final LocalDateTime STALE = NOW.minusHours(1);
    private static final BusinessRecord OWNER = new BusinessRecord("orders", "invoice", "17");
    private final DocumentRepository repository = mock(DocumentRepository.class);
    private final DocumentAuditDetails audit = mock(DocumentAuditDetails.class);
    private final DocumentMutations mutations = new DocumentMutations(repository, mock(DocumentDimensions.class),
            audit, Clock.fixed(NOW.toInstant(ZoneOffset.UTC), ZoneOffset.UTC));
    private final DocumentRow document = new DocumentRow();

    @BeforeEach
    void ownedDocument() {
        document.setId(11L);
        document.setCreatedBy(7);
        when(repository.get(11L, true)).thenReturn(document);
    }

    private void business(Long selected) {
        document.setSourceModule(OWNER.module());
        document.setBusinessType(OWNER.type());
        document.setBusinessId(OWNER.id());
        document.setBusinessVersionId(selected);
    }

    private DocumentVersionRow version(Status status) {
        if (status == null) return null;
        var row = new DocumentVersionRow();
        row.setId(21L);
        row.setDocumentId(11L);
        row.setStatus(status.name());
        row.setUpdatedAt(NOW);
        when(repository.version(11, 21)).thenReturn(row);
        return row;
    }

    private static void conflict(String key, Executable action) {
        var failure = assertThrows(DocumentFailure.class, action);
        assertEquals(HttpStatus.CONFLICT, failure.getStatus());
        assertEquals("error.document." + key, failure.getMessage());
    }

    @Test
    void newUploadRequiresMetadataBeforeDocumentCreation() {
        var file = new Upload("说明.txt", "text/plain", 0, InputStream.nullInputStream());
        var error = assertThrows(BadRequestException.class, () -> mutations.reserve(null, null, null, file, 7));
        assertEquals("error.document.name", error.getMessage());
        verifyNoInteractions(repository);
    }

    @ParameterizedTest
    @NullSource
    @EnumSource(value = Status.class, mode = EnumSource.Mode.EXCLUDE, names = "UPLOADING")
    void publishingOnlyAcceptsUploadingVersions(Status status) {
        version(status);
        conflict("busy", () -> mutations.publish(11, 21, null, 7));
        verify(repository, never()).publish(anyLong(), any(), anyInt(), any());
        verifyNoInteractions(audit);
    }

    @ParameterizedTest
    @CsvSource({"UPLOADING,FAILED", "DELETE_PENDING,DELETE_PENDING", "DELETED,DELETE_PENDING",
            "READY,", "FAILED,", ","})
    void lateUploadFailureRequeuesCleanupWithoutOverwritingReadyVersion(Status before, Status expected) {
        version(before);
        mutations.markFailed(11, 21);
        if (expected == null) {
            verify(repository, never()).status(anyLong(), any(), any());
        } else {
            verify(repository).status(21, expected, NOW);
        }
    }

    @Test
    void activeUploadBlocksDocumentDeletionAndCleanup() {
        when(repository.hasUploadInProgress(11L)).thenReturn(true);
        conflict("busy", () -> mutations.delete(11, 7));
        verify(repository, never()).markDeleted(anyLong(), anyInt(), any());
        verify(repository, never()).queueCleanup(anyLong(), any(), any());
    }

    @ParameterizedTest
    @NullSource
    @EnumSource(value = Status.class, mode = EnumSource.Mode.EXCLUDE, names = "READY")
    void missingOrUnreadyVersionCannotBeBoundDownloadedOrDiscarded(Status status) {
        version(status);
        conflict("business-version", () -> mutations.bind(11, 21, OWNER, 7));
        business(21L);
        var error = assertThrows(DocumentFailure.class, () -> mutations.selectDownload(11, 21L, OWNER, 7));
        assertEquals(HttpStatus.NOT_FOUND, error.getStatus());
        document.setBusinessVersionId(null);
        assertFalse(mutations.discardGenerationVersion(OWNER, 11, 21, 7));
        verify(repository, never()).status(anyLong(), any(), any());
        verifyNoInteractions(audit);
    }

    @Test
    void boundDocumentOnlyDownloadsItsSelectedVersion() {
        var ready = version(READY);
        business(null);
        conflict("business-version", () -> mutations.selectDownload(11, null, OWNER, 7));
        business(21L);
        conflict("business-version", () -> mutations.selectDownload(11, 22L, OWNER, 7));
        assertSame(ready, mutations.selectDownload(11, null, OWNER, 7));
        assertSame(ready, mutations.selectDownload(11, 21L, OWNER, 7));
        verify(repository, never()).version(11, 22);
    }

    @Test
    void documentWithoutPublishedVersionsHasNoDetailOrDefaultDownload() {
        assertEquals(HttpStatus.NOT_FOUND,
                assertThrows(DocumentFailure.class, () -> mutations.detail(document)).getStatus());
        assertEquals(HttpStatus.NOT_FOUND,
                assertThrows(DocumentFailure.class, () -> mutations.selectDownload(11, null, null, 7)).getStatus());
    }

    @Test
    void adoptedMissingAndDeletedDocumentsAreSkippedBeforeVersionLookup() {
        business(21L);
        assertFalse(mutations.discardGenerationVersion(OWNER, 11, 21, 7));
        document.setBusinessVersionId(null);
        document.setDeletedAt(NOW);
        assertFalse(mutations.discardGenerationVersion(OWNER, 11, 21, 7));
        when(repository.get(11L, true)).thenReturn(null);
        assertFalse(mutations.discardGenerationVersion(OWNER, 11, 21, 7));
        verify(repository, never()).version(anyLong(), anyLong());
        verify(repository, never()).markDeleted(anyLong(), anyInt(), any());
    }

    @ParameterizedTest
    @CsvSource({"22,true,false,false", ",true,false,false", ",false,true,false", ",false,false,true"})
    void discardingDeletesOnlyEmptyUnboundDocument(Long adopted, boolean otherReady,
                                                   boolean uploading, boolean deleteDocument) {
        business(adopted);
        version(READY);
        var other = new DocumentVersionRow();
        other.setId(22L);
        other.setStatus(READY.name());
        when(repository.readyVersions(11L, 1)).thenReturn(otherReady ? List.of(other) : List.of());
        when(repository.hasUploadInProgress(11L)).thenReturn(uploading);
        assertTrue(mutations.discardGenerationVersion(OWNER, 11, 21, 7));
        verify(repository).status(21, DELETE_PENDING, NOW);
        if (deleteDocument) {
            var order = inOrder(repository);
            order.verify(repository).status(21, DELETE_PENDING, NOW);
            order.verify(repository).readyVersions(11L, 1);
            order.verify(repository).hasUploadInProgress(11L);
            order.verify(repository).markDeleted(11, 7, NOW);
        } else {
            verify(repository, never()).markDeleted(anyLong(), anyInt(), any());
        }
    }

    @ParameterizedTest
    @EnumSource(value = Status.class, names = {"UPLOADING", "FAILED", "DELETE_PENDING"})
    void cleanupRespectsDistinctInclusiveDeadlinesAndCurrentLease(Status status) {
        var row = version(status);
        var threshold = status == UPLOADING ? STALE : RETRY;
        row.setUpdatedAt(threshold.plusNanos(1_000_000));
        assertNull(mutations.claimCleanup(11, 21, RETRY, STALE));
        verify(repository, never()).status(anyLong(), any(), any());
        row.setUpdatedAt(threshold);
        assertSame(row, mutations.claimCleanup(11, 21, RETRY, STALE));
        assertEquals(NOW, row.getUpdatedAt());
        verify(repository).status(21, DELETE_PENDING, NOW);

        // 后续短事务读取到的是已领取的数据库状态。
        row.setStatus(DELETE_PENDING.name());
        assertNull(mutations.claimCleanup(11, 21, RETRY, STALE));
        mutations.cleaned(11, 21, threshold);
        verify(repository, never()).status(eq(21L), eq(DELETED), any());
        mutations.cleaned(11, 21, NOW);
        verify(repository).status(21, DELETED, NOW);
    }

    @ParameterizedTest
    @NullSource
    @EnumSource(value = Status.class, names = {"READY", "DELETED"})
    void missingOrTerminalVersionsCannotBeClaimedOrConfirmed(Status status) {
        var row = version(status);
        if (row != null) row.setUpdatedAt(STALE);
        assertNull(mutations.claimCleanup(11, 21, RETRY, STALE));
        mutations.cleaned(11, 21, STALE);
        verify(repository, never()).status(anyLong(), any(), any());
    }
}
