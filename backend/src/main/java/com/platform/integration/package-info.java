/**
 * Delivery apps (Zomato, Swiggy, a middleware): connections, menu matching, their orders and the status and stock
 * they are told. Each app is reached only through its own adapter; an app without one waits for approval.
 */
@org.springframework.modulith.ApplicationModule(allowedDependencies = {"common", "order", "menu", "subscription", "employee"})
package com.platform.integration;
