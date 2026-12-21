package com.platform.common.storage;

import com.platform.common.web.ApiException;
import com.platform.common.web.ErrorCode;
import java.net.URI;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.AnonymousCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;

/** Any S3-compatible store. On AWS the credentials come from the task's role; none are configured here. */
@Component
class S3ObjectStore implements ObjectStore {
    private static final Logger log = LoggerFactory.getLogger(S3ObjectStore.class);
    private final S3Client s3;
    private final String bucket;

    S3ObjectStore(@Value("${platform.storage.bucket}") String bucket, @Value("${platform.storage.region}") String region, @Value("${platform.storage.endpoint}") String endpoint) {
        this.bucket = bucket;
        S3ClientBuilder builder = S3Client.builder().region(Region.of(region))
                .httpClient(UrlConnectionHttpClient.builder().connectionTimeout(Duration.ofSeconds(3)).socketTimeout(Duration.ofSeconds(10)).build());
        if (!endpoint.isBlank()) { // the local stand-in needs no credentials and knows only path-style addresses
            builder.endpointOverride(URI.create(endpoint)).forcePathStyle(true).credentialsProvider(AnonymousCredentialsProvider.create())
                    .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED);
        }
        this.s3 = builder.build();
    }

    @Override
    public void put(String key, byte[] content, String contentType) {
        try {
            // Keys are never reused, so browsers may keep a picture for good.
            s3.putObject(r -> r.bucket(bucket).key(key).contentType(contentType).cacheControl("public, max-age=31536000, immutable"), RequestBody.fromBytes(content));
        } catch (SdkException e) {
            throw unavailable(e);
        }
    }

    @Override
    public byte[] get(String key) {
        try {
            return s3.getObjectAsBytes(r -> r.bucket(bucket).key(key)).asByteArray();
        } catch (SdkException e) {
            throw unavailable(e);
        }
    }

    private static ApiException unavailable(SdkException e) {
        log.error("Object storage did not answer", e);
        return new ApiException(ErrorCode.UNAVAILABLE, "Pictures cannot be used right now. Please try again in a minute.");
    }
}
