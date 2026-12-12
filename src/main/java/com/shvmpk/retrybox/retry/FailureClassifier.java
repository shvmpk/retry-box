package com.shvmpk.retrybox.retry;

import org.springframework.stereotype.Component;

/**
 * Classifies failures into retryable and non-retryable categories.
 *
 * <p>By default a failure is treated as transient, which is the safe choice for infrastructure
 * failures. Handlers can override the classification explicitly with {@link PermanentJobException}
 * or {@link RetryableJobException}. Invalid payloads and missing handlers are always permanent.
 */
@Component
public class FailureClassifier {

    public FailureType classify(Throwable throwable) {
        if (throwable instanceof PermanentJobException || throwable instanceof IllegalArgumentException) {
            return FailureType.PERMANENT;
        }
        if (throwable instanceof RetryableJobException) {
            return FailureType.TRANSIENT;
        }
        return FailureType.TRANSIENT;
    }
}
