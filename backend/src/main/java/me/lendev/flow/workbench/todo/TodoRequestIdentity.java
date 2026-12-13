package me.lendev.flow.workbench.todo;

import static me.lendev.flow.workbench.todo.TodoModels.*;
import static me.lendev.flow.workbench.todo.TodoService.*;

import java.util.Map;

import cn.hutool.crypto.digest.DigestUtil;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * 沿用既有摘要字段与顺序，空个人标记不参与序列化。
 */
@Component
@RequiredArgsConstructor
class TodoRequestIdentity {
    private final ObjectMapper json;

    String hash(Write request, Source source) {
        return hash(request, source, Map.of());
    }

    String hash(Write request, Source source, Map<Integer, String> tags) {
        return DigestUtil.sha256Hex(json.writeValueAsString(new Identity(content(request), source, tags)));
    }

    private record Identity(Write content, Source source,
                            @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<Integer, String> personalDimensions) {
    }
}
