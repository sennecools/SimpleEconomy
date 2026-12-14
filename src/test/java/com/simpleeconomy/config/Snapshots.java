package com.simpleeconomy.config;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

final class Snapshots {

    private Snapshots() {
    }

    static JsonObject defaults() {
        return JsonParser.parseString(ConfigCodec.write(EconomyConfig.defaults())).getAsJsonObject();
    }

    // Sets a dotted path to a JSON literal, or removes it when the literal is null.
    static String with(String path, String literal) {
        JsonObject root = defaults();
        String[] parts = path.split("\\.");
        JsonObject node = root;
        for (int i = 0; i < parts.length - 1; i++) {
            node = node.getAsJsonObject(parts[i]);
        }
        String leaf = parts[parts.length - 1];
        if (literal == null) {
            node.remove(leaf);
        } else {
            JsonElement value = JsonParser.parseString(literal);
            node.add(leaf, value);
        }
        return root.toString();
    }
}
