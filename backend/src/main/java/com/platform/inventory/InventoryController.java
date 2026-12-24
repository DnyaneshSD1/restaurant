package com.platform.inventory;

import com.platform.common.security.Actor;
import com.platform.common.web.ApiResponse;
import com.platform.common.web.Cursor;
import com.platform.inventory.InventoryData.Alerts;
import com.platform.inventory.InventoryData.Ingredient;
import com.platform.inventory.InventoryData.Movement;
import com.platform.inventory.InventoryData.MovementInput;
import com.platform.inventory.InventoryData.Reason;
import com.platform.inventory.InventoryData.Recipe;
import com.platform.inventory.InventoryData.Report;
import com.platform.inventory.InventoryData.Stock;
import com.platform.inventory.InventoryData.StockLevel;
import com.platform.inventory.InventoryData.Transfer;
import com.platform.inventory.InventoryData.TransferInput;
import com.platform.subscription.RequiresFeature;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class InventoryController {
    private final Ingredients ingredients;
    private final Stocks stock;
    private final Transfers transfers;

    InventoryController(Ingredients ingredients, Stocks stock, Transfers transfers) {
        this.ingredients = ingredients;
        this.stock = stock;
        this.transfers = transfers;
    }

    // A restaurant has tens of ingredients, not thousands: lists come in one page.
    @GetMapping("/ingredients")
    @PreAuthorize("hasAuthority('inventory.view')")
    @RequiresFeature("inventory.stock")
    ApiResponse<List<Ingredient>> ingredients() {
        return ApiResponse.page("OK", ingredients.all(Actor.current()), null);
    }

    @PostMapping("/ingredients")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('inventory.adjust')")
    @RequiresFeature("inventory.stock")
    ApiResponse<Ingredient> addIngredient(@Valid @RequestBody Ingredient body) {
        return ApiResponse.ok("Ingredient added", ingredients.create(Actor.current(), body));
    }

    @PutMapping("/ingredients/{id}")
    @PreAuthorize("hasAuthority('inventory.adjust')")
    @RequiresFeature("inventory.stock")
    ApiResponse<Ingredient> changeIngredient(@PathVariable UUID id, @Valid @RequestBody Ingredient body) {
        return ApiResponse.ok("Saved", ingredients.update(Actor.current(), id, body));
    }

    @GetMapping("/menu/items/{id}/recipe")
    @PreAuthorize("hasAuthority('inventory.view')")
    @RequiresFeature("inventory.stock")
    ApiResponse<List<Recipe>> recipe(@PathVariable UUID id) {
        return ApiResponse.ok("OK", ingredients.recipes(Actor.current(), id));
    }

    @PutMapping("/menu/items/{id}/recipe")
    @PreAuthorize("hasAuthority('inventory.adjust')")
    @RequiresFeature("inventory.stock")
    ApiResponse<Recipe> setRecipe(@PathVariable UUID id, @Valid @RequestBody Recipe body) {
        return ApiResponse.ok(body.lines().isEmpty() ? "Recipe removed" : "Recipe saved", ingredients.saveRecipe(Actor.current(), id, body));
    }

    @GetMapping("/branches/{branchId}/stock")
    @PreAuthorize("hasAuthority('inventory.view')")
    @RequiresFeature("inventory.stock")
    ApiResponse<List<Stock>> stock(@PathVariable UUID branchId) {
        return ApiResponse.page("OK", stock.at(Actor.current(), branchId), null);
    }

    @PutMapping("/branches/{branchId}/stock/{ingredientId}")
    @PreAuthorize("hasAuthority('inventory.adjust')")
    @RequiresFeature("inventory.alerts")
    ApiResponse<Stock> reorderLevel(@PathVariable UUID branchId, @PathVariable UUID ingredientId, @Valid @RequestBody StockLevel body) {
        return ApiResponse.ok("Saved", stock.reorderLevel(Actor.current(), branchId, ingredientId, body.reorderLevel()));
    }

    @GetMapping("/stock-movements")
    @PreAuthorize("hasAuthority('inventory.view')")
    @RequiresFeature("inventory.stock")
    ApiResponse<List<Movement>> movements(@RequestParam(required = false) UUID branchId, @RequestParam(required = false) UUID ingredientId,
                                          @RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit) {
        int n = Cursor.limit(limit);
        return Cursor.page(stock.movements(Actor.current(), branchId, ingredientId, Cursor.parse(cursor, Cursor.NEWEST), n), n, m -> new Cursor(m.at(), m.id()));
    }

    @PostMapping("/stock-movements")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('inventory.adjust')")
    @RequiresFeature("inventory.stock")
    ApiResponse<Movement> adjust(@RequestHeader("Idempotency-Key") String key, @Valid @RequestBody MovementInput body) {
        return ApiResponse.ok("WASTE".equals(body.kind()) ? "Waste recorded" : "Stock adjusted", stock.adjust(Actor.current(), key, body));
    }

    @GetMapping("/stock-transfers")
    @PreAuthorize("hasAuthority('inventory.view')")
    @RequiresFeature("inventory.stock")
    ApiResponse<List<Transfer>> transfers(@RequestParam(required = false) UUID branchId, @RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit) {
        int n = Cursor.limit(limit);
        return Cursor.page(transfers.page(Actor.current(), branchId, Cursor.parse(cursor, Cursor.NEWEST), n), n, t -> new Cursor(t.createdAt(), t.id()));
    }

    @PostMapping("/stock-transfers")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('inventory.adjust')")
    @RequiresFeature("inventory.stock")
    ApiResponse<Transfer> send(@RequestHeader("Idempotency-Key") String key, @Valid @RequestBody TransferInput body) {
        return ApiResponse.ok("Stock sent", transfers.send(Actor.current(), key, body));
    }

    @PostMapping("/stock-transfers/{id}/receive")
    @PreAuthorize("hasAuthority('inventory.adjust')")
    @RequiresFeature(value = "inventory.stock", finishesOpenWork = true)
    ApiResponse<Transfer> receive(@PathVariable UUID id) {
        return ApiResponse.ok("Stock received", transfers.receive(Actor.current(), id));
    }

    @PostMapping("/stock-transfers/{id}/cancel")
    @PreAuthorize("hasAuthority('inventory.adjust')")
    @RequiresFeature(value = "inventory.stock", finishesOpenWork = true)
    ApiResponse<Transfer> cancel(@PathVariable UUID id, @Valid @RequestBody Reason body) {
        return ApiResponse.ok("Transfer cancelled", transfers.cancel(Actor.current(), id, body.reason()));
    }

    @GetMapping("/inventory/alerts")
    @PreAuthorize("hasAuthority('inventory.view')")
    @RequiresFeature("inventory.alerts")
    ApiResponse<Alerts> alerts(@RequestParam(required = false) UUID branchId) {
        return ApiResponse.ok("OK", stock.alerts(Actor.current(), branchId));
    }

    @GetMapping("/inventory/report")
    @PreAuthorize("hasAuthority('inventory.view')")
    @RequiresFeature("inventory.reports")
    ApiResponse<Report> report(@RequestParam UUID branchId, @RequestParam LocalDate from, @RequestParam LocalDate to) {
        return ApiResponse.ok("OK", stock.report(Actor.current(), branchId, from, to));
    }
}
