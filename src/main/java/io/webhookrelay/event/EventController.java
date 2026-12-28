package io.webhookrelay.event;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/events")
class EventController {

    record PublishRequest(
            @NotNull @Pattern(regexp = "[A-Za-z0-9._-]{1,100}", message = "letters, digits, . _ - only") String type,
            @NotNull JsonNode data) {
    }

    private final EventService service;

    EventController(EventService service) {
        this.service = service;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    EventService.PublishResult publish(
            @Valid @RequestBody PublishRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        if (idempotencyKey != null && (idempotencyKey.isBlank() || idempotencyKey.length() > 200)) {
            throw new IllegalArgumentException("Idempotency-Key must be 1 to 200 characters.");
        }
        return service.publish(request.type(), request.data(), idempotencyKey);
    }

    @GetMapping("/{id}/deliveries")
    List<EventService.DeliveryView> deliveries(@PathVariable UUID id) {
        return service.deliveries(id);
    }
}
