package me.lendev.flow.pms.workflownotification;

import static me.lendev.flow.pms.workflownotification.WorkflowNoticeModels.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.mybatisflex.core.query.QueryWrapper;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import me.lendev.flow.mail.MailModels;
import me.lendev.flow.mail.MailService.SubmissionReceipt;
import me.lendev.flow.pms.inapp.InAppMessageService;
import me.lendev.flow.pms.notificationgroup.NotificationRecipientResolver;
import me.lendev.flow.pms.notificationgroup.WorkflowSceneCatalog;
import me.lendev.flow.pms.notificationgroup.WorkflowSceneCatalog.PreparedScene;
import me.lendev.flow.pms.notificationgroup.WorkflowSceneCatalog.Scene;
import me.lendev.flow.pms.workflownotification.WorkflowNoticeProgress.Claim;
import me.lendev.flow.pms.workflownotification.WorkflowNoticeQueue.SceneTrigger;
import me.lendev.flow.pms.workflownotification.WorkflowNoticeQueue.TaskTrigger;
import me.lendev.flow.pms.workflownotification.mapper.NoticeDeliveryMapper;
import me.lendev.flow.pms.workflownotification.mapper.NoticeRecipientMapper;
import me.lendev.flow.pms.workflownotification.persistence.NoticeDelivery;
import me.lendev.flow.pms.workflownotification.persistence.NoticeRecipient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import tools.jackson.databind.json.JsonMapper;

/**
 * 固定事务读取的时间和行状态，验证通知登记、租约、渠道进度与结案。
 */
class WorkflowNoticeProgressTest {
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 13, 1, 0);
    private static final Clock CLOCK = Clock.fixed(NOW.toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
    private static final JsonMapper JSON = new JsonMapper();
    private final NoticeDeliveryMapper deliveries = mock(NoticeDeliveryMapper.class);
    private final NoticeRecipientMapper recipients = mock(NoticeRecipientMapper.class);
    private final WorkflowSceneCatalog scenes = mock(WorkflowSceneCatalog.class);
    private final InAppMessageService inbox = mock(InAppMessageService.class);
    private final Validator validator = mock(Validator.class);
    private final WorkflowNoticeProgress progress = new WorkflowNoticeProgress(deliveries, recipients, scenes,
            inbox, JSON, CLOCK, validator);
    private final WorkflowNoticeQueue queue = new WorkflowNoticeQueue(scenes, deliveries, recipients, JSON, CLOCK);
    private final NoticeDelivery row = new NoticeDelivery();
    private final Claim claim = new Claim(row, "lease", false);
    private final NoticeRecipient entry = WorkflowNoticeQueue.recipient(11, 7, 55L, true, NOW);

    @BeforeEach
    void ownedDelivery() {
        row.setId(11L);
        row.setAttemptCount(1);
        row.setLeaseToken(claim.token());
        row.setLeaseExpiresAt(NOW.plusSeconds(120));
        row.setStatus(Status.PROCESSING);
        row.setPreparedAt(NOW);
        row.setKind(Kind.NODE_APPROVED);
        row.setSceneCode("progress");
        row.setEventContextJson(JSON.writeValueAsString(new EventContext(1, Map.of())));
        when(deliveries.selectOneByQuery(any(QueryWrapper.class))).thenReturn(row);
        when(recipients.selectOneByQuery(any(QueryWrapper.class))).thenReturn(entry);
        when(recipients.selectListByQuery(any(QueryWrapper.class))).thenReturn(List.of(entry));
    }

    private static Scene scene(String type, boolean enabled, long version, Long template) {
        return new Scene("progress", "进度", "Progress", type, enabled, version, 1, " ", null, template);
    }

    @Test
    void missingWrongAndDisabledScenesCloseImmediately() {
        when(scenes.lock("wrong")).thenReturn(scene("SYSTEM", true, 2, null));
        when(scenes.lock("disabled")).thenReturn(scene(WorkflowSceneCatalog.EXTRA, false, 2, null));
        queue.enqueueScenes(List.of(new SceneTrigger(1, 2, 3, "missing", false, "审批", null),
                new SceneTrigger(1, 2, 4, "wrong", false, "审批", null),
                new SceneTrigger(1, 2, 5, "disabled", false, "审批", null)));
        var saved = ArgumentCaptor.forClass(NoticeDelivery.class);
        verify(deliveries, times(3)).insert(saved.capture());
        var rows = saved.getAllValues();
        assertEquals(List.of(Status.FAILED, Status.FAILED, Status.SKIPPED),
                rows.stream().map(NoticeDelivery::getStatus).toList());
        assertEquals(List.of("SCENE_CONFIGURATION_INVALID", "SCENE_CONFIGURATION_INVALID", "SCENE_DISABLED"),
                rows.stream().map(NoticeDelivery::getLastErrorCode).toList());
        assertTrue(rows.stream().allMatch(it -> NOW.equals(it.getFinishedAt())));
        verifyNoInteractions(recipients);
    }

    @Test
    void returnedTaskWithTemplateRegistersRecipientOnlyOnFirstInsert() {
        var trigger = new TaskTrigger(1, 2, 3, 4L, 7, 55L, true, "审批");
        queue.enqueueTaskMail(trigger);
        verifyNoInteractions(deliveries);
        when(scenes.lock("workflow.task.returned")).thenReturn(scene("SYSTEM", true, 2, 22L));
        when(deliveries.insert(any(NoticeDelivery.class))).thenAnswer(call -> {
            call.<NoticeDelivery>getArgument(0).setId(11L);
            return 1;
        }).thenThrow(new DuplicateKeyException("duplicate"));
        queue.enqueueTaskMail(trigger);
        queue.enqueueTaskMail(trigger);
        var saved = ArgumentCaptor.forClass(NoticeDelivery.class);
        verify(deliveries, times(2)).insert(saved.capture());
        for (var item : saved.getAllValues()) {
            assertEquals(Kind.TASK_RETURNED_MAIL, item.getKind());
            assertEquals("TASK:3:RETURNED_MAIL", item.getTriggerKey());
            assertEquals(22L, JSON.readValue(item.getPlanJson(), Plan.class).templateId());
        }
        var selected = ArgumentCaptor.forClass(NoticeRecipient.class);
        verify(recipients).insert(selected.capture());
        assertEquals(11L, selected.getValue().getDeliveryId());
        assertEquals(55L, selected.getValue().getMessageId());
        assertEquals(7, selected.getValue().getRecipientUserId());
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "finished", "reclaimed", "expired"})
    void staleWorkersCannotWriteOrFinish(String reason) {
        switch (reason) {
            case "missing" -> {
                when(deliveries.selectOneByQuery(any(QueryWrapper.class))).thenReturn(null);
                assertNull(progress.claim(11));
            }
            case "finished" -> row.setStatus(Status.DONE);
            case "reclaimed" -> row.setLeaseToken("other");
            case "expired" -> row.setLeaseExpiresAt(NOW);
            default -> throw new IllegalArgumentException("未知租约场景 " + reason);
        }
        assertThrows(WorkflowNoticeProgress.LeaseLost.class, () -> progress.publish(claim, 7));
        assertFalse(progress.finish(claim, null));
        verify(deliveries, never()).update(any(NoticeDelivery.class), eq(false));
        verifyNoInteractions(inbox, recipients);
    }

    @Test
    void halfLeaseRenewsWithoutRepublishingWrittenMessage() {
        row.setLeaseExpiresAt(NOW.plusSeconds(60));
        assertTrue(progress.publish(claim, 7));
        assertEquals(NOW.plusSeconds(120), row.getLeaseExpiresAt());
        verify(deliveries).update(row, false);
        verifyNoInteractions(inbox);
        assertEquals(55L, entry.getMessageId());
    }

    private static NotificationRecipientResolver.Result resolved(long version) {
        return new NotificationRecipientResolver.Result(NotificationRecipientResolver.Status.READY,
                "progress", version, NOW.atOffset(ZoneOffset.UTC), List.of(), List.of(7L));
    }

    @Test
    void freezeRequiresCurrentSnapshotThenKeepsPlanAndRecipients() {
        row.setPreparedAt(null);
        var current = scene(WorkflowSceneCatalog.EXTRA, true, 2, null);
        var old = scene(WorkflowSceneCatalog.EXTRA, true, 1, null);
        when(scenes.lock("progress")).thenReturn(current);
        assertFalse(progress.freeze(claim, null));
        assertFalse(progress.freeze(claim, new PreparedScene(null, null)));
        assertFalse(progress.freeze(claim, new PreparedScene(old, resolved(1))));
        verifyNoInteractions(recipients);
        verify(deliveries, never()).update(any(NoticeDelivery.class), eq(false));

        assertTrue(progress.freeze(claim, new PreparedScene(current, resolved(2))));
        assertTrue(progress.freeze(claim, null));
        assertEquals(new Plan("流程节点状态已更新", "流程节点状态已更新。", null, Map.of()),
                JSON.readValue(row.getPlanJson(), Plan.class));
        assertEquals(2L, row.getSceneVersion());
        verify(deliveries).update(row, false);
        verify(recipients).insertBatch(argThat(items -> items.size() == 1
                && items.iterator().next().getRecipientUserId() == 7), eq(200));
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "wrongType", "noResult", "wrongVersion"})
    void invalidSceneOrInconsistentResolutionFailsClosed(String reason) {
        row.setPreparedAt(null);
        var current = scene(reason.equals("wrongType") ? "SYSTEM" : WorkflowSceneCatalog.EXTRA, true, 2, null);
        when(scenes.lock("progress")).thenReturn(reason.equals("missing") ? null : current);
        var snapshot = new PreparedScene(current, reason.equals("noResult") ? null : resolved(1));
        assertTrue(progress.freeze(claim, snapshot));
        assertEquals(Status.FAILED, row.getStatus());
        assertEquals("SCENE_CONFIGURATION_INVALID", row.getLastErrorCode());
        verifyNoInteractions(recipients);
    }

    @ParameterizedTest
    @CsvSource({"OFF,OFF,", "PENDING,SKIPPED,RECIPIENT_DISABLED"})
    void disabledUserSkipsOnlyScheduledChannels(MailStatus initial, MailStatus expected, String code) {
        entry.setInAppStatus(InAppStatus.PENDING);
        entry.setMessageId(null);
        entry.setMailStatus(initial);
        assertFalse(progress.publish(claim, 7));
        assertEquals(InAppStatus.SKIPPED, entry.getInAppStatus());
        assertEquals("RECIPIENT_DISABLED", entry.getInAppErrorCode());
        assertEquals(expected, entry.getMailStatus());
        assertEquals(code, entry.getMailErrorCode());
        verifyNoInteractions(inbox);
    }

    @Test
    void invalidAddressSkipsSceneMailWithoutLookingUpTask() {
        when(recipients.activeUser(7)).thenReturn(new NoticeRecipientMapper.ActiveUser("  invalid  ", "张三"));
        ConstraintViolation<MailModels.Recipient> violation = mock();
        when(validator.validateValue(MailModels.Recipient.class, "address", "invalid")).thenReturn(Set.of(violation));
        assertNull(progress.mailRequest(claim, 7));
        assertEquals(MailStatus.SKIPPED, entry.getMailStatus());
        assertEquals("MAIL_ADDRESS_UNAVAILABLE", entry.getMailErrorCode());
        verify(deliveries, never()).openTask(anyLong(), anyInt());
    }

    @Test
    void mailRequiresWrittenMessageAndNoExistingSubmission() {
        assertNull(progress.mailRequest(new Claim(row, claim.token(), true), 7));
        entry.setInAppStatus(InAppStatus.PENDING);
        assertNull(progress.mailRequest(claim, 7));
        entry.setInAppStatus(InAppStatus.WRITTEN);
        entry.setMailLogId(41L);
        assertNull(progress.mailRequest(claim, 7));
        progress.mailError(claim, 7, "LATE_ERROR", true);
        assertEquals(MailStatus.PENDING, entry.getMailStatus());
        assertNull(entry.getMailErrorCode());
        verify(recipients, never()).activeUser(anyInt());
    }

    @ParameterizedTest
    @CsvSource({"0,TASK_CLOSED", "1,MAIL_ADDRESS_UNAVAILABLE"})
    void closedTaskAndMissingAddressSkipMail(int open, String expected) {
        row.setKind(Kind.TASK_RETURNED_MAIL);
        row.setTaskId(3L);
        when(recipients.activeUser(7)).thenReturn(new NoticeRecipientMapper.ActiveUser(null, "张三"));
        when(deliveries.openTask(3L, 7)).thenReturn(open);
        assertNull(progress.mailRequest(claim, 7));
        assertEquals(MailStatus.SKIPPED, entry.getMailStatus());
        assertEquals(expected, entry.getMailErrorCode());
        assertTrue(progress.finish(claim, null));
        assertEquals(Status.SKIPPED, row.getStatus());
    }

    @ParameterizedTest
    @CsvSource({"PENDING,PENDING,MAIL_RESULT_PENDING", "PROCESSING,PENDING,MAIL_RESULT_PENDING",
            "ACCEPTED,ACCEPTED,", "FAILED,FAILED,MAIL_FAILED", "UNKNOWN,UNKNOWN,MAIL_UNKNOWN",
            "PARTIAL,UNKNOWN,MAIL_PARTIAL_RESULT"})
    void receiptReplacesRequestAndTerminalResultsAreStable(MailModels.Status receipt, MailStatus expected, String code) {
        entry.setMailRequestJson("{}");
        assertEquals(expected == MailStatus.PENDING,
                progress.reconcile(claim, 7, new SubmissionReceipt(41L, receipt, null)));
        if (expected != MailStatus.PENDING) {
            assertNull(progress.mailRequest(claim, 7));
            progress.mailError(claim, 7, "LATE_ERROR", true);
            assertFalse(progress.reconcile(claim, 7, new SubmissionReceipt(42L, MailModels.Status.PENDING, null)));
        }
        assertEquals(41L, entry.getMailLogId());
        assertNull(entry.getMailRequestJson());
        assertEquals(expected, entry.getMailStatus());
        assertEquals(code, entry.getMailErrorCode());
        verify(recipients).update(entry, false);
    }

    @ParameterizedTest
    @CsvSource({"1,1", "2,2", "3,4", "4,8"})
    void pendingMailReleasesLeaseUntilNextAttempt(int attempt, int minutes) {
        row.setAttemptCount(attempt);
        assertTrue(progress.finish(claim, null));
        assertEquals(Status.RETRY, row.getStatus());
        assertEquals(NOW.plusMinutes(minutes), row.getNextAttemptAt());
        assertNull(row.getLeaseToken());
        assertNull(row.getLeaseExpiresAt());
        assertEquals("MAIL_RESULT_PENDING", row.getLastErrorCode());
    }

    @ParameterizedTest
    @CsvSource({"none,FAILED,RETRY_EXHAUSTED", "request,UNKNOWN,MAIL_RESULT_UNCONFIRMED",
            "log,UNKNOWN,MAIL_RESULT_UNCONFIRMED"})
    void finalAttemptPreservesWrittenMessageAndClassifiesMail(String evidence, MailStatus expected, String code) {
        row.setAttemptCount(5);
        if (evidence.equals("request")) entry.setMailRequestJson("{}");
        if (evidence.equals("log")) entry.setMailLogId(41L);
        assertTrue(progress.finish(claim, null));
        assertEquals(expected, entry.getMailStatus());
        assertEquals(code, entry.getMailErrorCode());
        assertNull(entry.getMailRequestJson());
        assertEquals(InAppStatus.WRITTEN, entry.getInAppStatus());
        assertEquals(Status.PARTIAL, row.getStatus());
        assertEquals(code, row.getLastErrorCode());
        assertNull(row.getNextAttemptAt());
    }

    @Test
    void pendingInAppExhaustionDoesNotUndoOtherRecipients() {
        row.setAttemptCount(5);
        entry.setMailStatus(MailStatus.ACCEPTED);
        var pending = WorkflowNoticeQueue.recipient(11, 8, null, false, NOW);
        when(recipients.selectListByQuery(any(QueryWrapper.class))).thenReturn(List.of(entry, pending));
        assertTrue(progress.finish(claim, null));
        assertEquals(Status.PARTIAL, row.getStatus());
        assertEquals(InAppStatus.FAILED, pending.getInAppStatus());
        assertEquals("RETRY_EXHAUSTED", pending.getInAppErrorCode());
        assertEquals(MailStatus.OFF, pending.getMailStatus());
        verify(recipients).update(pending, false);
        verify(recipients, never()).update(entry, false);
    }

    @Test
    void unpreparedFinalAttemptFailsEvenWithoutRecipients() {
        row.setAttemptCount(5);
        row.setPreparedAt(null);
        when(recipients.selectListByQuery(any(QueryWrapper.class))).thenReturn(List.of());
        assertTrue(progress.finish(claim, "PREPARATION_FAILED"));
        assertEquals(Status.FAILED, row.getStatus());
        assertEquals("PREPARATION_FAILED", row.getLastErrorCode());
    }
}
