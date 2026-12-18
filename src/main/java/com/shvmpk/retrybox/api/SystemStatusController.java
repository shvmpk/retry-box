package com.shvmpk.retrybox.api;

import com.shvmpk.retrybox.observability.SystemStatusService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/system")
@Tag(name = "System", description = "Infrastructure and worker runtime status")
public class SystemStatusController {

    private final SystemStatusService systemStatusService;

    public SystemStatusController(SystemStatusService systemStatusService) {
        this.systemStatusService = systemStatusService;
    }

    @GetMapping("/status")
    @Operation(
            summary = "Get system dependency and worker status",
            description =
                    "Probes database, outbox backlog, broker queues/consumers, and local worker runtime independently without failing the endpoint when a dependency is down.")
    public SystemStatusResponse status() {
        return SystemStatusResponse.from(systemStatusService.currentStatus());
    }
}
