package me.lendev.flow.document;

import static me.lendev.flow.document.DocumentCenter.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.InputStream;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import cn.dev33.satoken.stp.StpUtil;
import me.lendev.flow.audit.AuditParticipants;
import me.lendev.flow.common.exception.BadRequestException;
import me.lendev.flow.document.DocumentAuditDetails.Change;
import me.lendev.flow.document.DocumentDimensions.Dimension;
import me.lendev.flow.document.DocumentDimensions.Options;
import me.lendev.flow.document.DocumentRepository.Rows;
import me.lendev.flow.document.DocumentRepository.Search;
import me.lendev.flow.document.entity.DocumentRow;
import me.lendev.flow.document.entity.DocumentVersionRow;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.MockedStatic;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 仅装配文档服务和本地属性，验证查询、传输及审计事务的边界。
 */
@SpringJUnitConfig({DocumentService.class, SftpDocumentStorageProperties.class})
@TestPropertySource(properties = "spring.servlet.multipart.max-file-size=1KB")
class DocumentServiceTest {
    private static final BusinessRecord OWNER = new BusinessRecord("orders", "invoice", "17");
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 13, 1, 0);
    @Autowired
    private DocumentService service;
    @MockitoBean
    private DocumentRepository repository;
    @MockitoBean
    private DocumentDimensions dimensions;
    @MockitoBean
    private DocumentMutations mutations;
    @MockitoBean
    private DocumentTransfers transfers;
    private MockedStatic<StpUtil> login;

    @BeforeEach
    void actor() {
        login = mockStatic(StpUtil.class);
        login.when(StpUtil::getLoginIdAsInt).thenReturn(7);
    }

    @AfterEach
    void restoreActor() {
        login.close();
    }

    private static DocumentRow document(long id) {
        var row = new DocumentRow();
        row.setId(id);
        row.setName("申请单");
        row.setCreatedAt(NOW);
        row.setUpdatedAt(NOW);
        return row;
    }

    private static DocumentVersionRow version() {
        var row = new DocumentVersionRow();
        row.setId(21L);
        row.setDocumentId(11L);
        row.setOriginalFileName("invoice.txt");
        row.setStorageKey("202612/7/example");
        row.setCreatedAt(NOW);
        row.setSizeBytes(0L);
        row.setVersionDate(NOW.toLocalDate());
        row.setDailySequence(1);
        return row;
    }

    @Test
    void defaultListKeepsRowsWithoutVersionAndOnlyExposesAvailablePaths() {
        var rows = List.of(document(11), document(12));
        var filter = new Filter(null, null, null, null, null, Map.of());
        when(repository.list(new Search(null, 7, filter, Map.of()), 1, 20)).thenReturn(new Rows(rows, 2));
        when(repository.latest(rows, null, 7)).thenReturn(Map.of(11L, version()));
        var page = service.list(null, null);
        assertEquals(2, page.total());
        assertEquals("documents/202612/7/example", page.records().getFirst().sftpPath());
        assertNull(page.records().getLast().latestVersion());
        assertNull(page.records().getLast().sftpPath());
        verifyNoInteractions(dimensions);
    }

    @Test
    void businessListNormalizesTextAndOptionIdsWithoutExposingStoragePath() {
        var input = new Filter(1, 100, " ", 3L, 4L, Map.of(1, " 归档 ", 2, "005"));
        when(dimensions.options()).thenReturn(new Options(List.of(), List.of(), List.of(
                new Dimension(1, "用途", "TEXT", true, List.of()),
                new Dimension(2, "状态", "SELECT", false, List.of()))));
        var normalized = new Filter(1, 100, null, 3L, 4L, Map.of(1, "归档", 2, "5"));
        var query = new Search(OWNER, 7, normalized, Map.of(1, true, 2, false));
        var rows = List.of(document(11));
        when(repository.list(query, 1, 100)).thenReturn(new Rows(rows, 1));
        when(repository.latest(rows, OWNER, 7)).thenReturn(Map.of(11L, version()));
        var result = service.list(OWNER, input).records().getFirst();
        assertEquals(21L, result.latestVersion().id());
        assertNull(result.latestVersion().sftpPath());
        assertNull(result.sftpPath());
    }

    @ParameterizedTest
    @CsvSource({"0,20,,", "1,0,,", "1,101,,", "1,20,0,", "1,20,,-1"})
    void invalidPageOrReferenceFailsBeforeQuery(int page, int size, Long department, Long product) {
        var filter = new Filter(page, size, null, department, product, null);
        var error = assertThrows(BadRequestException.class, () -> service.list(null, filter));
        assertEquals("error.document.request", error.getMessage());
        verifyNoInteractions(dimensions, repository);
    }

    @Test
    void nullMissingAndUntypedSlotsNeverReachRepository() {
        when(dimensions.options()).thenReturn(new Options(List.of(), List.of(),
                List.of(new Dimension(1, "历史字段", null, false, List.of()))));
        for (Integer key : new Integer[]{null, 1, 7}) {
            var filter = new Filter(1, 20, null, null, null, Collections.singletonMap(key, "value"));
            var error = assertThrows(BadRequestException.class, () -> service.list(null, filter));
            assertEquals("error.document.request", error.getMessage());
        }
        verifyNoInteractions(repository);
    }

    @Test
    void invalidUploadOrOversizedBodyFailsBeforeReservation() {
        for (var request : new Upload[]{null, new Upload("a.txt", null, -1, InputStream.nullInputStream()),
                new Upload("a.txt", null, 1, null)}) {
            var failure = assertThrows(BadRequestException.class, () -> service.upload(null, 11L, null, request));
            assertEquals("error.document.file", failure.getMessage());
        }
        var large = new Upload("a.txt", null, 1025, InputStream.nullInputStream());
        var failure = assertThrows(DocumentFailure.class, () -> service.upload(null, 11L, null, large));
        assertEquals(413, failure.getStatus().value());
        verifyNoInteractions(mutations, transfers);
    }

    static Stream<String> fallbackTypes() {
        return Stream.of(null, "text/*", "invalid", "text/" + "a".repeat(124));
    }

    @ParameterizedTest
    @MethodSource("fallbackTypes")
    void nonConcreteOrInvalidMediaTypeUsesBinaryFallback(String contentType) {
        var content = InputStream.nullInputStream();
        var request = new Upload("invoice.txt", contentType, 0, content);
        var normalized = new Upload("invoice.txt", "application/octet-stream", 0, content);
        var reserved = version();
        var published = DocumentViews.version(reserved);
        when(mutations.reserve(null, 11L, null, normalized, 7)).thenReturn(reserved);
        when(mutations.publish(11, 21, null, 7)).thenReturn(new Change<>(published, List.of()));
        assertSame(published, service.upload(null, 11L, null, request));
        var order = inOrder(mutations, transfers);
        order.verify(mutations).reserve(null, 11L, null, normalized, 7);
        order.verify(transfers).upload(11, 21, reserved, null, content);
        order.verify(mutations).publish(11, 21, null, 7);
    }

    @Test
    void failedRecoveryKeepsTransferFailureAsPrimaryException() {
        var request = new Upload("invoice.txt", "text/plain", 0, InputStream.nullInputStream());
        var reserved = version();
        var transfer = new IllegalStateException("transfer");
        var recovery = new IllegalStateException("recovery");
        when(mutations.reserve(null, 11L, null, request, 7)).thenReturn(reserved);
        when(transfers.upload(11, 21, reserved, null, request.content())).thenThrow(transfer);
        doThrow(recovery).when(mutations).markFailed(11, 21);
        var failure = assertThrows(IllegalStateException.class, () -> service.upload(null, 11L, null, request));
        assertSame(transfer, failure);
        assertArrayEquals(new Throwable[]{recovery}, failure.getSuppressed());
        verify(mutations, never()).publish(anyLong(), anyLong(), any(), anyInt());
    }

    @Test
    void transferCannotJoinTransactionOrOuterAudit() {
        var request = new Upload("invoice.txt", "text/plain", 0, InputStream.nullInputStream());
        var download = mock(Download.class);
        try (var tx = mockStatic(TransactionSynchronizationManager.class)) {
            tx.when(TransactionSynchronizationManager::isActualTransactionActive).thenReturn(true);
            assertThrows(IllegalStateException.class, () -> service.upload(null, 11L, null, request));
        }
        try (var audit = mockStatic(AuditParticipants.class)) {
            audit.when(AuditParticipants::inProgress).thenReturn(true);
            assertThrows(IllegalStateException.class, () -> service.download(null, 11, 21L, download));
        }
        verifyNoInteractions(mutations, transfers, download);
    }

    @Test
    void metadataBindingAndDeletionParticipateInParentAudit() {
        var metadata = new Metadata("申请单", null, null, Map.of());
        var edited = mock(Document.class);
        var bound = mock(Document.class);
        when(mutations.editInParent(11, OWNER, metadata, 7)).thenReturn(edited);
        when(mutations.bindInParent(11, 21, OWNER, 7)).thenReturn(bound);
        try (var audit = mockStatic(AuditParticipants.class)) {
            audit.when(AuditParticipants::active).thenReturn(true);
            assertSame(edited, service.update(OWNER, 11, metadata));
            assertSame(bound, service.bind(OWNER, 11, 21));
            service.detach(OWNER, 11);
            service.delete(12);
        }
        verify(mutations).editInParent(11, OWNER, metadata, 7);
        verify(mutations).bindInParent(11, 21, OWNER, 7);
        verify(mutations).detachInParent(11, OWNER, 7);
        verify(mutations).deleteInParent(12, 7);
        verifyNoMoreInteractions(mutations);
    }
}
