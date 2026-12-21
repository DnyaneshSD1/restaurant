package com.platform.menu;

import com.platform.common.database.TenantTransactions;
import com.platform.common.security.Actor;
import com.platform.common.web.ApiException;
import com.platform.common.web.ApiResponse;
import com.platform.common.web.Cursor;
import com.platform.common.web.ErrorCode;
import com.platform.menu.MenuData.AddonGroup;
import com.platform.menu.MenuData.BranchItem;
import com.platform.menu.MenuData.Category;
import com.platform.menu.MenuData.ImportResult;
import com.platform.menu.MenuData.Item;
import com.platform.menu.MenuData.ItemInput;
import com.platform.restaurant.Branches;
import com.platform.restaurant.Restaurants;
import com.platform.subscription.RequiresFeature;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
@RequiresFeature("menu.core")
class MenuController {
    private static final int LARGEST_FILE = 2 * 1024 * 1024;
    private final MenuEditor editor;
    private final MenuReader reader;
    private final MenuFile file;
    private final Branches branches;
    private final Restaurants restaurants;
    private final TenantTransactions transactions;
    private final JdbcClient jdbc;

    MenuController(MenuEditor editor, MenuReader reader, MenuFile file, Branches branches, Restaurants restaurants, TenantTransactions transactions, JdbcClient jdbc) {
        this.editor = editor;
        this.reader = reader;
        this.file = file;
        this.branches = branches;
        this.restaurants = restaurants;
        this.transactions = transactions;
        this.jdbc = jdbc;
    }

    @GetMapping("/menu/categories")
    @PreAuthorize("hasAuthority('menu.view')")
    ApiResponse<List<Category>> categories() {
        return ApiResponse.ok("OK", editor.categories(Actor.current()));
    }

    @PostMapping("/menu/categories")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('menu.manage')")
    ApiResponse<Category> addCategory(@Valid @RequestBody Category body) {
        return ApiResponse.ok("Category added", editor.saveCategory(Actor.current(), null, body));
    }

    @PutMapping("/menu/categories/{id}")
    @PreAuthorize("hasAuthority('menu.manage')")
    ApiResponse<Category> editCategory(@PathVariable UUID id, @Valid @RequestBody Category body) {
        return ApiResponse.ok("Saved", editor.saveCategory(Actor.current(), id, body));
    }

    /** A menu is small and edited as a whole, so the cursor is simply how many items came before. */
    @GetMapping("/menu/items")
    @PreAuthorize("hasAuthority('menu.view')")
    ApiResponse<List<Item>> items(@RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit) {
        List<Item> all = editor.items(Actor.current());
        int from;
        try {
            from = cursor == null || cursor.isBlank() ? 0 : Math.clamp(Integer.parseInt(cursor), 0, all.size());
        } catch (NumberFormatException e) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "That page link is not valid.");
        }
        int to = Math.min(all.size(), from + Cursor.limit(limit));
        return ApiResponse.page("OK", all.subList(from, to), to < all.size() ? String.valueOf(to) : null);
    }

    @PostMapping("/menu/items")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('menu.manage')")
    ApiResponse<Item> addItem(@Valid @RequestBody ItemInput body) {
        return ApiResponse.ok("Item added", editor.saveItem(Actor.current(), null, body));
    }

    @PutMapping("/menu/items/{id}")
    @PreAuthorize("hasAuthority('menu.manage')")
    ApiResponse<Item> editItem(@PathVariable UUID id, @Valid @RequestBody ItemInput body) {
        return ApiResponse.ok("Saved", editor.saveItem(Actor.current(), id, body));
    }

    @DeleteMapping("/menu/items/{id}")
    @PreAuthorize("hasAuthority('menu.manage')")
    ApiResponse<Void> archive(@PathVariable UUID id) {
        editor.archive(Actor.current(), id);
        return ApiResponse.ok("Item removed", null);
    }

    @GetMapping("/menu/addon-groups")
    @PreAuthorize("hasAuthority('menu.view')")
    ApiResponse<List<AddonGroup>> groups() {
        return ApiResponse.ok("OK", editor.groups(Actor.current()));
    }

    @PostMapping("/menu/addon-groups")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('menu.manage')")
    ApiResponse<AddonGroup> addGroup(@Valid @RequestBody AddonGroup body) {
        return ApiResponse.ok("Group added", editor.saveGroup(Actor.current(), null, body));
    }

    @PutMapping("/menu/addon-groups/{id}")
    @PreAuthorize("hasAuthority('menu.manage')")
    ApiResponse<AddonGroup> editGroup(@PathVariable UUID id, @Valid @RequestBody AddonGroup body) {
        return ApiResponse.ok("Saved", editor.saveGroup(Actor.current(), id, body));
    }

    @PostMapping(value = "/menu/import", consumes = "text/csv")
    @PreAuthorize("hasAuthority('menu.manage')")
    ApiResponse<ImportResult> load(HttpServletRequest request) throws IOException {
        byte[] bytes = request.getInputStream().readNBytes(LARGEST_FILE + 1);
        if (bytes.length > LARGEST_FILE) {
            throw ApiException.field("file", "Use a file smaller than 2 MB.");
        }
        return ApiResponse.ok("OK", file.load(Actor.current(), new String(bytes, StandardCharsets.UTF_8)));
    }

    @GetMapping(value = "/menu/export")
    @PreAuthorize("hasAuthority('menu.view')")
    ResponseEntity<byte[]> export() {
        // The mark at the start makes Excel read Hindi and other scripts correctly.
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_TYPE, "text/csv; charset=utf-8").header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"menu.csv\"")
                .body(("\uFEFF" + file.export(Actor.current())).getBytes(StandardCharsets.UTF_8));
    }

    @GetMapping("/branches/{branchId}/menu-items")
    @PreAuthorize("hasAuthority('menu.view')")
    ApiResponse<List<BranchItem>> branchItems(@PathVariable UUID branchId) {
        return ApiResponse.ok("OK", editor.branchItems(Actor.current(), branchId));
    }

    @PutMapping("/branches/{branchId}/menu-items/{id}")
    @PreAuthorize("hasAuthority('menu.manage')")
    ApiResponse<BranchItem> setBranchItem(@PathVariable UUID branchId, @PathVariable UUID id, @Valid @RequestBody BranchItem body) {
        return ApiResponse.ok("Saved", editor.setBranchItem(Actor.current(), branchId, id, body));
    }

    @GetMapping("/branches/{branchId}/menu")
    @PreAuthorize("hasAuthority('menu.view')")
    ApiResponse<PublicMenu> branchMenu(@PathVariable UUID branchId) {
        Actor actor = Actor.current();
        actor.requireBranch(branchId);
        return ApiResponse.ok("OK", transactions.in(actor.tenant(), () -> new PublicMenu(restaurants.profile(actor.tenantId()), branchId, reader.publicMenu(branchId, branches.trading(jdbc, branchId).zone()))));
    }
}
