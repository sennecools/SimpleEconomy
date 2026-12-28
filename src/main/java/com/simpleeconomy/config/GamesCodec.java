package com.simpleeconomy.config;

import com.google.gson.JsonObject;
import com.simpleeconomy.core.Money;

final class GamesCodec {

    private GamesCodec() {
    }

    static GamesSettings read(ConfigCodec.Node node, Money money) {
        node.only("pigRace", "connectFour");
        return new GamesSettings(pigRace(node.object("pigRace"), money),
                connectFour(node.object("connectFour"), money));
    }

    static JsonObject write(GamesSettings games, Money money) {
        GamesSettings.PigRace race = games.pigRace();
        JsonObject raceJson = new JsonObject();
        raceJson.addProperty("enabled", race.enabled());
        raceJson.addProperty("minStake", money.formatPlain(race.minStake()));
        raceJson.addProperty("maxStake", money.formatPlain(race.maxStake()));
        raceJson.addProperty("houseFeeBps", race.houseFeeBps());
        raceJson.addProperty("joinSeconds", race.joinSeconds());
        raceJson.addProperty("raceSeconds", race.raceSeconds());
        raceJson.addProperty("announceEverySeconds", race.announceEverySeconds());

        GamesSettings.ConnectFour four = games.connectFour();
        JsonObject fourJson = new JsonObject();
        fourJson.addProperty("enabled", four.enabled());
        fourJson.addProperty("minStake", money.formatPlain(four.minStake()));
        fourJson.addProperty("maxStake", money.formatPlain(four.maxStake()));
        fourJson.addProperty("houseFeeBps", four.houseFeeBps());
        fourJson.addProperty("turnSeconds", four.turnSeconds());
        fourJson.addProperty("warnSeconds", four.warnSeconds());
        fourJson.addProperty("disconnectGraceSeconds", four.disconnectGraceSeconds());
        fourJson.addProperty("requestSeconds", four.requestSeconds());
        fourJson.addProperty("cooldownSeconds", four.cooldownSeconds());

        JsonObject json = new JsonObject();
        json.add("pigRace", raceJson);
        json.add("connectFour", fourJson);
        return json;
    }

    private static GamesSettings.PigRace pigRace(ConfigCodec.Node node, Money money) {
        node.only("enabled", "minStake", "maxStake", "houseFeeBps", "joinSeconds", "raceSeconds",
                "announceEverySeconds");
        return new GamesSettings.PigRace(node.bool("enabled"), node.money("minStake", money),
                node.money("maxStake", money), node.integer("houseFeeBps"), node.integer("joinSeconds"),
                node.integer("raceSeconds"), node.integer("announceEverySeconds"));
    }

    private static GamesSettings.ConnectFour connectFour(ConfigCodec.Node node, Money money) {
        node.only("enabled", "minStake", "maxStake", "houseFeeBps", "turnSeconds", "warnSeconds",
                "disconnectGraceSeconds", "requestSeconds", "cooldownSeconds");
        return new GamesSettings.ConnectFour(node.bool("enabled"), node.money("minStake", money),
                node.money("maxStake", money), node.integer("houseFeeBps"), node.integer("turnSeconds"),
                node.integer("warnSeconds"), node.integer("disconnectGraceSeconds"),
                node.integer("requestSeconds"), node.integer("cooldownSeconds"));
    }
}
