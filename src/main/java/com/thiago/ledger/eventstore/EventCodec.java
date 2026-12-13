package com.thiago.ledger.eventstore;

import com.thiago.ledger.domain.AccountEvent;
import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Maps events to (type name, JSON). The names are stored forever, so renaming a record breaks history. */
@Component
public class EventCodec {

    private static final Map<String, Class<?>> TYPES = Arrays.stream(AccountEvent.class.getPermittedSubclasses())
            .collect(Collectors.toMap(Class::getSimpleName, Function.identity()));

    private final JsonMapper json;

    public EventCodec(JsonMapper json) {
        this.json = json;
    }

    public String type(AccountEvent event) {
        return event.getClass().getSimpleName();
    }

    public String encode(Object value) {
        return json.writeValueAsString(value);
    }

    public AccountEvent decode(String type, String payload) {
        Class<?> target = TYPES.get(type);
        if (target == null) {
            throw new IllegalStateException("unknown event type " + type);
        }
        return (AccountEvent) json.readValue(payload, target);
    }

    public <T> T read(String payload, Class<T> target) {
        return json.readValue(payload, target);
    }
}
