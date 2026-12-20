package com.platform.common.web;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

/** Where a page ended. Stays correct while rows are added, unlike a page number. */
public record Cursor(Instant at, UUID id) {
    public static final Cursor OLDEST = new Cursor(Instant.EPOCH, new UUID(0, 0));
    public static final Cursor NEWEST = new Cursor(Instant.parse("9999-01-01T00:00:00Z"), new UUID(-1, -1));

    public static Cursor parse(String text, Cursor start) {
        if (text == null || text.isBlank()) {
            return start;
        }
        try {
            String[] parts = new String(Base64.getUrlDecoder().decode(text), StandardCharsets.UTF_8).split("\\|");
            return new Cursor(Instant.parse(parts[0]), UUID.fromString(parts[1]));
        } catch (RuntimeException e) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "That page link is not valid.");
        }
    }

    /** Load one row more than asked for: the extra row proves there is another page. */
    public static <T> ApiResponse<List<T>> page(List<T> loaded, int limit, Function<T, Cursor> end) {
        if (loaded.size() <= limit) {
            return ApiResponse.page("OK", loaded, null);
        }
        List<T> page = loaded.subList(0, limit);
        Cursor last = end.apply(page.getLast());
        String text = Base64.getUrlEncoder().withoutPadding()
                .encodeToString((last.at() + "|" + last.id()).getBytes(StandardCharsets.UTF_8));
        return ApiResponse.page("OK", page, text);
    }

    public static int limit(Integer asked) {
        return asked == null ? 25 : Math.clamp(asked, 1, 100);
    }
}
