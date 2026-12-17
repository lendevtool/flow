package me.lendev.flow.docgen;

import static me.lendev.flow.audit.AuditField.visible;
import static me.lendev.flow.audit.AuditOperation.DOCGEN_PURGE_INPUT;
import static me.lendev.flow.docgen.DocGenerationSupport.*;
import static me.lendev.flow.document.DocumentGenerationFiles.Target.GENERATION;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import lombok.extern.slf4j.Slf4j;
import me.lendev.flow.docgen.entity.DocGenRecord;
import me.lendev.flow.document.DocumentCenter;
import me.lendev.flow.document.DocumentGenerationFiles;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 文档生成维护。每轮使用同一 UTC 截点，各阶段独立扫描，每条候选单独提交或回滚。
 */
@Service
@Slf4j
class DocGenerationMaintenanceService {
    private static final int PAGE_SIZE = 100;
    private static final int MAX_PAGES = 2;
    private final DocGenerationRepository repository;
    private final DocumentGenerationFiles files;
    private final DocGenerationAudit audit;
    private final DocGenerationCompletion completion;
    private final Clock clock;
    private final TransactionTemplate transactions;
    private final Stage purge = new Stage("purge-input");
    private final Stage recover = new Stage("recover-generation");
    private final Stage reclaim = new Stage("reclaim-file");

    DocGenerationMaintenanceService(DocGenerationRepository repository, DocumentGenerationFiles files,
                                    DocGenerationAudit audit, DocGenerationCompletion completion,
                                    Clock clock, PlatformTransactionManager manager) {
        this.repository = repository;
        this.files = files;
        this.audit = audit;
        this.completion = completion;
        this.clock = clock;
        transactions = new TransactionTemplate(manager);
        transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    void maintain(Duration retention, Duration timeout) {
        system("文档生成记录清理", () -> {
            var time = now(clock);
            var cutoff = time.minus(timeout);
            purge.run(time, round -> purgeInputs(round, time.minus(retention)));
            recover.run(time, round -> {
                for (var item : repository.stale(cutoff)) {
                    round.process(item.getId(), item.getCreatedAt(), () -> recoverOne(item.getId(), cutoff, time));
                }
            });
            reclaim.run(time, round -> {
                for (var item : files.unadopted(cutoff)) {
                    round.process(item.versionId(), item.updatedAt(), () ->
                            Boolean.TRUE.equals(transactions.execute(status -> reclaimOne(item))));
                }
            });
            return null;
        });
    }

    private void purgeInputs(Round round, LocalDateTime cutoff) {
        DocGenRecord after = null;
        for (int page = 0; page < MAX_PAGES; page++) {
            var rows = repository.expiredInputs(cutoff, after, PAGE_SIZE);
            for (var item : rows) {
                round.process(item.getId(), item.getFinishedAt(), () ->
                        Boolean.TRUE.equals(transactions.execute(status -> clear(item.getId(), cutoff))));
            }
            if (rows.size() < PAGE_SIZE) break;
            after = rows.getLast();
        }
    }

    private boolean clear(long id, LocalDateTime cutoff) {
        int count = repository.clearInput(id, cutoff);
        if (count == 0) return false;
        if (count != 1) throw new IllegalStateException("清理输入快照命中多条记录");
        audit.generation(DOCGEN_PURGE_INPUT, id, Map.of("purged", visible("输入快照已清理", true)));
        return true;
    }

    /**
     * 恢复事务成功提交后才登记冲突文件的回收，登记失败仍可由后续扫描处理。
     */
    private boolean recoverOne(long id, LocalDateTime cutoff, LocalDateTime time) {
        var recovery = Objects.requireNonNull(transactions.execute(status -> recoverLocked(id, cutoff, time)));
        for (var file : recovery.unused()) {
            try {
                files.discard(GENERATION, id, file.documentId(), file.id(), 0);
            } catch (RuntimeException failure) {
                log.warn("冲突文件等待后续回收，generationId={} versionId={} errorType={}",
                        id, file.id(), failure.getClass().getSimpleName());
            }
        }
        return recovery.processed();
    }

    /** 跳过已变化的记录和成功采纳唯一成品都无需回收文件，维护统计需区分二者。 */
    private record Recovery(boolean processed, List<DocumentCenter.Version> unused) {
    }

    private Recovery recoverLocked(long id, LocalDateTime cutoff, LocalDateTime time) {
        var row = repository.lockForMaintenance(id);
        if (row == null || !RUNNING.equals(row.getStatus()) || row.getCreatedAt().isAfter(cutoff)) {
            return new Recovery(false, List.of());
        }
        var ready = files.readyGeneration(id, 0);
        if (ready.size() == 1) {
            completion.accept(row, ready.getFirst(), 0, time);
            return new Recovery(true, List.of());
        }
        completion.fail(row, ready.isEmpty() ? "GENERATION_TIMEOUT" : "GENERATION_OUTPUT_CONFLICT", time);
        return new Recovery(true, ready);
    }

    private boolean reclaimOne(DocumentGenerationFiles.Unadopted item) {
        long id = item.recordId();
        if (item.target() == GENERATION) {
            var row = repository.lockForMaintenance(id);
            if (row != null && (RUNNING.equals(row.getStatus())
                    || Objects.equals(row.getOutputVersionId(), item.versionId()))) return false;
        } else {
            var version = repository.version(id, true);
            if (version != null && Objects.equals(version.getDocumentVersionId(), item.versionId())) return false;
        }
        return files.discard(item.target(), id, item.documentId(), item.versionId(), 0);
    }

    private record Stage(String name, AtomicInteger failureStreak) {
        Stage(String name) {
            this(name, new AtomicInteger());
        }

        void run(LocalDateTime time, Consumer<Round> action) {
            long start = System.nanoTime();
            var round = new Round(name, time);
            boolean scanFailed = false;
            try {
                action.accept(round);
            } catch (RuntimeException failure) {
                scanFailed = true;
                log.warn("文档维护扫描失败，task={} errorType={}", name, failure.getClass().getSimpleName());
            }
            boolean failed = scanFailed || round.failed > 0;
            int streak = failed ? failureStreak.incrementAndGet() : failureStreak.getAndSet(0);
            if (failed || round.candidates > 0 || streak > 0) {
                (failed ? log.atWarn() : log.atInfo()).log(
                        "文档维护结束，task={} elapsedMs={} candidates={} success={} skipped={} failed={} scanFailed={} oldestAgeSeconds={} consecutiveFailures={}",
                        name, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start), round.candidates, round.success,
                        round.skipped, round.failed, scanFailed, round.oldestAge, failed ? streak : 0);
            }
        }
    }

    private static final class Round {
        private final String name;
        private final LocalDateTime time;
        private int candidates;
        private int success;
        private int skipped;
        private int failed;
        private long oldestAge;

        Round(String name, LocalDateTime time) {
            this.name = name;
            this.time = time;
        }

        void process(long id, LocalDateTime since, BooleanSupplier action) {
            candidates++;
            try {
                oldestAge = Math.max(oldestAge, Duration.between(since, time).toSeconds());
                if (action.getAsBoolean()) success++;
                else skipped++;
            } catch (RuntimeException failure) {
                failed++;
                log.warn("文档维护单条处理失败，task={} candidateId={} errorType={}", name, id,
                        failure.getClass().getSimpleName());
            }
        }
    }
}
