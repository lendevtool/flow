package me.lendev.flow.mail;

import static me.lendev.flow.mail.MailModels.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.Base64;
import java.util.stream.Stream;

import me.lendev.flow.mail.MailAdminModels.AccountRequest;
import me.lendev.flow.mail.persistence.MailAccount;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.json.JsonMapper;

/**
 * 在内存中校验邮箱连接参数，用测试专用密钥核对更新后的凭据和认证目标。
 */
class MailAccountConfigurationTest {
    private static final String CLIENT = "f73a7afd-bf20-4e22-9b0c-879ccf90bb73";
    private static final String TENANT = "tenant.example";
    private static final Endpoint IMAP = new Endpoint("imap.example.org", 993, "reader", Tls.SSL);
    private static final Endpoint SMTP = new Endpoint("smtp.example.org", 587, "sender", Tls.STARTTLS);
    private static final Settings MAIL = new Settings(IMAP, SMTP, null);
    private static final Settings GRAPH = new Settings(null, null, new GraphSettings(TENANT, CLIENT));
    private static final Credentials SAVED = new Credentials("old-reader", "old-sender", null);
    private final JsonMapper json = new JsonMapper();
    private final MailCredentialsCipher cipher = new MailCredentialsCipher(json,
            Base64.getEncoder().encodeToString(new byte[32]));
    private final MailAccountConfiguration configuration = new MailAccountConfiguration(cipher, json);

    private static AccountRequest request(Provider provider, Settings settings) {
        return new AccountRequest("test", "测试邮箱", provider, "user@example.org", settings, null, true);
    }

    private static AccountRequest graph(GraphSettings identity) {
        return request(Provider.GRAPH, new Settings(null, null, identity));
    }

    private MailAccount existing(Provider provider, Settings settings, Credentials saved) {
        var row = new MailAccount();
        row.setProvider(provider);
        row.setConfigJson(configuration.writeSettings(settings));
        row.setCredentialCiphertext(cipher.seal(provider, saved));
        return row;
    }

    private static void invalid(String code, Executable action) {
        var error = assertThrows(MailOperationException.class, action);
        assertEquals(HttpStatus.BAD_REQUEST, error.status());
        assertEquals(code, error.code());
    }

    static Stream<GraphSettings> invalidApplications() {
        return Stream.of(null, new GraphSettings(null, CLIENT), new GraphSettings(TENANT, null),
                new GraphSettings("bad tenant", CLIENT), new GraphSettings(TENANT, "invalid"));
    }

    @ParameterizedTest
    @MethodSource("invalidApplications")
    void graphRequiresValidTenantAndClient(GraphSettings identity) {
        var input = graph(identity);
        invalid("MAIL_GRAPH_SETTINGS_INVALID", () -> MailAccountConfiguration.validateSettings(input));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", CLIENT, " user+tag@example.org "})
    void mailboxMayBeAbsentAnObjectIdOrAUserPrincipalName(String mailbox) {
        var input = graph(new GraphSettings(" " + TENANT, CLIENT + " ", mailbox));
        var settings = MailAccountConfiguration.validateSettings(input);
        var expected = mailbox == null || mailbox.isBlank() ? null : mailbox.strip();
        assertEquals(new GraphSettings(TENANT, CLIENT, expected), settings.graph());
        assertEquals(settings, configuration.readSettings(configuration.writeSettings(settings)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"@example.org", "account", "name@@example.org", "a b@example.org", "user@", "a@bad host"})
    void invalidMailboxIsRejectedSeparatelyFromApplication(String mailbox) {
        var input = graph(new GraphSettings(TENANT, CLIENT, mailbox));
        invalid("MAIL_GRAPH_MAILBOX_ID_INVALID", () -> MailAccountConfiguration.validateSettings(input));
    }

    @Test
    void mailboxLengthCountsTheEntirePrincipalName() {
        var mailbox = "a".repeat(254 - "@example.org".length()) + "@example.org";
        var valid = graph(new GraphSettings(TENANT, CLIENT, mailbox));
        assertEquals(mailbox, MailAccountConfiguration.validateSettings(valid).graph().mailboxId());
        var tooLong = graph(new GraphSettings(TENANT, CLIENT, "a" + mailbox));
        invalid("MAIL_GRAPH_MAILBOX_ID_INVALID", () -> MailAccountConfiguration.validateSettings(tooLong));
    }

    static Stream<Endpoint> invalidEndpoints() {
        return Stream.of(null, new Endpoint(null, 993, "reader", Tls.SSL),
                new Endpoint(" ", 993, "reader", Tls.SSL),
                new Endpoint("a".repeat(254), 993, "reader", Tls.SSL),
                new Endpoint("bad host", 993, "reader", Tls.SSL),
                new Endpoint(IMAP.host(), 0, "reader", Tls.SSL),
                new Endpoint(IMAP.host(), 65536, "reader", Tls.SSL),
                new Endpoint(IMAP.host(), 993, "reader", null),
                new Endpoint(IMAP.host(), 993, null, Tls.SSL),
                new Endpoint(IMAP.host(), 993, "  ", Tls.SSL),
                new Endpoint(IMAP.host(), 993, "a".repeat(255), Tls.SSL),
                new Endpoint(IMAP.host(), 993, "test\nreader", Tls.SSL));
    }

    @ParameterizedTest
    @MethodSource("invalidEndpoints")
    void bothProtocolsRequireValidConnectionDetails(Endpoint invalidEndpoint) {
        var imap = request(Provider.IMAP_SMTP, new Settings(invalidEndpoint, SMTP, null));
        var smtp = request(Provider.IMAP_SMTP, new Settings(IMAP, invalidEndpoint, null));
        invalid("MAIL_ENDPOINT_INVALID", () -> MailAccountConfiguration.validateSettings(imap));
        invalid("MAIL_ENDPOINT_INVALID", () -> MailAccountConfiguration.validateSettings(smtp));
    }

    @Test
    void endpointsAcceptPortBoundariesAndBothIpv6Forms() {
        var reader = new Endpoint(" 2001:db8::1 ", 1, " reader ", Tls.SSL);
        var sender = new Endpoint("[2001:db8::2]", 65535, "s".repeat(254), Tls.STARTTLS);
        var input = request(Provider.IMAP_SMTP, new Settings(reader, sender, null));
        var normalized = MailAccountConfiguration.validateSettings(input);
        assertEquals(new Endpoint("2001:db8::1", 1, "reader", Tls.SSL), normalized.imap());
        assertEquals(sender, normalized.smtp());
    }

    @Test
    void zoneIdentifierCaseChangeRequiresANewPassword() {
        var old = new Endpoint("fe80::1%eth0", 993, "reader", Tls.SSL);
        var next = new Endpoint("fe80::1%ETH0", 993, "reader", Tls.SSL);
        var row = existing(Provider.IMAP_SMTP, new Settings(old, SMTP, null), SAVED);
        var input = request(Provider.IMAP_SMTP, new Settings(next, SMTP, null));
        var settings = MailAccountConfiguration.validateSettings(input);
        invalid("MAIL_CREDENTIAL_REQUIRED", () -> configuration.nextCiphertext(row, Provider.IMAP_SMTP, settings, null));
        var replacement = new Credentials("new-reader", null, null);
        var updated = configuration.nextCiphertext(row, Provider.IMAP_SMTP, settings, replacement);
        assertEquals(new Credentials("new-reader", SAVED.smtpPassword(), null), cipher.open(Provider.IMAP_SMTP, updated));
    }

    @Test
    void incompletePreviousSettingsRequireCredentialsForMissingProtocol() {
        var row = existing(Provider.IMAP_SMTP, new Settings(null, SMTP, null), SAVED);
        var smtpOnly = new Credentials(null, "new-sender", null);
        invalid("MAIL_CREDENTIAL_REQUIRED", () -> configuration.nextCiphertext(row, Provider.IMAP_SMTP, MAIL, smtpOnly));
        var imapOnly = new Credentials("new-reader", " ", null);
        String updated = configuration.nextCiphertext(row, Provider.IMAP_SMTP, MAIL, imapOnly);
        assertEquals(new Credentials("new-reader", SAVED.smtpPassword(), null), cipher.open(Provider.IMAP_SMTP, updated));
    }

    @Test
    void caseInsensitiveMatchDoesNotMakeInvalidStoredIdentifiersReusable() {
        // Unicode 开尔文符号与 ASCII 的 K 忽略大小写后相等，旧记录仍须通过原格式校验。
        String legacy = "\u212A.example.org";
        String current = "k.example.org";
        assertTrue(current.equalsIgnoreCase(legacy));

        var previousGraph = new Settings(null, null, new GraphSettings(legacy, CLIENT));
        var graphRow = existing(Provider.GRAPH, previousGraph, new Credentials(null, null, "old"));
        var nextGraph = MailAccountConfiguration.validateSettings(graph(new GraphSettings(current, CLIENT)));
        invalid("MAIL_CREDENTIAL_REQUIRED", () -> configuration.nextCiphertext(graphRow, Provider.GRAPH, nextGraph, null));

        var previousMail = new Settings(new Endpoint(legacy, 993, "reader", Tls.SSL), SMTP, null);
        var mailRow = existing(Provider.IMAP_SMTP, previousMail, SAVED);
        var endpoints = new Settings(new Endpoint(current, 993, "reader", Tls.SSL), SMTP, null);
        var nextMail = MailAccountConfiguration.validateSettings(request(Provider.IMAP_SMTP, endpoints));
        invalid("MAIL_CREDENTIAL_REQUIRED", () -> configuration.nextCiphertext(mailRow, Provider.IMAP_SMTP, nextMail, null));
    }

    @Test
    void graphWithoutPreviousIdentityRequiresExplicitSecret() {
        var row = existing(Provider.GRAPH, new Settings(null, null, null), new Credentials(null, null, "old"));
        invalid("MAIL_CREDENTIAL_REQUIRED", () -> configuration.nextCiphertext(row, Provider.GRAPH, GRAPH, null));
        var replacement = new Credentials(null, null, "new");
        String updated = configuration.nextCiphertext(row, Provider.GRAPH, GRAPH, replacement);
        assertEquals(replacement, cipher.open(Provider.GRAPH, updated));
    }

    @Test
    void newGraphAccountRequiresNonblankSecretWithinLimit() {
        var row = new MailAccount();
        var blank = new Credentials(null, null, " ");
        invalid("MAIL_CREDENTIAL_REQUIRED", () -> configuration.nextCiphertext(row, Provider.GRAPH, GRAPH, blank));
        var oversized = new Credentials(null, null, "a".repeat(2049));
        invalid("MAIL_CREDENTIAL_INVALID", () -> configuration.nextCiphertext(row, Provider.GRAPH, GRAPH, oversized));
        var longest = new Credentials(null, null, "a".repeat(2048));
        var stored = configuration.nextCiphertext(row, Provider.GRAPH, GRAPH, longest);
        assertEquals(longest, cipher.open(Provider.GRAPH, stored));
    }

    @Test
    void partialUpdateRejectsBlankPasswordRecoveredFromOldCiphertext() {
        var row = existing(Provider.IMAP_SMTP, MAIL, new Credentials("old-reader", " ", null));
        var replacement = new Credentials("new-reader", null, null);
        invalid("MAIL_CREDENTIAL_REQUIRED", () -> configuration.nextCiphertext(row, Provider.IMAP_SMTP, MAIL, replacement));
    }

    @Test
    void missingConfigurationCannotBeUsedAsAnEmptyConnection() {
        var error = assertThrows(MailOperationException.class, () -> configuration.readSettings(null));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, error.status());
        assertEquals("MAIL_CONFIG_UNAVAILABLE", error.code());
    }
}
