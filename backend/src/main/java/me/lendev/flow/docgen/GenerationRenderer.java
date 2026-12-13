package me.lendev.flow.docgen;

import static me.lendev.flow.docgen.DocGenerationModels.*;
import static me.lendev.flow.docgen.DocGenerationSupport.*;
import static me.lendev.flow.document.DocumentGenerationFiles.Target.GENERATION;

import java.io.ByteArrayInputStream;
import java.util.concurrent.TimeUnit;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import me.lendev.flow.docgen.entity.DocGenRecord;
import me.lendev.flow.docgen.entity.DocGenVersion;
import me.lendev.flow.docgen.render.RenderFailure;
import me.lendev.flow.document.DocumentCenter;
import me.lendev.flow.document.DocumentGenerationFiles;
import tools.jackson.databind.JsonNode;

/**
 * 执行模板输入校验、DOCX 渲染、大小检查和文件上传。
 */
@RequiredArgsConstructor
@Slf4j
class GenerationRenderer {
    private final DocGenerationTemplates templates;
    private final DocumentGenerationFiles files;
    private final DocGenerationTemplateGraph graph;
    private final long maxOutputBytes;

    /**
     * 渲染上传结果，成功时携带待绑定的版本，失败时携带持久化错误码。
     */
    record Result(DocumentCenter.Version file, String errorCode) {
    }

    void validate(DocGenVersion selected, JsonNode input) {
        try {
            graph.validateInput(selected, input);
        } catch (RenderFailure failure) {
            throw renderFailure(failure, false);
        }
    }

    /**
     * 预约提交后执行渲染与上传，避免在文件 I/O 期间持有数据库锁。
     */
    Result render(Actor actor, DocGenVersion selected, JsonNode input, DocGenRecord row) {
        byte[] rendered;
        try {
            rendered = graph.render(selected, input, actor.fileActor());
        } catch (RuntimeException failure) {
            String code = switch (failure) {
                case DocGenerationFailure businessFailure -> businessFailure.code();
                case RenderFailure renderFailure -> renderFailure.code();
                default -> "RENDER_FAILED";
            };
            return failed(row, code, failure);
        }
        if (rendered.length > maxOutputBytes) {
            return failed(row, "FILE_TOO_LARGE", null);
        }
        var templateName = templates.require(selected.getTemplateId(), false).getName();
        var filename = templateName.replace('/', '-').replace('\\', '-').replaceAll("\\p{Cntrl}", "")
                + "-" + row.getId() + ".docx";
        DocumentCenter.Version uploaded;
        long uploadStarted = System.nanoTime();
        try (var source = new ByteArrayInputStream(rendered)) {
            var content = new DocumentCenter.Upload(filename, DOCX_TYPE, rendered.length, source);
            uploaded = files.upload(GENERATION, row.getId(), null, actor.fileActor(), filename, content);
            log.info("成品已上传，generationId={}，uploadElapsedMs={}", row.getId(),
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - uploadStarted));
        } catch (RuntimeException | java.io.IOException failure) {
            log.warn("成品上传失败，generationId={}，uploadElapsedMs={}", row.getId(),
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - uploadStarted));
            return failed(row, "STORAGE_UNAVAILABLE", failure);
        }
        return new Result(uploaded, null);
    }

    private Result failed(DocGenRecord row, String code, Exception failure) {
        if (failure != null) {
            log.warn("文档生成失败，generationId={}，code={}，errorType={}",
                    row.getId(), code, failure.getClass().getSimpleName());
        }
        return new Result(null, code);
    }

    void discard(long id, DocumentCenter.Version file, int actor) {
        try {
            files.discard(GENERATION, id, file.documentId(), file.id(), actor);
        } catch (RuntimeException failure) {
            log.warn("未采用的生成文件暂未清理，generationId={}，versionId={}", id, file.id());
        }
    }
}
