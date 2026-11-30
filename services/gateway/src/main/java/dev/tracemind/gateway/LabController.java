package dev.tracemind.gateway;

import dev.tracemind.common.faults.FaultController;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Debugging-lab control plane: switches failure scenarios on/off in the service that owns them. Answers 404 unless
 * the lab runs with {@code TRACEMIND_FAULTS_ENABLED=true}; activations are bounded and expire on their own.
 */
@RestController
@RequestMapping("/api/lab/scenarios")
class LabController {

    static final Map<String, String> OWNERS = ownerMap();

    record ActivationRequest(@NotNull @Min(5) @Max(600) Long durationSeconds) {
    }

    private final DownstreamClients downstream;
    private final boolean enabled;

    LabController(DownstreamClients downstream, @Value("${tracemind.faults.enabled:false}") boolean enabled) {
        this.downstream = downstream;
        this.enabled = enabled;
    }

    private static Map<String, String> ownerMap() {
        Map<String, String> owners = new LinkedHashMap<>();
        owners.put("slow-query", "catalog");
        owners.put("n-plus-one", "catalog");
        owners.put("timeout", "catalog");
        owners.put("pool-exhaustion", "catalog");
        owners.put("exception", "checkout");
        return owners;
    }

    @GetMapping
    Map<String, Object> list() {
        requireEnabled();
        List<Map<String, Object>> scenarios = new ArrayList<>();
        List<Map<String, Object>> history = new ArrayList<>();
        for (String service : List.copyOf(new java.util.LinkedHashSet<>(OWNERS.values()))) {
            Map<String, Object> view = downstream.faults(service);
            scenarios.addAll(withService(view.get("scenarios"), service));
            history.addAll(withService(view.get("history"), service));
        }
        history.sort((a, b) -> String.valueOf(b.get("startedAt")).compareTo(String.valueOf(a.get("startedAt"))));
        return Map.of("enabled", true, "scenarios", scenarios, "history", history);
    }

    @PostMapping("/{scenario}")
    Map<String, Object> activate(@PathVariable @Pattern(regexp = FaultController.SCENARIO_PATTERN) String scenario,
            @Valid @RequestBody ActivationRequest request) {
        String owner = owner(scenario);
        Map<String, Object> state = new LinkedHashMap<>(
                downstream.activateFault(owner, scenario, request.durationSeconds()));
        state.put("service", owner);
        return state;
    }

    @DeleteMapping("/{scenario}")
    ResponseEntity<Void> deactivate(@PathVariable @Pattern(regexp = FaultController.SCENARIO_PATTERN) String scenario) {
        downstream.deactivateFault(owner(scenario), scenario);
        return ResponseEntity.noContent().build();
    }

    /** Switches every scenario off (used between demo runs). */
    @DeleteMapping
    ResponseEntity<Void> reset() {
        requireEnabled();
        OWNERS.forEach((scenario, owner) -> downstream.deactivateFault(owner, scenario));
        return ResponseEntity.noContent().build();
    }

    private String owner(String scenario) {
        requireEnabled();
        String owner = OWNERS.get(scenario);
        if (owner == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown scenario");
        }
        return owner;
    }

    private void requireEnabled() {
        if (!enabled) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Debugging lab is disabled");
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> withService(Object items, String service) {
        List<Map<String, Object>> result = new ArrayList<>();
        if (items instanceof List<?> list) {
            for (Object item : list) {
                Map<String, Object> copy = new LinkedHashMap<>((Map<String, Object>) item);
                copy.put("service", service);
                result.add(copy);
            }
        }
        return result;
    }
}
