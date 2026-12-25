package com.platform.storefront;

import com.platform.common.web.ApiResponse;
import com.platform.common.web.Cursor;
import com.platform.menu.PublicMenu;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Public: no sign-in. A shared cache such as a CDN may keep a page briefly; browsers check each time, so people see their own changes at once. */
@RestController
@RequestMapping("/api/v1/public/restaurants")
class StorefrontController {
    private final Storefront storefront;

    StorefrontController(Storefront storefront) {
        this.storefront = storefront;
    }

    @GetMapping
    ApiResponse<List<Storefront.Listed>> discover(@RequestParam(required = false) String q, @RequestParam(required = false) String city, @RequestParam(required = false) String cuisine,
                                                  @RequestParam(required = false) BigDecimal lat, @RequestParam(required = false) BigDecimal lng,
                                                  @RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit) {
        int size = Cursor.limit(limit);
        List<Storefront.Listed> found = storefront.discover(q, city, cuisine, lat, lng, cursor == null ? null : new String(java.util.Base64.getUrlDecoder().decode(cursor)), size);
        boolean more = found.size() > size;
        List<Storefront.Listed> page = more ? found.subList(0, size) : found;
        return ApiResponse.page("OK", page, more ? java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(page.getLast().slug().getBytes()) : null);
    }

    @GetMapping("/{slug}")
    ResponseEntity<ApiResponse<Storefront.Page>> page(@PathVariable String slug) {
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(java.time.Duration.ZERO).cachePublic().sMaxAge(java.time.Duration.ofSeconds(60))).body(ApiResponse.ok("OK", storefront.page(slug)));
    }

    @GetMapping("/{slug}/menu")
    ResponseEntity<ApiResponse<PublicMenu>> menu(@PathVariable String slug, @RequestParam UUID branchId) {
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(java.time.Duration.ZERO).cachePublic().sMaxAge(java.time.Duration.ofSeconds(30))).body(ApiResponse.ok("OK", storefront.menu(slug, branchId)));
    }

    @GetMapping("/{slug}/reviews")
    ApiResponse<List<Storefront.Review>> reviews(@PathVariable String slug, @RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit) {
        int size = Cursor.limit(limit);
        Cursor before = Cursor.parse(cursor, Cursor.NEWEST);
        return Cursor.page(storefront.reviews(slug, before.at(), before.id(), size), size, r -> new Cursor(r.createdAt(), r.id()));
    }
}
