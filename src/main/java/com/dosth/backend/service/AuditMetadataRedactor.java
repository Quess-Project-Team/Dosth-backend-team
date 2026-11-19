package com.dosth.backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

@Service
public class AuditMetadataRedactor {

    private static final Pattern SENSITIVE_KEY_PATTERN = Pattern.compile(
            "(?i).*(password|passwd|secret|token|hash|otp|totp|recovery|authorization|api[_-]?key|private|card|cvv).*"
    );

    private static final Pattern EMAIL_PATTERN = Pattern.compile(
            "^[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}$"
    );

    private static final Pattern PHONE_PATTERN = Pattern.compile(
            "^\\+?[0-9]{7,15}$"
    );

    private static final int MAX_STRING_LENGTH = 500;
    private static final int MAX_METADATA_BYTES = 8192; // 8 KB

    private final ObjectMapper objectMapper;

    public AuditMetadataRedactor(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public JsonNode redact(JsonNode root) {
        if (root == null || root.isNull() || root.isMissingNode()) {
            return null;
        }

        JsonNode processed = redactNode(root.deepCopy());

        // Check overall byte size
        try {
            byte[] bytes = objectMapper.writeValueAsBytes(processed);
            if (bytes.length > MAX_METADATA_BYTES) {
                ObjectNode truncatedNode = objectMapper.createObjectNode();
                truncatedNode.put("truncated", true);
                String rawSample = new String(bytes, 0, Math.min(bytes.length, 1024), StandardCharsets.UTF_8);
                truncatedNode.put("preview", rawSample);
                return truncatedNode;
            }
        } catch (Exception ignored) {
        }

        return processed;
    }

    public JsonNode redactJsonString(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return null;
        }
        try {
            JsonNode tree = objectMapper.readTree(rawJson);
            return redact(tree);
        } catch (Exception e) {
            // Non-JSON metadata returned as an escaped string under "raw" with same rules
            ObjectNode rawNode = objectMapper.createObjectNode();
            String masked = maskRawString(rawJson);
            if (masked.length() > MAX_STRING_LENGTH) {
                masked = masked.substring(0, MAX_STRING_LENGTH);
            }
            rawNode.put("raw", masked);
            return rawNode;
        }
    }

    private JsonNode redactNode(JsonNode node) {
        if (node == null || node.isNull()) {
            return node;
        }
        if (node.isObject()) {
            ObjectNode objectNode = (ObjectNode) node;
            List<String> fieldNames = new ArrayList<>();
            objectNode.fieldNames().forEachRemaining(fieldNames::add);

            for (String fieldName : fieldNames) {
                if (isSensitiveKey(fieldName)) {
                    objectNode.put(fieldName, "***");
                } else {
                    JsonNode child = objectNode.get(fieldName);
                    objectNode.set(fieldName, redactNode(child));
                }
            }
            return objectNode;
        } else if (node.isArray()) {
            ArrayNode arrayNode = (ArrayNode) node;
            for (int i = 0; i < arrayNode.size(); i++) {
                arrayNode.set(i, redactNode(arrayNode.get(i)));
            }
            return arrayNode;
        } else if (node.isTextual()) {
            String text = node.asText();
            if (text == null) {
                return node;
            }
            // Cap string length
            if (text.length() > MAX_STRING_LENGTH) {
                text = text.substring(0, MAX_STRING_LENGTH);
            }
            text = maskValue(text);
            return new TextNode(text);
        }
        return node;
    }

    public boolean isSensitiveKey(String key) {
        return key != null && SENSITIVE_KEY_PATTERN.matcher(key).matches();
    }

    public String maskValue(String value) {
        if (value == null || value.length() < 4) {
            return value;
        }
        if (EMAIL_PATTERN.matcher(value).matches()) {
            return maskEmail(value);
        }
        if (PHONE_PATTERN.matcher(value).matches()) {
            return maskPhone(value);
        }
        return value;
    }

    public String maskPhone(String phone) {
        if (phone == null || phone.length() < 4) {
            return phone;
        }
        // If phone is formatted e.g. +91XXXXXXXXXX or 10 digits
        int len = phone.length();
        if (phone.startsWith("+91") && len >= 10) {
            return "+91******" + phone.substring(len - 4);
        }
        return phone.substring(0, 2) + "******" + phone.substring(len - 2);
    }

    public String maskEmail(String email) {
        if (email == null || !email.contains("@")) {
            return email;
        }
        int atIndex = email.indexOf('@');
        String local = email.substring(0, atIndex);
        String domain = email.substring(atIndex);
        if (local.length() <= 2) {
            return local + "***" + domain;
        }
        return local.substring(0, 2) + "***" + local.substring(local.length() - 2) + domain;
    }

    private String maskRawString(String raw) {
        // Simple search for phone or email in raw string and mask
        String result = raw;
        for (String word : raw.split("\\s+")) {
            if (EMAIL_PATTERN.matcher(word).matches()) {
                result = result.replace(word, maskEmail(word));
            } else if (PHONE_PATTERN.matcher(word).matches()) {
                result = result.replace(word, maskPhone(word));
            }
        }
        return result;
    }
}
