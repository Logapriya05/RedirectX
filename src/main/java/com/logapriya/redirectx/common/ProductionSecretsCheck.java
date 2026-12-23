package com.logapriya.redirectx.common;

import java.util.ArrayList;
import java.util.List;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * In production a missing secret is a deployment mistake, not something to paper over: with an
 * ephemeral JWT key every restart logs everyone out, and with an ephemeral visitor-hash key the
 * unique-visitor counts silently change meaning. Outside {@code prod} the app still starts with
 * random keys and a warning, so local setup stays one command.
 */
@Component
@Profile("prod")
public class ProductionSecretsCheck {

    public ProductionSecretsCheck(AppProperties props) {
        List<String> missing = missingSecrets(props);
        if (!missing.isEmpty()) {
            throw new IllegalStateException("Refusing to start in prod: " + String.join(", ", missing) + " not set");
        }
    }

    static List<String> missingSecrets(AppProperties props) {
        List<String> missing = new ArrayList<>();
        if (blank(props.security().jwtSecret())) missing.add("JWT_SECRET");
        if (blank(props.analytics().visitorHashSecret())) missing.add("VISITOR_HASH_SECRET");
        return missing;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
