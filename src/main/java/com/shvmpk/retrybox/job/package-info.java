/**
 * Job core boundary: the repository port and query types shared by the application and adapters.
 *
 * <p>The domain model lives in {@code job.domain} and use cases in {@code job.application}. Adapter
 * modules depend on this package; this package must not depend on adapters.
 */
package com.shvmpk.retrybox.job;
