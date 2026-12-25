/** Each restaurant's own payments: the till, payment links, refunds, the register, settlements and its Razorpay account. */
@org.springframework.modulith.ApplicationModule(allowedDependencies = {"common", "billing", "subscription", "employee"})
package com.platform.payment;
