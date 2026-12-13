package me.lendev.flow.policy;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

import me.lendev.flow.common.auth.domain.DomainAuthenticator;
import me.lendev.flow.common.auth.mfa.MfaSecrets;
import me.lendev.flow.common.exception.BadRequestException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 验证认证策略的整组结构、边界与保存前置条件，不依赖实际域服务或密钥。
 */
class AuthPolicyDefinitionTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final Instant NOW = Instant.parse("2026-12-12T17:05:00Z");
    private final AuthPolicyRepository repository = mock(AuthPolicyRepository.class);
    private final DomainAuthenticator domain = mock(DomainAuthenticator.class);
    private final MfaSecrets secrets = mock(MfaSecrets.class);
    private final AuthPolicyDefinition definition = new AuthPolicyDefinition(JSON, repository, domain, secrets);

    private ObjectNode defaults() {
        return (ObjectNode) definition.defaults();
    }

    private void reject(JsonNode policy) {
        var failure = assertThrows(BadRequestException.class, () -> definition.validate(policy));
        assertEquals("error.policy.invalid", failure.getMessage());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            password | minLength              | 7
            password | minLength              | 21
            password | minLength              | 12.5
            password | minLength              | 2147483648
            password | minLength              | 9223372036854775808
            password | minLength              | null
            password | minLength              | true
            password | requiredCharacterTypes | ["digit","digit"]
            password | requiredCharacterTypes | ["other"]
            password | requiredCharacterTypes | ["a","b","c","d","e"]
            password | maxAgeSeconds          | -1
            password | temporaryTtlSeconds    | 0
            session  | idleTimeoutSeconds     | 0
            session  | absoluteTimeoutSeconds | -1
            session  | absoluteTimeoutSeconds | 1800
            captcha  | ttlSeconds             | 0
            rateLimit | windowSeconds         | 3601
            rateLimit | loginPerIp            | 0
            rateLimit | loginPerAccount       | 100001
            rateLimit | captchaPerIp          | -1
            rateLimit | changePasswordPerAccount | 0
            mfa | keyRotationDays | 3651
            mfa | keyReminderDays | 365
            """)
    void rejectsInvalidSettings(String group, String key, String value) {
        var config = defaults();
        config.withObject("/" + group).set(key, JSON.readTree(value));
        reject(config);
    }

    @Test
    void validatesKeysEvenWhenNumberOfFieldsIsUnchanged() {
        var config = defaults();
        var password = config.withObject("/password");
        password.remove("minLength");
        reject(config);
        password.put("minimumLength", 12);
        reject(config);
    }

    @Test
    void acceptsInclusiveBoundsAndNormalizesACopy() {
        var config = defaults();
        var password = config.withObject("/password");
        password.put("minLength", 8).put("maxAgeSeconds", Integer.MAX_VALUE);
        password.putArray("requiredCharacterTypes").add("digit").add("uppercase");
        config.withObject("/rateLimit").put("windowSeconds", 3600).put("loginPerIp", 100000);
        config.withObject("/mfa").put("keyRotationDays", 1).put("keyReminderDays", 0);
        var normalized = definition.normalize(config);
        assertEquals("digit", config.at("/password/requiredCharacterTypes/0").asString());
        assertEquals(JSON.readTree("[\"uppercase\",\"digit\"]"), normalized.at("/password/requiredCharacterTypes"));
        assertEquals(normalized, definition.normalize(normalized));
    }

    @Test
    void preventsLockoutBeforeAnyPasswordAgeInitialization() {
        var previous = defaults();
        previous.withObject("/login").put("domainEnabled", true);
        var next = previous.deepCopy();
        next.withObject("/login").put("localEnabled", false);
        next.withObject("/password").put("maxAgeSeconds", 3600);
        var noDomain = assertThrows(BadRequestException.class, () -> definition.beforeChange(previous, next, NOW));
        assertEquals("error.policy.domain.not-configured", noDomain.getMessage());
        verifyNoInteractions(repository);
        when(domain.configured()).thenReturn(true);
        var noAdmin = assertThrows(BadRequestException.class, () -> definition.beforeChange(previous, next, NOW));
        assertEquals("error.policy.domain.admin-required", noAdmin.getMessage());
        verify(repository, never()).initializePasswordChangedAt(any());
        when(repository.countEnabledDomainAdmins()).thenReturn(1L);
        definition.beforeChange(previous, next, NOW);
        definition.beforeChange(next, next, NOW.plusSeconds(60));
        verify(repository).initializePasswordChangedAt(LocalDateTime.ofInstant(NOW, ZoneOffset.UTC));
        verify(repository, times(1)).initializePasswordChangedAt(any());
    }

    @Test
    void requiresDependenciesOnlyWhenEnablingTheLoginMethods() {
        var previous = defaults();
        var next = defaults();
        next.withObject("/mfa").put("required", true);
        next.withObject("/login").put("domainEnabled", true);
        var error = assertThrows(BadRequestException.class, () -> definition.beforeChange(previous, next, NOW));
        assertEquals("error.mfa.not-configured", error.getMessage());
        verifyNoInteractions(domain, repository);
        when(secrets.configured()).thenReturn(true);
        when(domain.configured()).thenReturn(true);
        definition.beforeChange(previous, next, NOW);
        definition.beforeChange(next, next, NOW);
        verify(secrets, times(2)).configured();
        verify(domain).configured();
        verifyNoInteractions(repository);
    }
}
