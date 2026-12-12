package com.shvmpk.retrybox.config;

import java.net.InetAddress;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class WorkerIdentity {

    private final String workerId;

    public WorkerIdentity() {
        this.workerId = resolveWorkerId();
    }

    public String workerId() {
        return workerId;
    }

    private static String resolveWorkerId() {
        String host;
        try {
            host = InetAddress.getLocalHost().getHostName();
        } catch (Exception exception) {
            host = "unknown-host";
        }
        long pid = ProcessHandle.current().pid();
        return host + ":" + pid + ":" + UUID.randomUUID().toString().substring(0, 8);
    }
}
