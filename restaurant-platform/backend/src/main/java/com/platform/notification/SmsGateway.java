package com.platform.notification;

/**
 * The SMS provider. None is chosen yet: Indian providers need a registered sender and approved templates
 * first. Implement this once, as a bean, when one is.
 */
public interface SmsGateway {
    void send(String phone, String text);
}
