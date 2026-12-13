package me.lendev.flow.docgen;

import static me.lendev.flow.docgen.DocGenerationModels.*;
import static me.lendev.flow.docgen.DocGenerationSupport.*;
import static me.lendev.flow.document.DocumentGenerationFiles.Target.GENERATION;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import lombok.extern.slf4j.Slf4j;
import me.lendev.flow.docgen.DocGenerationRepository.GenerationHistoryRow;
import me.lendev.flow.docgen.entity.DocGenRecord;
import me.lendev.flow.document.DocumentCenter;
import me.lendev.flow.document.DocumentGenerationFiles;
import me.lendev.flow.document.SftpDocumentStorageProperties;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.unit.DataSize;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 文档生成服务。员工与开放应用拥有独立记录和请求幂等空间。
 */
@Service
@Slf4j
public class DocumentGenerationService {
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");
    private static final Set<String> STATUSES = Set.of(RUNNING, SUCCEEDED, FAILED);

    private final DocGenerationRepository repository;
    private final DocGenerationTemplates templates;
    private final DocumentGenerationFiles files;
    private final SftpDocumentStorageProperties sftp;
    private final Clock clock;
    private final TransactionTemplate transactions;
    private final Duration retention;
    private final Duration runningTimeout;
    private final DocGenerationQuota quota;
    private final DocGenerationMaintenanceService maintenance;
    private final DocGenerationCompletion completion;

    private final GenerationReservation reservation;
    private final GenerationRenderer renderer;

    DocumentGenerationService(DocGenerationRepository repository, DocGenerationTemplates templates,
                              DocumentGenerationFiles files, SftpDocumentStorageProperties sftp, DocGenerationTemplateGraph graph,
                              ObjectMapper json, DocGenerationAudit audit,
                              Clock clock, PlatformTransactionManager manager, DocGenerationQuota quota,
                              DocGenerationMaintenanceService maintenance, DocGenerationCompletion completion,
                              @Value("${document.generation.input-retention:30d}") Duration retention,
                              @Value("${document.generation.running-timeout:5m}") Duration runningTimeout,
                              @Value("${spring.servlet.multipart.max-file-size:5MB}") DataSize maxOutputBytes) {
        if (retention.isNegative() || runningTimeout.isZero() || runningTimeout.isNegative()) {
            throw new IllegalArgumentException("文档生成保留期、处理超时或并发配置无效");
        }
        this.repository = repository;
        this.templates = templates;
        this.files = files;
        this.sftp = sftp;
        this.clock = clock;
        this.transactions = new TransactionTemplate(manager);
        this.retention = retention;
        this.runningTimeout = runningTimeout;
        this.quota = quota;
        this.maintenance = maintenance;
        this.completion = completion;
        this.reservation = new GenerationReservation(repository, templates, audit, json, clock, transactions);
        this.renderer = new GenerationRenderer(templates, files, graph, maxOutputBytes.toBytes());
    }

    /**
     * 列出启用且已有发布版本的模板。
     */
    public List<TemplateSummary> availableTemplates() {
        return templates.available();
    }

    /**
     * 读取可用于发起生成的当前发布版本。
     */
    public CurrentTemplate availableTemplate(long id) {
        return templates.current(id);
    }

    /**
     * 以已授权的员工或应用身份生成 DOCX，相同幂等请求返回原记录。
     */
    public GenerationView generate(Actor actor, String requestKey, long templateVersionId, JsonNode input) {
        String key = reservation.normalizeKey(requestKey);
        String hash = reservation.hash(templateVersionId, input);
        var repeated = repository.byRequest(actor, key);
        if (repeated != null) return replay(repeated, hash);
        return quota.run(() -> actor.appId() == null ? renderNew(actor, key, hash, templateVersionId, input)
                : system("文档生成开放应用 " + actor.appId(), () -> renderNew(actor, key, hash, templateVersionId, input)));
    }

    /**
     * 读取指定主体自己的生成记录。
     */
    public GenerationView generation(Actor actor, long id) {
        return view(require(actor, id));
    }

    /**
     * 通过文档中心输出指定主体已经成功生成的固定成品文件。
     */
    public void download(Actor actor, long id, DocumentCenter.Download writer) {
        var row = require(actor, id);
        if (!SUCCEEDED.equals(row.getStatus())) {
            throw DocGenerationFailure.conflict("GENERATION_FILE_UNAVAILABLE", "成品尚不可下载");
        }
        try {
            if (actor.appId() == null) {
                readFile(actor, row, writer);
            } else {
                system("文档生成开放应用 " + actor.appId(), () -> {
                    readFile(actor, row, writer);
                    return null;
                });
            }
        } catch (RuntimeException failure) {
            log.warn("生成成品读取失败，generationId={}，errorType={}", id, failure.getClass().getSimpleName());
            throw unavailable();
        }
    }

    /**
     * 幂等初始化模板及其样例，返回已发布的模板版本 ID。
     */
    public long seedTemplate(SeedTemplate specification) {
        return system("文档生成样例初始化", () -> templates.seed(specification));
    }

    Slice<GenerationView> history(Actor actor, GenerationQuery filter) {
        page(filter.pageNo(), filter.pageSize());
        if (filter.templateId() != null && filter.templateId() <= 0
                || filter.status() != null && !STATUSES.contains(filter.status())
                || filter.startDate() != null && filter.endDate() != null && filter.startDate().isAfter(filter.endDate())) {
            throw DocGenerationFailure.invalid("生成记录筛选条件无效");
        }
        var result = repository.history(actor, filter, dateBoundary(filter.startDate(), false),
                dateBoundary(filter.endDate(), true));
        var cutoff = now(clock).minus(retention);
        return new Slice<>(result.records().stream().map(row -> view(row, cutoff)).toList(), result.total());
    }

    Slice<FileView> files(int actor, FileQuery filter) {
        page(filter.pageNo(), filter.pageSize());
        String keyword = text(filter.keyword(), 255, "关键词", false);
        var result = repository.files(actor, new FileQuery(filter.type(), filter.pageNo(), filter.pageSize(), keyword));
        return new Slice<>(result.records().stream().map(row -> new FileView(filter.type(), id(row.getTemplateId()),
                id(row.getTemplateVersionId()), row.getTemplateName(), row.getVersionNo(), id(row.getGenerationId()),
                row.getOriginalFileName(), row.getSizeBytes(), instant(row.getCreatedAt()), row.getStatus(),
                sftp.relativePath(row.getStorageKey()))).toList(), result.total());
    }

    JsonNode input(Actor actor, long id) {
        var found = require(actor, id);
        if (!hasInput(found)) throw new DocGenerationFailure(HttpStatus.GONE, "INPUT_EXPIRED", "输入快照已到期");
        return found.getInputJson();
    }

    /**
     * 有界回收已到期快照，并确认处理超时记录的最终状态。
     */
    public void maintain() {
        maintenance.maintain(retention, runningTimeout);
    }

    private GenerationView renderNew(Actor actor, String key, String hash, long versionId, JsonNode input) {
        var selected = reservation.currentVersion(versionId, false);
        renderer.validate(selected, input);
        DocGenRecord row;
        try {
            row = reservation.create(actor, key, hash, versionId, input);
        } catch (DuplicateKeyException duplicate) {
            var original = repository.byRequest(actor, key);
            if (original == null) throw duplicate;
            return replay(original, hash);
        }
        var result = renderer.render(actor, selected, input, row);
        if (result.errorCode() != null) {
            return failed(row, result.errorCode());
        }
        var uploaded = result.file();
        try {
            var completed = transactions.execute(status -> accept(row.getId(), uploaded, actor.fileActor()));
            if (!SUCCEEDED.equals(completed.getStatus())
                    || !Objects.equals(uploaded.id(), completed.getOutputVersionId())) {
                renderer.discard(row.getId(), uploaded, actor.fileActor());
            }
            return view(completed);
        } catch (RuntimeException failure) {
            log.warn("成品已上传，生成状态等待补偿，generationId={}，versionId={}，errorType={}",
                    row.getId(), uploaded.id(), failure.getClass().getSimpleName());
            return view(row);
        }
    }

    private DocGenRecord accept(long id, DocumentCenter.Version file, int actor) {
        var row = repository.generation(id, true);
        if (RUNNING.equals(row.getStatus())) {
            completion.accept(row, file, actor, now(clock));
        }
        return row;
    }

    private GenerationView failed(DocGenRecord row, String code) {
        return view(transactions.execute(status -> {
            var current = repository.generation(row.getId(), true);
            if (RUNNING.equals(current.getStatus())) completion.fail(current, code, now(clock));
            return current;
        }));
    }

    private void readFile(Actor actor, DocGenRecord row, DocumentCenter.Download writer) {
        files.download(GENERATION, row.getId(), row.getOutputDocumentId(), row.getOutputVersionId(), actor.fileActor(), writer);
    }

    private DocGenRecord require(Actor actor, long id) {
        var row = repository.generation(id, false);
        if (row == null || !Objects.equals(row.getCreatedBy(), actor.userId())
                || !Objects.equals(row.getCreatedByAppId(), actor.appId()))
            throw DocGenerationFailure.generationMissing();
        return row;
    }

    private GenerationView replay(DocGenRecord found, String hash) {
        if (!found.getRequestHash().equals(hash)) {
            throw DocGenerationFailure.conflict("REQUEST_KEY_CONFLICT", "同一请求键已用于不同输入");
        }
        return view(found);
    }

    private GenerationView view(DocGenRecord row) {
        var version = repository.version(row.getTemplateVersionId(), false);
        var template = templates.require(version.getTemplateId(), false);
        return view(new GenerationHistoryRow(row.getId(), template.getId(), version.getId(), template.getName(),
                version.getVersionNo(), row.getStatus(), row.getErrorCode(), row.getCreatedAt(), row.getFinishedAt(),
                row.getInputJson() != null), now(clock).minus(retention));
    }

    private static GenerationView view(GenerationHistoryRow row, LocalDateTime cutoff) {
        return new GenerationView(id(row.getId()), id(row.getTemplateId()), id(row.getTemplateVersionId()), row.getTemplateName(),
                row.getVersionNo(), row.getStatus(), row.getErrorCode(), instant(row.getCreatedAt()), instant(row.getFinishedAt()),
                hasInput(row.isInputPresent(), row.getFinishedAt(), cutoff), SUCCEEDED.equals(row.getStatus()));
    }

    private boolean hasInput(DocGenRecord row) {
        return hasInput(row.getInputJson() != null, row.getFinishedAt(), now(clock).minus(retention));
    }

    static boolean hasInput(boolean present, LocalDateTime finishedAt, LocalDateTime cutoff) {
        return present && (finishedAt == null || finishedAt.isAfter(cutoff));
    }

    private LocalDateTime dateBoundary(LocalDate date, boolean exclusive) {
        if (date == null) return null;
        if (date.getYear() < 1970 || date.getYear() > 9998) {
            throw DocGenerationFailure.invalid("生成记录查询日期超出范围");
        }
        var day = exclusive ? date.plusDays(1) : date;
        return day.atStartOfDay(BUSINESS_ZONE).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }
}
