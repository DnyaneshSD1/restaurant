package com.platform.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.jayway.jsonpath.PathNotFoundException;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import tools.jackson.databind.ObjectMapper;

/** Behaves like a browser (cookies and a CSRF token) or like one of our apps (tokens in headers). */
public class Caller {
    private final MockMvc mvc;
    private final ObjectMapper json;
    private final boolean app;
    public final Map<String, String> cookies = new LinkedHashMap<>();
    public String csrf;
    public String accessToken;
    public String refreshToken;

    Caller(MockMvc mvc, ObjectMapper json, boolean app) {
        this.mvc = mvc;
        this.json = json;
        this.app = app;
    }

    public Reply get(String path) {
        return send(HttpMethod.GET, path, null, r -> {});
    }

    public Reply post(String path, Object body) {
        return send(HttpMethod.POST, path, body, r -> {});
    }

    public Reply send(HttpMethod method, String path, Object body, Consumer<MockHttpServletRequestBuilder> extra) {
        try {
            MockHttpServletRequestBuilder request = MockMvcRequestBuilders.request(method, "/api/v1" + path);
            if (body != null) {
                request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
            }
            if (app) {
                request.header("X-Client", "app");
                if (accessToken != null) {
                    request.header("Authorization", "Bearer " + accessToken);
                }
            } else {
                cookies.forEach((name, value) -> request.cookie(new Cookie(name, value)));
                if (csrf != null) {
                    request.header("X-CSRF-Token", csrf);
                }
            }
            extra.accept(request);
            Reply reply = new Reply(mvc.perform(request).andReturn().getResponse());
            remember(reply);
            return reply;
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private void remember(Reply reply) {
        for (Cookie c : reply.raw.getCookies()) {
            if (c.getMaxAge() == 0) {
                cookies.remove(c.getName());
            } else {
                cookies.put(c.getName(), c.getValue());
            }
        }
        String token = reply.textOrNull("$.data.csrfToken");
        csrf = token == null ? csrf : token;
        accessToken = app && reply.textOrNull("$.data.accessToken") != null ? reply.text("$.data.accessToken") : accessToken;
        refreshToken = app && reply.textOrNull("$.data.refreshToken") != null ? reply.text("$.data.refreshToken") : refreshToken;
    }

    public static class Reply {
        public final MockHttpServletResponse raw;

        Reply(MockHttpServletResponse raw) {
            this.raw = raw;
        }

        public Reply ok() {
            assertThat(raw.getStatus()).as(body()).isBetween(200, 299);
            return this;
        }

        public Reply created() {
            assertThat(raw.getStatus()).as(body()).isEqualTo(201);
            return this;
        }

        public Reply refused(int status, String code) {
            assertThat(raw.getStatus()).as(body()).isEqualTo(status);
            return is("$.success", false).is("$.code", code);
        }

        public Reply is(String path, Object expected) {
            assertThat((Object) JsonPath.read(body(), path)).as(path + " in " + body()).isEqualTo(expected);
            return this;
        }

        public <T> T read(String path) {
            return JsonPath.read(body(), path);
        }

        public String text(String path) {
            return JsonPath.read(body(), path).toString();
        }

        String textOrNull(String path) {
            try {
                Object value = body().isEmpty() ? null : JsonPath.read(body(), path);
                return value == null ? null : value.toString();
            } catch (PathNotFoundException e) {
                return null;
            }
        }

        public String body() {
            return new String(raw.getContentAsByteArray(), StandardCharsets.UTF_8);
        }
    }
}
