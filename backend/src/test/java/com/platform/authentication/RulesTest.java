package com.platform.authentication;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.platform.common.security.SecurityProperties;
import com.platform.common.web.ApiException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class RulesTest {
    private static final byte[] RFC_SECRET = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);

    /** The last six digits of the published examples in RFC 6238, appendix B. */
    @ParameterizedTest
    @CsvSource({"59,287082", "1111111109,081804", "1111111111,050471", "1234567890,005924", "2000000000,279037", "20000000000,353130"})
    void authenticatorCodesMatchTheStandard(long second, String expected) {
        assertThat(Totp.code(RFC_SECRET, second / 30)).isEqualTo(expected);
    }

    @Test
    void aSlowClockIsForgivenButNotAnOldCode() {
        Instant now = Instant.ofEpochSecond(1234567890);
        assertThat(Totp.match(RFC_SECRET, Totp.code(RFC_SECRET, 1234567890 / 30 - 1), now)).isPresent();
        assertThat(Totp.match(RFC_SECRET, Totp.code(RFC_SECRET, 1234567890 / 30 - 2), now)).isEmpty();
    }

    @Test
    void base32MatchesTheStandard() {
        assertThat(Totp.base32("foobar".getBytes(StandardCharsets.US_ASCII))).isEqualTo("MZXW6YTBOI");
    }

    @ParameterizedTest
    @ValueSource(strings = {"short", "Password123", "aaaaaaaaaaaa", "1234567890"})
    void weakPasswordsAreRefused(String password) {
        assertThatThrownBy(() -> Passwords.check("password", password)).isInstanceOf(ApiException.class);
    }

    @Test
    void aSentenceIsAGoodPassword() {
        assertThatCode(() -> Passwords.check("password", "my dog likes idli")).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "Mozilla/5.0 (Windows NT 10.0) Chrome/140 Safari/537|Chrome on Windows", "Mozilla/5.0 (Windows NT 10.0) Chrome/140 Safari/537 Edg/140|Edge on Windows",
        "Mozilla/5.0 (iPhone; CPU iPhone OS 19_0 like Mac OS X) Version/19 Safari/604|Safari on iOS", "RestaurantPlatform/1.0 (Android)|Android app"})
    void devicesHaveNamesPeopleRecognise(String agent, String expected) {
        assertThat(Client.device(agent)).isEqualTo(expected);
    }

    @Test
    void weakOrSharedKeysStopTheApplicationFromStarting() {
        String key = "0123456789abcdef0123456789abcdef";
        assertThatThrownBy(() -> new SecurityProperties("short", key, true)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SecurityProperties(key, key, true)).isInstanceOf(IllegalArgumentException.class);
    }
}
