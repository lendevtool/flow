package me.lendev.flow.openapi;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.web.bind.annotation.RequestMethod.GET;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import me.lendev.flow.common.response.R;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Profile;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.json.JsonMapper;

/**
 * 在独立的 MVC 路由表上验证历史只读策略的来源发现、投影和快照兼容性。
 */
class ManagedReadRegistryTest {
    private static final String READ = "/read";
    private static final String PUBLIC = ManagedReadRegistry.PATH_PREFIX + "report";
    private static final Map<Class<?>, Set<String>> ALLOWED = Map.of(Row.class, Set.of("id", "name"));

    record Row(long id, String name, List<String> internal) {
    }

    private static R<Row> row(String name) {
        return R.ok(new Row(1L, name, List.of()));
    }

    @RestController
    @Profile("managed-read-fixture")
    static class SourceController {
        public R<Row> read(@RequestParam(name = "day") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate day,
                           @RequestParam(value = "active", required = false) Boolean active) {
            return row(day + ":" + active);
        }

        public R<Row> missing(String q) {
            return row(q);
        }

        public R<Row> defaults(@RequestParam(defaultValue = "1") int q) {
            return row(Integer.toString(q));
        }

        public R<Row> primitive(@RequestParam(required = false) int q) {
            return row(Integer.toString(q));
        }

        public R<Row> annotated(@RequestParam @Deprecated String q) {
            return row(q);
        }

        public R<Row> repeated(@RequestParam("q") String a, @RequestParam("q") String b) {
            return row(a + ":" + b);
        }

        public R<Row> list(@RequestParam List<String> q) {
            return row(String.join(",", q));
        }

        public R<Row> date(@RequestParam LocalDate day) {
            return row(day.toString());
        }

        public R<Row> pattern(@RequestParam @DateTimeFormat(pattern = "yyyy") LocalDate day) {
            return row(day.toString());
        }

        public R<Row> fallback(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE,
                fallbackPatterns = "yyyy") LocalDate day) {
            return row(day.toString());
        }

        public R<Row> format(@RequestParam @DateTimeFormat String q) {
            return row(q);
        }

        public Row raw() {
            return null;
        }

        public R<String> text() {
            return null;
        }
    }

    record Policy(Set<String> sourcePaths, Map<Class<?>, Set<String>> responseFields) implements ManagedReadPolicy {
        public String moduleCode() {
            return "test";
        }

        public Class<?> controllerType() {
            return SourceController.class;
        }

        public String dataScopeType() {
            return "ALL";
        }

        public String scopePolicyVersion() {
            return "1";
        }
    }

    private final RequestMappingHandlerMapping mappings = new RequestMappingHandlerMapping();
    private final SourceController controller = new SourceController();

    private void register(RequestMappingInfo.Builder builder) throws NoSuchMethodException {
        mappings.registerMapping(builder.build(), controller,
                SourceController.class.getMethod("read", LocalDate.class, Boolean.class));
    }

    private ManagedReadRegistry discover(Map<Class<?>, Set<String>> fields, boolean duplicate) {
        try (var context = new GenericApplicationContext()) {
            context.getBeanFactory().registerSingleton("mappings", mappings);
            context.refresh();
            var paths = mappings.getHandlerMethods().keySet().stream()
                    .flatMap(info -> info.getPatternValues().stream()).collect(Collectors.toSet());
            var policy = new Policy(paths, fields);
            var registry = new ManagedReadRegistry(context.getBeanProvider(RequestMappingHandlerMapping.class),
                    context, duplicate ? List.of(policy, policy) : List.of(policy), new JsonMapper());
            registry.afterSingletonsInstantiated();
            return registry;
        }
    }

    @Test
    void admitsOnlyReproducibleParametersAndWhitelistedResponses() {
        var methods = SourceController.class.getDeclaredMethods();
        for (var method : methods) {
            mappings.registerMapping(RequestMappingInfo.paths("/" + method.getName()).methods(GET).build(),
                    controller, method);
        }
        var registry = discover(ALLOWED, false);
        assertEquals(List.of(READ), Arrays.stream(methods).map(method -> "/" + method.getName())
                .filter(path -> registry.source(path) != null).toList());
        var contract = registry.source(READ).fullContract();
        assertEquals(Set.of("id", "name"), contract.fieldNames());
        assertEquals(List.of(new ManagedReadRegistry.Parameter("active", "boolean", false, null),
                new ManagedReadRegistry.Parameter("day", "string", true, "date")), contract.parameters());
        assertNull(discover(Map.of(), false).source(READ));
        assertNull(discover(Map.of(Row.class, Set.of("id", "missing")), false).source(READ));
        assertNull(discover(Map.of(Row.class, Set.of("internal")), false).source(READ));
        assertNull(discover(ALLOWED, true).source(READ));
    }

    @Test
    void conditionalAndReservedMappingsAreExcluded() throws Exception {
        for (String path : List.of("/open/a", "/admin/a", "/auth/a", "/oauth2/a", "/system-policy/a")) {
            register(RequestMappingInfo.paths(path).methods(GET));
        }
        register(RequestMappingInfo.paths("/any"));
        register(RequestMappingInfo.paths("/one", "/two").methods(GET));
        register(RequestMappingInfo.paths("/header").methods(GET).headers("x=y"));
        register(RequestMappingInfo.paths("/params").methods(GET).params("x=y"));
        register(RequestMappingInfo.paths("/body").methods(GET).consumes("application/json"));
        register(RequestMappingInfo.paths("/other").methods(GET).produces("text/plain"));
        register(RequestMappingInfo.paths("/many").methods(GET).produces("application/json", "text/plain"));
        register(RequestMappingInfo.paths("/negated").methods(GET).produces("!application/json"));
        register(RequestMappingInfo.paths(READ).methods(GET).produces("application/json"));
        var registry = discover(ALLOWED, false);
        assertNotNull(registry.source(READ));
        for (var info : mappings.getHandlerMethods().keySet()) {
            for (var path : info.getPatternValues()) {
                if (!READ.equals(path)) assertNull(registry.source(path), path);
            }
        }
        assertTrue(registry.routes().contains(new ManagedReadRegistry.Route("/any", "ANY")));
    }

    @Test
    void storedProjectionRequiresMatchingRouteScopeSignatureAndFields() throws Exception {
        register(RequestMappingInfo.paths(READ).methods(GET));
        var registry = discover(ALLOWED, false);
        var source = registry.source(READ);
        String hash = source.hash();
        String snapshot = registry.writeContract(source.contract(Set.of("name")));
        assertTrue(registry.matches(PUBLIC, "GET", "v1", "ALL", READ, hash, snapshot));
        assertFalse(registry.matches(PUBLIC, "POST", "v1", "ALL", READ, hash, snapshot));
        assertFalse(registry.matches(PUBLIC, "GET", "v2", "ALL", READ, hash, snapshot));
        assertFalse(registry.matches(READ, "GET", "v1", "ALL", READ, hash, snapshot));
        assertFalse(registry.matches(PUBLIC, "GET", "v1", "OTHER", READ, hash, snapshot));
        assertFalse(registry.matches(PUBLIC, "GET", "v1", "ALL", null, hash, snapshot));
        assertFalse(registry.matches(PUBLIC, "GET", "v1", "ALL", READ, "stale", snapshot));
        assertNull(registry.matchingBinding(READ, hash, null, "ALL"));
        assertNull(registry.matchingBinding(READ, hash, "{", "ALL"));
        assertNull(registry.readContract("""
                {"parameters":[],"fields":[{"type":"string"}]}
                """));
        assertNull(registry.matchingBinding(READ, hash, snapshot.replace("\"name\":\"name\"", "\"name\":\"unknown\""), "ALL"));
        assertNull(source.contract(Set.of("id", "internal")));
        assertNull(source.contract(Set.of()));
    }
}
