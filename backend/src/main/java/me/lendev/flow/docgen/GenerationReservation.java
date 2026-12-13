package me.lendev.flow.docgen;

import static me.lendev.flow.audit.AuditField.visible;
import static me.lendev.flow.audit.AuditOperation.DOCGEN_CREATE;
import static me.lendev.flow.docgen.DocGenerationModels.*;
import static me.lendev.flow.docgen.DocGenerationSupport.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import lombok.RequiredArgsConstructor;
import me.lendev.flow.docgen.entity.DocGenRecord;
import me.lendev.flow.docgen.entity.DocGenVersion;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 校验请求键和输入摘要，预约时在短事务内加锁复核当前模板版本。
 */
@RequiredArgsConstructor
class GenerationReservation {
    private final DocGenerationRepository repository;
    private final DocGenerationTemplates templates;
    private final DocGenerationAudit audit;
    private final ObjectMapper json;
    private final Clock clock;
    private final TransactionTemplate transactions;

    private static final int INPUT_BYTES = 4 * 1024 * 1024;
    private static final int INPUT_DEPTH = 32;

    DocGenRecord create(Actor actor, String key, String hash, long versionId, JsonNode input) {
        return transactions.execute(status -> reserve(actor, key, hash, versionId, input));
    }

    private DocGenRecord reserve(Actor actor, String key, String hash, long versionId, JsonNode input) {
        currentVersion(versionId, true);
        var row = new DocGenRecord();
        row.setTemplateVersionId(versionId);
        row.setCreatedBy(actor.userId());
        row.setCreatedByAppId(actor.appId());
        row.setRequestKey(key);
        row.setRequestHash(hash);
        row.setInputJson(input);
        row.setStatus(RUNNING);
        row.setCreatedAt(now(clock));
        repository.insert(row);
        audit.generation(DOCGEN_CREATE, row.getId(), Map.of("templateVersionId", visible("模板版本", versionId)));
        return row;
    }

    DocGenVersion currentVersion(long id, boolean lockTemplate) {
        var version = repository.version(id, false);
        if (version == null || !PUBLISHED.equals(version.getStatus())) throw DocGenerationFailure.templateMissing();
        var template = templates.require(version.getTemplateId(), lockTemplate);
        Boolean enabled = template.getEnabled();
        if (enabled == null || !enabled.booleanValue() || !Objects.equals(template.getCurrentVersionId(), id)) {
            throw DocGenerationFailure.conflict("TEMPLATE_VERSION_CHANGED", "模板已停用或切换版本，请刷新");
        }
        return version;
    }

    String normalizeKey(String key) {
        if (key == null || !key.matches("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")) {
            throw DocGenerationFailure.invalid("Idempotency-Key 必须为标准 UUID");
        }
        return key.toLowerCase(Locale.ROOT);
    }

    String hash(long versionId, JsonNode input) {
        if (input == null || !input.isObject()) throw DocGenerationFailure.invalid("生成输入必须是 JSON 对象");
        byte[] content = json.writeValueAsBytes(canonical(input, 0));
        if (content.length > INPUT_BYTES) {
            throw new DocGenerationFailure(HttpStatus.CONTENT_TOO_LARGE, "FILE_TOO_LARGE", "生成输入超过 4 MiB");
        }
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update((versionId + "\n").getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest.digest(content));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("JVM 不支持 SHA-256", unavailable);
        }
    }

    private JsonNode canonical(JsonNode node, int depth) {
        if (depth > INPUT_DEPTH) throw DocGenerationFailure.invalid("生成输入嵌套层级过深");
        if (node.isObject()) {
            var sorted = json.createObjectNode();
            node.properties().stream().sorted(java.util.Map.Entry.comparingByKey())
                    .forEach(field -> sorted.set(field.getKey(), canonical(field.getValue(), depth + 1)));
            return sorted;
        }
        if (node.isArray()) {
            var sorted = json.createArrayNode();
            for (var entry : node) sorted.add(canonical(entry, depth + 1));
            return sorted;
        }
        return node;
    }
}
