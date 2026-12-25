package com.platform.common.logistics;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Where Borzo's Business API is. Each restaurant connects its own account; the platform holds no Borzo account. */
@ConfigurationProperties("platform.borzo")
public record BorzoProperties(String testBase, String liveBase) {
    public BorzoProperties {
        testBase = testBase == null || testBase.isBlank() ? "https://robotapitest-in.borzodelivery.com/api/business/1.8" : testBase;
        liveBase = liveBase == null || liveBase.isBlank() ? "https://robot-in.borzodelivery.com/api/business/1.8" : liveBase;
    }

    public String base(String mode) {
        return "live".equals(mode) ? liveBase : testBase;
    }
}
