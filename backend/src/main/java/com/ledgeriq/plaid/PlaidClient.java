package com.ledgeriq.plaid;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Thin client for Plaid's JSON API. Every call is a POST with client_id and secret in the body. */
@Component
public class PlaidClient {

    private final HttpClient http;
    private final ObjectMapper json;
    private final String clientId;
    private final String secret;
    private final String baseUrl;

    public PlaidClient(HttpClient http, ObjectMapper json,
                       @Value("${plaid.client-id}") String clientId,
                       @Value("${plaid.secret}") String secret,
                       @Value("${plaid.env}") String env) {
        this.http = http;
        this.json = json;
        this.clientId = clientId;
        this.secret = secret;
        this.baseUrl = "production".equalsIgnoreCase(env) ? "https://production.plaid.com" : "https://sandbox.plaid.com";
    }

    public boolean configured() {
        return clientId != null && !clientId.isBlank() && secret != null && !secret.isBlank();
    }

    public JsonNode post(String path, Map<String, Object> body) {
        if (!configured()) {
            throw new PlaidException("NOT_CONFIGURED", "Plaid keys are not set on the server (PLAID_CLIENT_ID / PLAID_SECRET).");
        }
        Map<String, Object> payload = new HashMap<>(body);
        payload.put("client_id", clientId);
        payload.put("secret", secret);
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + path))
                    .timeout(Duration.ofSeconds(60))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload)))
                    .build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
            JsonNode node = json.readTree(res.body());
            if (res.statusCode() >= 400) {
                throw new PlaidException(node.path("error_code").asText("PLAID_ERROR"),
                        node.path("display_message").isTextual()
                                ? node.path("display_message").asText()
                                : node.path("error_message").asText("Plaid request failed"));
            }
            return node;
        } catch (IOException e) {
            throw new PlaidException("NETWORK", "Couldn't reach Plaid: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new PlaidException("INTERRUPTED", "Plaid request was interrupted");
        }
    }

    public static class PlaidException extends RuntimeException {
        private final String code;

        public PlaidException(String code, String message) {
            super(message);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }
}
