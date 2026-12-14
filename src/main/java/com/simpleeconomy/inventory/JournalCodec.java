package com.simpleeconomy.inventory;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

final class JournalCodec {
    record Line(Optional<UUID> inboxId, ItemLine line) {}

    private JournalCodec() {}

    static String writePayload(List<Line> lines) {
        JsonArray array = new JsonArray();
        for (Line l : lines) {
            JsonObject o = new JsonObject();
            o.add("inboxId", l.inboxId().<JsonElement>map(id -> new JsonPrimitive(id.toString())).orElse(JsonNull.INSTANCE));
            o.addProperty("itemId", l.line().item().itemId());
            o.addProperty("snbt", l.line().item().snbt());
            o.addProperty("dataVersion", l.line().item().dataVersion());
            o.addProperty("quantity", l.line().quantity());
            array.add(o);
        }
        return array.toString();
    }

    static List<Line> readPayload(String json) {
        List<Line> lines = new ArrayList<>();
        for (JsonElement e : JsonParser.parseString(json).getAsJsonArray()) {
            JsonObject o = e.getAsJsonObject();
            JsonElement inbox = o.get("inboxId");
            Optional<UUID> inboxId = inbox == null || inbox.isJsonNull() ? Optional.empty() : Optional.of(UUID.fromString(inbox.getAsString()));
            ItemKey key = new ItemKey(o.get("itemId").getAsString(), o.get("snbt").getAsString(), o.get("dataVersion").getAsInt());
            lines.add(new Line(inboxId, new ItemLine(key, o.get("quantity").getAsLong())));
        }
        return List.copyOf(lines);
    }

    static String writeApplied(List<Long> applied) {
        JsonArray array = new JsonArray();
        applied.forEach(array::add);
        return array.toString();
    }
}
