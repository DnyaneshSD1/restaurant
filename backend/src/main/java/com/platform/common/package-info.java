/** Shared plumbing with no business rules. Every module may use it; it uses none of them. */
@org.springframework.modulith.ApplicationModule(type = org.springframework.modulith.ApplicationModule.Type.OPEN, allowedDependencies = {})
package com.platform.common;
