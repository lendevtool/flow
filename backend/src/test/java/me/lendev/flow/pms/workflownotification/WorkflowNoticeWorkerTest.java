package me.lendev.flow.pms.workflownotification;

import static org.mockito.Mockito.*;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import me.lendev.flow.mail.MailModels;
import me.lendev.flow.mail.MailOperationException;
import me.lendev.flow.mail.MailService;
import me.lendev.flow.mail.MailService.SubmissionReceipt;
import me.lendev.flow.pms.notificationgroup.WorkflowSceneCatalog;
import me.lendev.flow.pms.workflownotification.WorkflowNoticeModels.MailRequest;
import me.lendev.flow.pms.workflownotification.WorkflowNoticeProgress.Claim;
import me.lendev.flow.pms.workflownotification.persistence.NoticeDelivery;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpStatus;

/**
 * 逐步控制领取和邮件提交结果，验证轮询隔离与原键对账。
 */
class WorkflowNoticeWorkerTest {
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 13, 1, 0);
    private static final String CALLER = "SYSTEM:WORKFLOW_NOTIFICATION";
    private static final String KEY = "wf-notify:11:7";
    private final WorkflowNoticeProgress progress = mock(WorkflowNoticeProgress.class);
    private final WorkflowSceneCatalog scenes = mock(WorkflowSceneCatalog.class);
    private final MailService mail = mock(MailService.class);
    private final WorkflowNoticeWorker worker = new WorkflowNoticeWorker(progress, scenes, mail);
    private final NoticeDelivery row = new NoticeDelivery();
    private final Claim claim = new Claim(row, "lease", false);

    @BeforeEach
    void preparedDelivery() {
        row.setId(11L);
        row.setAttemptCount(1);
        row.setSceneCode("progress");
        row.setPreparedAt(NOW);
        when(progress.claim(11)).thenReturn(claim);
    }

    @Test
    void pollSurvivesClaimErrorAndStopsAfterThreeSnapshotChanges() {
        row.setPreparedAt(null);
        when(progress.eligible()).thenReturn(List.of(9L, 10L, 11L));
        when(progress.claim(9)).thenThrow(new IllegalStateException());
        worker.poll();
        verify(progress).claim(10);
        verify(scenes, times(3)).prepare("progress");
        verify(progress, times(3)).freeze(claim, null);
        verify(progress).finish(claim, "SCENE_CHANGED_DURING_PREPARATION");
        verify(progress, never()).pendingRecipients(anyLong());
        verifyNoInteractions(mail);
    }

    @Test
    void recipientFailureAllowsNextRecipientButLeaseLossStopsAllWrites() {
        var first = WorkflowNoticeQueue.recipient(11, 7, null, false, NOW);
        var second = WorkflowNoticeQueue.recipient(11, 8, null, false, NOW);
        when(progress.pendingRecipients(11)).thenReturn(List.of(first, second));
        when(progress.publish(claim, 7)).thenThrow(new IllegalStateException())
                .thenThrow(new WorkflowNoticeProgress.LeaseLost());
        worker.deliver(11);
        verify(progress).publish(claim, 8);
        verify(progress).finish(claim, "RECIPIENT_PROCESSING_FAILED");
        worker.deliver(11);
        verify(progress, times(2)).publish(claim, 7);
        verify(progress, times(1)).publish(claim, 8);
        verify(progress, times(1)).finish(any(), nullable(String.class));
        verifyNoInteractions(mail);
    }

    @Test
    void reconcileOnlyDoesNotPublishOrResubmit() {
        row.setAttemptCount(5);
        var finalClaim = new Claim(row, "last", true);
        when(progress.claim(11)).thenReturn(finalClaim);
        var notSubmitted = WorkflowNoticeQueue.recipient(11, 7, 55L, true, NOW);
        notSubmitted.setMailRequestJson("{}");
        var logged = WorkflowNoticeQueue.recipient(11, 8, 56L, true, NOW);
        var pending = WorkflowNoticeQueue.recipient(11, 9, null, true, NOW);
        var noRequest = WorkflowNoticeQueue.recipient(11, 10, 57L, true, NOW);
        when(progress.pendingRecipients(11)).thenReturn(List.of(notSubmitted, logged, pending, noRequest));
        var receipt = new SubmissionReceipt(41L, MailModels.Status.ACCEPTED, null);
        when(mail.findSubmission(CALLER, "wf-notify:11:8")).thenReturn(Optional.of(receipt));
        worker.deliver(11);
        verify(progress).mailError(finalClaim, 7, "MAIL_NOT_SUBMITTED", true);
        verify(progress).reconcile(finalClaim, 8, receipt);
        verify(progress, never()).publish(any(), anyInt());
        verify(progress).finish(finalClaim, null);
        verify(mail).findSubmission(CALLER, KEY);
        verify(mail).findSubmission(CALLER, "wf-notify:11:8");
        verify(mail).findSubmission(CALLER, "wf-notify:11:10");
        verifyNoMoreInteractions(mail);
    }

    private void submissionFails(RuntimeException error) {
        var entry = WorkflowNoticeQueue.recipient(11, 7, 55L, true, NOW);
        var other = WorkflowNoticeQueue.recipient(11, 8, null, false, NOW);
        when(progress.pendingRecipients(11)).thenReturn(List.of(entry, other));
        var request = new MailRequest(22L, new MailModels.Recipient("user@example.org", "张三"), Map.of());
        when(progress.mailRequest(claim, 7)).thenReturn(request);
        when(mail.sendByTemplateId(22L, request.recipient(), request.variables(), CALLER, KEY, "wf-notify:11"))
                .thenThrow(error);
    }

    @ParameterizedTest
    @CsvSource({"1,BAD_REQUEST,true", "1,SERVICE_UNAVAILABLE,false", "5,SERVICE_UNAVAILABLE,true"})
    void rejectionOrFinalAttemptClosesMail(int attempt, HttpStatus status, boolean terminal) {
        row.setAttemptCount(attempt);
        var error = mock(MailOperationException.class);
        when(error.status()).thenReturn(status);
        when(error.code()).thenReturn("MAIL_ERROR");
        submissionFails(error);
        worker.deliver(11);
        verify(mail, times(2)).findSubmission(CALLER, KEY);
        verify(progress).mailError(claim, 7, "MAIL_ERROR", terminal);
        verify(progress).finish(claim, terminal ? null : "MAIL_ERROR");
    }

    @Test
    void lateReceiptAfterSubmissionFailureWinsOverTransientError() {
        submissionFails(new IllegalStateException());
        var receipt = new SubmissionReceipt(41L, MailModels.Status.PROCESSING, null);
        when(mail.findSubmission(CALLER, KEY)).thenReturn(Optional.empty()).thenReturn(Optional.of(receipt));
        when(progress.reconcile(claim, 7, receipt)).thenReturn(true);
        worker.deliver(11);
        verify(mail, times(2)).findSubmission(CALLER, KEY);
        verify(progress, never()).mailError(any(), anyInt(), anyString(), anyBoolean());
        verify(progress).finish(claim, "MAIL_RESULT_PENDING");
    }
}
