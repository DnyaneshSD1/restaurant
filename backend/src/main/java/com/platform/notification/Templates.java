package com.platform.notification;

import com.platform.common.web.ApiException;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Super Admin may reword a message. The values in braces are filled by code, so they must stay as they are. */
@Service
public class Templates {
    private static final Pattern VALUE = Pattern.compile("\\{([a-zA-Z]+)\\}");

    public record Template(String code, String channel, String subject, String body, String dltTemplateRef) {}

    public java.util.List<Template> all(JdbcClient db) {
        return db.sql("SELECT code, channel, subject, body, dlt_template_ref FROM notification_template WHERE locale = 'en-IN' ORDER BY code, channel").query(Template.class).list();
    }

    public Template update(JdbcClient db, String code, String channel, String subject, String body) {
        Template now = db.sql("SELECT code, channel, subject, body, dlt_template_ref FROM notification_template WHERE code = ? AND channel = ? AND locale = 'en-IN'")
                .param(code).param(channel).query(Template.class).optional().orElseThrow(ApiException::notFound);
        if (!values(now.body()).equals(values(body))) {
            throw ApiException.field("body", "Keep exactly these values in braces: " + String.join(", ", values(now.body()).stream().map(v -> "{" + v + "}").sorted().toList()) + ".");
        }
        if ("EMAIL".equals(channel) && (subject == null || subject.isBlank())) {
            throw ApiException.field("subject", "An email needs a subject.");
        }
        if ("SMS".equals(channel) && now.dltTemplateRef() != null) {
            // An approved SMS template must match its registration word for word, or operators drop the message.
            throw ApiException.field("body", "This text message is registered with the operators. Register the new wording first, then change it here.");
        }
        db.sql("UPDATE notification_template SET subject = ?, body = ? WHERE code = ? AND channel = ? AND locale = 'en-IN'")
                .param("EMAIL".equals(channel) ? subject.strip() : null).param(body.strip()).param(code).param(channel).update();
        return new Template(code, channel, "EMAIL".equals(channel) ? subject.strip() : null, body.strip(), now.dltTemplateRef());
    }

    private static Set<String> values(String text) {
        Matcher m = VALUE.matcher(text);
        return m.results().map(r -> r.group(1)).collect(Collectors.toSet());
    }
}
