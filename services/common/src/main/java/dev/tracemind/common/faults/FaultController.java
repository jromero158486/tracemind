package dev.tracemind.common.faults;

import jakarta.validation.constraints.Pattern;
import java.time.Duration;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Service-internal switch for failure scenarios; only reachable inside the Compose network (driven by the gateway). */
@RestController
@RequestMapping("/internal/faults")
public class FaultController {

    public static final String SCENARIO_PATTERN = "^[a-z][a-z-]{1,31}$";

    public record ActivationRequest(Long durationSeconds) {
    }

    public record FaultsView(boolean enabled, List<FaultRegistry.ScenarioState> scenarios,
            List<FaultRegistry.Activation> history) {
    }

    private final FaultRegistry registry;

    public FaultController(FaultRegistry registry) {
        this.registry = registry;
    }

    @GetMapping
    FaultsView list() {
        return new FaultsView(registry.enabled(), registry.states(), registry.history());
    }

    @PutMapping("/{scenario}")
    FaultRegistry.ScenarioState activate(@PathVariable @Pattern(regexp = SCENARIO_PATTERN) String scenario,
            @RequestBody ActivationRequest request) {
        if (request == null || request.durationSeconds() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "durationSeconds is required");
        }
        return guarded(() -> registry.activate(scenario, Duration.ofSeconds(request.durationSeconds())));
    }

    @DeleteMapping("/{scenario}")
    ResponseEntity<Void> deactivate(@PathVariable @Pattern(regexp = SCENARIO_PATTERN) String scenario) {
        guarded(() -> registry.deactivate(scenario));
        return ResponseEntity.noContent().build();
    }

    private static <T> T guarded(java.util.function.Supplier<T> action) {
        try {
            return action.get();
        } catch (FaultRegistry.FaultInjectionDisabledException e) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, e.getMessage());
        } catch (FaultRegistry.UnknownScenarioException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown scenario");
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }
}
