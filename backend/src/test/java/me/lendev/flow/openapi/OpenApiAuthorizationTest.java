package me.lendev.flow.openapi;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Set;

import me.lendev.flow.openapi.OpenApiAuthorization.TokenGrant;
import me.lendev.flow.openapi.mapper.OpenApiAccessMapper;
import me.lendev.flow.openapi.mapper.OpenApiAccessMapper.Access;
import me.lendev.flow.openapi.mapper.OpenApiAccessMapper.Client;
import me.lendev.flow.openapi.mapper.OpenApiAccessMapper.PublishedScope;
import me.lendev.flow.openapi.mapper.OpenApiAccessMapper.Secret;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import tools.jackson.databind.json.JsonMapper;

/**
 * 用临时应用和隔离的目录、存储快照验证签发范围与每次调用的授权复核。
 */
class OpenApiAuthorizationTest {
    private static final String CODE = "order.read";
    private static final String PATH = "/open/v1/orders";
    private static final String TYPE = "client_credentials";
    private static final String CLIENT = OpenApiCredentials.newClientId();
    private static final String SECRET = OpenApiCredentials.newSecret();
    private static final String BASIC = basic(CLIENT + ":" + SECRET);
    private static final JsonMapper JSON = new JsonMapper();
    private static final Duration TTL = Duration.ofSeconds(120);
    private final OpenApiAccessMapper mapper = mock(OpenApiAccessMapper.class);
    private final OpenApiRegistry registry = mock(OpenApiRegistry.class);
    private final ManagedReadRegistry managed = mock(ManagedReadRegistry.class);
    private final OpenApiRateLimits limits = mock(OpenApiRateLimits.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final ValueOperations<String, String> values = mock();
    private final OpenApiAuthorization service = authorization(true);
    private final TokenGrant token = new TokenGrant("test", 1, CLIENT, 2, 3, Set.of(CODE), Long.MAX_VALUE);
    private final OpenApiRegistry.Registration route =
            new OpenApiRegistry.Registration(CODE, null, "GET", PATH, "v1", "ALL");
    private final OpenApiCalls.Context call = new OpenApiCalls.Context("request", "127.0.0.1", LocalDateTime.MIN, 0);

    private OpenApiAuthorization authorization(boolean enabled) {
        var properties = new OpenApiProperties(enabled, "test", "https://example.invalid", 120, 60, 30, 30, Set.of());
        return new OpenApiAuthorization(properties, mapper, registry, managed, limits, redis, JSON);
    }

    private static String basic(String text) {
        return "Basic " + Base64.getEncoder().encodeToString(text.getBytes(US_ASCII));
    }

    private static OpenApiException rejected(int status, String code, Executable action) {
        var failure = assertThrows(OpenApiException.class, action);
        assertEquals(status, failure.status());
        assertEquals(code, failure.code());
        return failure;
    }

    private void signingClient() {
        when(mapper.client(CLIENT, "test")).thenReturn(new Client(1, CLIENT, true, 2));
        when(mapper.signingSecrets(eq(1L), any())).thenReturn(List.of(new Secret(3, OpenApiCredentials.secretHash(SECRET))));
        when(redis.opsForValue()).thenReturn(values);
    }

    private void publishedRoutes() {
        when(mapper.publishedScopes(1L)).thenReturn(List.of(
                new PublishedScope(CODE, "GET", PATH, "v1", "ALL", null, null, null),
                new PublishedScope("item.read", "GET", "/items", "v1", "ALL", "/source", "hash", "{}"),
                new PublishedScope("retired", "GET", "/old", "v1", "ALL", null, null, null)));
        when(registry.matches(CODE, "GET", PATH, "v1", "ALL")).thenReturn(true);
        when(managed.matches("/items", "GET", "v1", "ALL", "/source", "hash", "{}")).thenReturn(true);
    }

    @Test
    void disabledEntryAndMissingGrantTypeStopBeforeClientLookup() {
        var disabled = authorization(false);
        rejected(404, "ENDPOINT_UNAVAILABLE", () -> disabled.issue(BASIC, TYPE, null, "request"));
        rejected(400, "invalid_request", () -> service.issue(BASIC, null, null, "request"));
        rejected(400, "invalid_request", () -> service.issue(BASIC, " ", null, "request"));
        verifyNoInteractions(mapper, limits, redis);
    }

    @Test
    void malformedBasicCredentialsDoNotReachClientLookup() {
        for (String header : List.of("Bearer example", "Basic " + "a".repeat(145),
                basic("missingSeparator"), basic(CLIENT + ":invalid"), basic("invalid:" + SECRET))) {
            var failure = rejected(401, "invalid_client", () -> service.issue(header, TYPE, null, "request"));
            assertTrue(failure.challenge().startsWith("Basic "));
        }
        verifyNoInteractions(mapper, limits, redis);
    }

    @Test
    void absentAndDisabledClientsHaveTheSameResponse() {
        rejected(401, "invalid_client", () -> service.issue(BASIC, TYPE, null, "request"));
        when(mapper.client(CLIENT, "test")).thenReturn(new Client(1, CLIENT, false, 2));
        rejected(401, "invalid_client", () -> service.issue(BASIC, TYPE, null, "request"));
        verify(mapper, never()).signingSecrets(anyLong(), any());
        verifyNoInteractions(limits, redis);
    }

    @Test
    void excessiveConcurrentSigningSecretsBlockIssuance() {
        signingClient();
        String hash = OpenApiCredentials.secretHash(SECRET);
        when(mapper.signingSecrets(eq(1L), any())).thenReturn(List.of(
                new Secret(3, hash), new Secret(4, hash), new Secret(5, hash)));
        rejected(503, "DEPENDENCY_UNAVAILABLE", () -> service.issue(BASIC, TYPE, null, "request"));
        verifyNoInteractions(limits, values);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"order.read  item.read order.read"})
    void signingStoresOnlyMatchingScopesWithTheConfiguredLifetime(String scope) {
        signingClient();
        publishedRoutes();
        when(values.setIfAbsent(anyString(), anyString(), eq(TTL))).thenReturn(true);
        var response = service.issue(BASIC, TYPE, scope, "request");
        assertEquals("item.read order.read", response.scope());
        assertEquals(120, response.expiresIn());
        var key = "flow:open-api:test:token:" + OpenApiCredentials.digest(response.accessToken());
        var snapshot = ArgumentCaptor.forClass(String.class);
        var order = inOrder(limits, values);
        order.verify(limits).signingApp(1L);
        order.verify(values).setIfAbsent(eq(key), snapshot.capture(), eq(TTL));
        when(values.get(key)).thenReturn(snapshot.getValue());
        var grant = service.authenticate("Bearer " + response.accessToken());
        assertEquals(Set.of(CODE, "item.read"), grant.scopes());
        assertEquals(3L, grant.secretId());
        assertEquals(2L, grant.tokenRevision());
        assertEquals(CLIENT, grant.clientId());
        assertFalse(response.toString().contains(response.accessToken()));
    }

    @Test
    void emptyDirectoryUnknownOrOversizedScopeNeverWritesToken() {
        signingClient();
        rejected(400, "invalid_scope", () -> service.issue(BASIC, TYPE, null, "request"));
        publishedRoutes();
        rejected(400, "invalid_scope", () -> service.issue(BASIC, TYPE, "retired", "request"));
        verifyNoInteractions(values);
    }

    @Test
    void scopeLengthLimitAppliesBeforeWhitespaceIsCollapsed() {
        signingClient();
        publishedRoutes();
        when(values.setIfAbsent(anyString(), anyString(), eq(TTL))).thenReturn(true);
        String separator = " ".repeat(8192 - CODE.length() - "item.read".length());
        String tooLong = CODE + separator + " item.read";
        rejected(400, "invalid_scope", () -> service.issue(BASIC, TYPE, tooLong, "request"));
        verifyNoInteractions(values);
        var response = service.issue(BASIC, TYPE, CODE + separator + "item.read", "request");
        assertEquals("item.read order.read", response.scope());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(booleans = false)
    void unconfirmedRedisWriteDoesNotReturnToken(Boolean confirmed) {
        signingClient();
        publishedRoutes();
        when(values.setIfAbsent(anyString(), anyString(), eq(TTL))).thenReturn(confirmed);
        rejected(503, "DEPENDENCY_UNAVAILABLE", () -> service.issue(BASIC, TYPE, CODE, "request"));
        verify(values).setIfAbsent(anyString(), anyString(), eq(TTL));
    }

    @Test
    void unsupportedAuthorizationSchemeNeverReadsRedis() {
        var failure = rejected(401, "INVALID_TOKEN", () -> service.authenticate(BASIC));
        assertEquals("Bearer error=\"invalid_token\"", failure.challenge());
        verifyNoInteractions(redis);
    }

    @Test
    void missingFieldsWrongEnvironmentAndExpiredSnapshotsCannotBeUsed() {
        when(redis.opsForValue()).thenReturn(values);
        String header = "Bearer " + OpenApiCredentials.newToken();
        for (String stored : List.of("null",
                JSON.writeValueAsString(new TokenGrant("other", 1, CLIENT, 2, 3, Set.of(CODE), Long.MAX_VALUE)),
                JSON.writeValueAsString(new TokenGrant("test", 1, CLIENT, 2, 3, null, Long.MAX_VALUE)),
                JSON.writeValueAsString(new TokenGrant("test", 1, null, 2, 3, Set.of(CODE), Long.MAX_VALUE)),
                JSON.writeValueAsString(new TokenGrant("test", 1, CLIENT, 2, 3, Set.of(CODE), 0)))) {
            when(values.get(anyString())).thenReturn(stored);
            rejected(401, "INVALID_TOKEN", () -> service.authenticate(header));
        }
        verifyNoInteractions(mapper, limits);
    }

    private Access access(Long endpoint, String status, String path, String version, String source, int limit, int window) {
        return new Access(true, 2, limit, window, "ACTIVE", null, null, endpoint, status, "GET", path,
                version, "ALL", "GRANTED", 10, 60, CODE, source, "hash", "{}");
    }

    @Test
    void missingApplicationSnapshotInvalidatesBothRoutesBeforeEndpointChecks() {
        rejected(401, "INVALID_TOKEN", () -> service.authorize(token, route, call));
        rejected(401, "INVALID_TOKEN", () -> service.authorizeManaged(token, PATH, call));
        verifyNoInteractions(registry, managed, limits);
    }

    @ParameterizedTest
    @CsvSource({"false,2,ACTIVE", "true,3,ACTIVE", "true,2,"})
    void applicationOrSecretChangesInvalidatePreviouslyIssuedGrant(boolean enabled, long revision, String secretStatus) {
        var current = new Access(enabled, revision, 30, 60, secretStatus, null, null, 4L, "PUBLISHED",
                "GET", PATH, "v1", "ALL", "GRANTED", 10, 60, CODE, null, null, null);
        when(mapper.access(1L, CLIENT, 3L, CODE, "test")).thenReturn(current);
        rejected(401, "INVALID_TOKEN", () -> service.authorize(token, route, call));
        verifyNoInteractions(registry, limits);
    }

    @ParameterizedTest
    @CsvSource({",PUBLISHED,/open/v1/orders,v1", "4,DRAFT,/open/v1/orders,v1",
            "4,PUBLISHED,/other,v1", "4,PUBLISHED,/open/v1/orders,v2"})
    void managedRouteMustMatchThePublishedPathAndVersion(Long id, String status, String path, String version) {
        var access = access(id, status, path, version, "/source", 30, 60);
        when(mapper.managedAccess(1L, CLIENT, 3L, PATH, "test")).thenReturn(access);
        rejected(404, "ENDPOINT_UNAVAILABLE", () -> service.authorizeManaged(token, PATH, call));
        verifyNoInteractions(managed, limits);
    }

    @ParameterizedTest
    @CsvSource({",PUBLISHED,", "4,DRAFT,", "4,PUBLISHED,/source", "4,PUBLISHED,"})
    void staticRouteRequiresPublishedMatchingControllerAndNoSourceMapping(Long id, String status, String source) {
        var access = access(id, status, PATH, "v1", source, 30, 60);
        when(mapper.access(1L, CLIENT, 3L, CODE, "test")).thenReturn(access);
        rejected(404, "ENDPOINT_UNAVAILABLE", () -> service.authorize(token, route, call));
        verifyNoInteractions(limits);
    }

    @ParameterizedTest
    @CsvSource({"0,60", "30,0"})
    void invalidQuotaDoesNotConsumeBusinessLimit(int limit, int window) {
        var access = access(4L, "PUBLISHED", PATH, "v1", null, limit, window);
        when(mapper.access(1L, CLIENT, 3L, CODE, "test")).thenReturn(access);
        when(registry.matches(CODE, "GET", PATH, "v1", "ALL")).thenReturn(true);
        rejected(503, "DEPENDENCY_UNAVAILABLE", () -> service.authorize(token, route, call));
        verifyNoInteractions(limits);
    }

    @Test
    void matchingManagedRouteChecksBindingBeforeChargingBusinessQuota() {
        var access = access(4L, "PUBLISHED", PATH, "v1", "/source", 30, 60);
        when(mapper.managedAccess(1L, CLIENT, 3L, PATH, "test")).thenReturn(access);
        var binding = mock(ManagedReadRegistry.Binding.class);
        when(managed.matchingBinding("/source", "hash", "{}", "ALL")).thenReturn(binding);
        var result = service.authorizeManaged(token, PATH, call);
        assertEquals(new OpenApiRequest(1, CLIENT), result.caller());
        assertSame(binding, result.binding());
        var order = inOrder(managed, limits);
        order.verify(managed).matchingBinding("/source", "hash", "{}", "ALL");
        order.verify(limits).business(1L, 30, 60, 4L, 10, 60);
    }
}
