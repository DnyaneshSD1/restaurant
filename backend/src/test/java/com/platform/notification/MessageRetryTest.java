package com.platform.notification;

import static org.assertj.core.api.Assertions.assertThat;

import com.platform.support.IntegrationTest;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class MessageRetryTest extends IntegrationTest {
    @Autowired MessageSender sender;

    private void due() {
        owner.sql("UPDATE notification SET next_attempt_at = now() WHERE status = 'QUEUED' AND channel IN ('EMAIL','SMS')").update();
    }

    @Test
    void anEmailThatFailsIsSealedAndSentLater() {
        Person p = newPerson();
        sent.failNext.set(1);
        browser().post("/auth/password-reset", Map.of("email", p.email())).ok();
        assertThat(sent.nothingTo(p.email())).isTrue();
        byte[] sealed = owner.sql("SELECT sealed FROM notification WHERE address = ? AND status = 'QUEUED'").param(p.email()).query(byte[].class).single();
        assertThat(new String(sealed, java.nio.charset.StandardCharsets.ISO_8859_1)).doesNotContain("reset-password");
        sender.sendDue(); // not due for 30 seconds yet
        assertThat(sent.nothingTo(p.email())).isTrue();
        due();
        assertThat(sender.sendDue()).isGreaterThanOrEqualTo(1);
        browser().post("/auth/password-reset/confirm", Map.of("token", sent.linkToken(p.email()), "newPassword", "another long test sentence")).ok();
        assertThat(owner.sql("SELECT count(*) FROM notification WHERE address = ? OR (status = 'SENT' AND sealed IS NOT NULL)").param(p.email()).query(Long.class).single()).isZero();
    }

    @Test
    void afterSixTriesAMessageIsGivenUpAndForgotten() {
        Person p = newPerson();
        sent.failNext.set(100);
        browser().post("/auth/password-reset", Map.of("email", p.email())).ok();
        String id = owner.sql("SELECT id::text FROM notification WHERE address = ?").param(p.email()).query(String.class).single();
        for (int i = 0; i < 6; i++) {
            due();
            sender.sendDue();
        }
        Map<String, Object> row = owner.sql("SELECT status, attempts, sealed IS NULL AS gone, address IS NULL AS no_address, last_error FROM notification WHERE id = ?::uuid").param(id).query().singleRow();
        assertThat(row).containsEntry("status", "FAILED").containsEntry("gone", true).containsEntry("no_address", true);
        assertThat((String) row.get("last_error")).contains("did not answer");
    }
}
