package me.lendev.flow.field;

import static me.lendev.flow.field.FieldChecks.*;
import static me.lendev.flow.field.FieldModels.*;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

import tools.jackson.databind.JsonNode;

/**
 * 校验附件数组和文档标识。
 */
final class AttachmentFieldRules {
    private AttachmentFieldRules() {
    }

    private static final Pattern ATTACHMENT_ID = Pattern.compile("[1-9]\\d{0,18}");

    static void attachments(JsonNode value, boolean required) {
        check(value.isArray(), "type.attachment");
        check(!required || !value.isEmpty(), REQUIRED);
        Set<String> documents = new HashSet<>();
        for (JsonNode attachment : value) {
            var documentId = attachment.path("documentId");
            var versionId = attachment.path("versionId");
            check(attachment.isObject() && attachment.size() == 2 && validAttachmentId(documentId)
                    && validAttachmentId(versionId), "attachment.reference");
            check(documents.add(documentId.asString()), "attachment.duplicate");
        }
    }

    private static boolean validAttachmentId(JsonNode value) {
        if (!value.isString()) {
            return false;
        }
        String id = value.asString();
        String limit = Long.toString(Long.MAX_VALUE);
        return ATTACHMENT_ID.matcher(id).matches() && (id.length() < limit.length() || id.compareTo(limit) <= 0);
    }
}
