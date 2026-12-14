package com.simpleeconomy.config;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import java.io.IOException;
import java.io.StringReader;
import java.math.BigDecimal;

// Gson's JsonParser is lenient and keeps the last duplicate key, so the tree is built by hand.
final class StrictJson {

    private StrictJson() {
    }

    static JsonObject parseObject(String json) throws ConfigException {
        try (JsonReader reader = new JsonReader(new StringReader(json))) {
            JsonElement root = read(reader);
            if (reader.peek() != JsonToken.END_DOCUMENT) {
                throw new ConfigException("invalid JSON: unexpected content after the root value");
            }
            if (!root.isJsonObject()) {
                throw new ConfigException("invalid JSON: the root must be an object");
            }
            return root.getAsJsonObject();
        } catch (IOException | IllegalStateException | NumberFormatException e) {
            throw new ConfigException("invalid JSON: " + e.getMessage(), e);
        }
    }

    private static JsonElement read(JsonReader reader) throws IOException, ConfigException {
        switch (reader.peek()) {
            case BEGIN_OBJECT -> {
                JsonObject object = new JsonObject();
                reader.beginObject();
                while (reader.hasNext()) {
                    String name = reader.nextName();
                    if (object.has(name)) {
                        throw new ConfigException("invalid JSON: duplicate key at " + reader.getPath());
                    }
                    object.add(name, read(reader));
                }
                reader.endObject();
                return object;
            }
            case BEGIN_ARRAY -> {
                JsonArray array = new JsonArray();
                reader.beginArray();
                while (reader.hasNext()) {
                    array.add(read(reader));
                }
                reader.endArray();
                return array;
            }
            case STRING -> {
                return new JsonPrimitive(reader.nextString());
            }
            case NUMBER -> {
                return new JsonPrimitive(new BigDecimal(reader.nextString()));
            }
            case BOOLEAN -> {
                return new JsonPrimitive(reader.nextBoolean());
            }
            case NULL -> {
                reader.nextNull();
                return JsonNull.INSTANCE;
            }
            default -> throw new ConfigException("invalid JSON: unexpected token at " + reader.getPath());
        }
    }
}
