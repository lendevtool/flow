package me.lendev.flow.docgen;

import static me.lendev.flow.audit.AuditField.visible;
import static me.lendev.flow.audit.AuditOperation.DOCGEN_FINISH;
import static me.lendev.flow.docgen.DocGenerationSupport.FAILED;
import static me.lendev.flow.docgen.DocGenerationSupport.SUCCEEDED;
import static me.lendev.flow.document.DocumentGenerationFiles.Target.GENERATION;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import me.lendev.flow.audit.AuditField;
import me.lendev.flow.docgen.entity.DocGenRecord;
import me.lendev.flow.document.DocumentCenter;
import me.lendev.flow.document.DocumentGenerationFiles;
import org.springframework.stereotype.Component;

/**
 * 正常生成和超时恢复共用终态写入规则。调用方必须在事务内锁定并确认记录仍在运行。
 */
@Component
@RequiredArgsConstructor
@Slf4j
class DocGenerationCompletion {
    private final DocGenerationRepository repository;
    private final DocumentGenerationFiles files;
    private final DocGenerationAudit audit;

    void accept(DocGenRecord row, DocumentCenter.Version file, int actor, LocalDateTime time) {
        files.bind(GENERATION, row.getId(), file.documentId(), file.id(), actor);
        row.setOutputDocumentId(file.documentId());
        row.setOutputVersionId(file.id());
        row.setStatus(SUCCEEDED);
        finish(row, time, Map.of("status", visible("生成状态", SUCCEEDED),
                "outputVersionId", visible("成品文件版本", file.id())));
    }

    void fail(DocGenRecord row, String code, LocalDateTime time) {
        row.setStatus(FAILED);
        row.setErrorCode(code);
        finish(row, time, Map.of("status", visible("生成状态", FAILED), "errorCode", visible("失败原因", code)));
    }

    private void finish(DocGenRecord row, LocalDateTime time, Map<String, AuditField> fields) {
        row.setFinishedAt(time);
        if (repository.finish(row) != 1) throw new IllegalStateException("文档生成终态写入失败");
        audit.generation(DOCGEN_FINISH, row.getId(), fields);
        log.info("文档生成结束，generationId={} templateVersionId={} versionId={} status={} code={} elapsedMs={}",
                row.getId(), row.getTemplateVersionId(), row.getOutputVersionId(), row.getStatus(), row.getErrorCode(),
                Duration.between(row.getCreatedAt(), time).toMillis());
    }
}
