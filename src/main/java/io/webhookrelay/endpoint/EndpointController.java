package io.webhookrelay.endpoint;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/endpoints")
class EndpointController {

    record CreateEndpoint(
            @NotBlank @Size(max = 2000) String url,
            @NotEmpty @Size(max = 50) List<@Pattern(regexp = "\\*|[A-Za-z0-9._-]{1,100}", message = "must be * or letters, digits, . _ -") String> eventTypes) {
    }

    private final EndpointService service;

    EndpointController(EndpointService service) {
        this.service = service;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    EndpointService.Created create(@Valid @RequestBody CreateEndpoint request) {
        return service.create(request.url(), request.eventTypes());
    }

    @GetMapping
    List<EndpointService.View> list() {
        return service.list();
    }
}
