/** Ingredients, recipes and the stock ledger. Stock follows orders through the order module's hooks. */
@org.springframework.modulith.ApplicationModule(allowedDependencies = {"common", "menu", "restaurant", "subscription", "order", "employee"})
package com.platform.inventory;
