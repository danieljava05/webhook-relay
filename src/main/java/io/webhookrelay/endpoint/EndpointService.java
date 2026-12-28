package io.webhookrelay.endpoint;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
public class EndpointService {

    public record Created(UUID id, String url, List<String> eventTypes, String secret) {
    }

    public record View(UUID id, String url, List<String> eventTypes, boolean active) {
    }

    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcClient jdbc;
    private final TargetValidator validator;

    EndpointService(JdbcClient jdbc, TargetValidator validator) {
        this.jdbc = jdbc;
        this.validator = validator;
    }

    /** The secret is returned here once and is the only time the API shows it. */
    public Created create(String url, List<String> eventTypes) {
        validator.validate(url);
        UUID id = UUID.randomUUID();
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String secret = "whsec_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        jdbc.sql("INSERT INTO endpoints (id, url, secret, event_types) VALUES (:id, :url, :secret, :types)")
                .param("id", id).param("url", url).param("secret", secret)
                .param("types", String.join(",", eventTypes)).update();
        return new Created(id, url, eventTypes, secret);
    }

    public List<View> list() {
        return jdbc.sql("SELECT id, url, event_types, active FROM endpoints ORDER BY created_at")
                .query((rs, n) -> new View(rs.getObject("id", UUID.class), rs.getString("url"),
                        List.of(rs.getString("event_types").split(",")), rs.getBoolean("active")))
                .list();
    }
}
