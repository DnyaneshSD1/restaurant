/** What anyone can see without signing in: a restaurant's own page, menu and reviews, and discovery once it is allowed. */
@org.springframework.modulith.ApplicationModule(allowedDependencies = {"common", "restaurant", "menu", "subscription"})
package com.platform.storefront;
