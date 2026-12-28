package com.astral.qt.service;

import com.astral.qt.common.QtException;
import com.astral.qt.mapper.QtPluginRoutesMapper;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/** API 2 的可移植偏好。只接受宿主公开枚举，连自定义标识、请求模板、账号开关也不能落库。 */
@Service
@RequiredArgsConstructor
public class QtPluginRoutesService {
    private static final int MAX_BYTES = 64 * 1024;
    private static final Map<String, Set<String>> LINES = Map.of(
            "wyy", Set.of("official:wyy", "wyy-nianxin", "wyy-bileizhen"),
            "qq",
                    Set.of(
                            "official:qq",
                            "qq-vkeys-flac",
                            "qq-vkeys-hires",
                            "qq-tang",
                            "qq-vkeys-128",
                            "qq-xunhuisi",
                            "qq-vkeys-320"),
            "kw", Set.of("official:kw", "kw-core", "kw-mobile"),
            "kg", Set.of("official:kg", "kg-xinghai", "kg-core"),
            "bili", Set.of("official:bili", "bili-core"),
            "migu", Set.of("migu-core"),
            "bd", Set.of("bd-core"),
            "qs", Set.of("qs-molan", "qs-core"));
    private static final Set<String> QUALITY = Set.of(
            "128",
            "320",
            "flac",
            "flac24bit",
            "standard",
            "higher",
            "exhigh",
            "lossless",
            "hires",
            "jyeffect",
            "jymaster",
            "Q000",
            "AI00");
    private static final Set<String> DATA =
            Set.of("search", "artist", "album", "charts", "hotWords", "latest", "playlists", "lyric", "cover");
    private static final Set<String> PURPOSE = Set.of("play", "download", "preload");
    private static final Set<String> STRATEGIES = Set.of("original", "quality", "strict", "custom");

    private final QtPluginRoutesMapper repository;
    private final ObjectMapper json;

    public record Settings(int schema, long revision, JsonNode routes) {}

    public Settings read(long userId) {
        var snapshot = repository.read(userId);
        if (snapshot == null) return new Settings(1, 0, json.createObjectNode());
        JsonNode routes = json.readTree(snapshot.routes());
        validate(routes);
        return new Settings(1, snapshot.revision(), routes);
    }

    @Transactional(rollbackFor = Exception.class)
    public Settings write(long userId, JsonNode request) {
        require(request.isObject()
                && request.size() == 3
                && request.path("schema").isIntegralNumber()
                && request.path("schema").canConvertToInt()
                && request.path("schema").asInt() == 1);
        JsonNode stamp = request.path("revision");
        require(stamp.isIntegralNumber()
                && stamp.canConvertToLong()
                && stamp.asLong() >= 0
                && stamp.asLong() < 9_007_199_254_740_991L);
        JsonNode changes = request.path("routes");
        validate(changes);
        require(!changes.isEmpty());

        // The same row is updated by account deactivation. A pending write cannot resurrect deleted settings.
        if (repository.lockActiveUser(userId) == null) throw new QtException(401, "请重新登录");
        var previous = read(userId);
        if (stamp.asLong() != previous.revision()) throw conflict();
        ObjectNode routes = (ObjectNode) previous.routes();
        changes.properties().forEach(item -> routes.set(item.getKey(), item.getValue()));
        String text = json.writeValueAsString(routes);
        require(text.length() <= MAX_BYTES);
        int changed = previous.revision() == 0
                ? repository.create(userId, text)
                : repository.replace(userId, previous.revision(), text);
        if (changed != 1) throw conflict();
        return new Settings(1, previous.revision() + 1, routes);
    }

    private static QtException conflict() {
        return new QtException(409, "其他设备已经修改了插件设置，请重新读取并确认");
    }

    private void validate(JsonNode routes) {
        require(routes.isObject()
                && routes.size() <= LINES.size()
                && json.writeValueAsBytes(routes).length <= MAX_BYTES);
        for (var entry : routes.properties()) {
            String platform = entry.getKey();
            var rule = entry.getValue();
            require(LINES.containsKey(platform) && rule.isObject());
            for (var field : rule.properties()) {
                String key = field.getKey();
                JsonNode value = field.getValue();
                switch (key) {
                    case "order", "disabled", "noBorrow", "noDownload" -> ids(value, LINES.get(platform));
                    case "disabledData" -> ids(value, DATA);
                    case "strategy" -> require(value.isString() && STRATEGIES.contains(value.asString()));
                    case "hideAggregate", "allowMatch" -> require(value.isBoolean());
                    case "fallback", "customOrder" -> references(platform, value, key.equals("fallback"));
                    case "byPurpose", "byQuality", "dataOrder" -> orders(platform, key, value);
                    default -> throw new QtException("仅允许同步官方插件的公开偏好");
                }
            }
        }
    }

    private static void orders(String platform, String key, JsonNode map) {
        require(map.isObject());
        for (var group : map.properties()) {
            String name = group.getKey();
            switch (key) {
                case "byQuality" -> require(QUALITY.contains(name));
                case "byPurpose" -> {
                    String[] parts = name.split(":", -1);
                    require(PURPOSE.contains(parts[0])
                            && (parts.length == 1 || (parts.length == 2 && QUALITY.contains(parts[1]))));
                }
                case "dataOrder" -> require(name.equals("lyric") || name.equals("cover"));
                default -> throw new QtException("未知的优先级类型");
            }
            ids(group.getValue(), key.equals("dataOrder") ? LINES.keySet() : LINES.get(platform));
        }
    }

    private static void ids(JsonNode array, Set<String> allowed) {
        require(array.isArray() && array.size() <= allowed.size());
        Set<String> seen = new HashSet<>();
        for (JsonNode id : array) {
            require(id.isString() && allowed.contains(id.asString()) && seen.add(id.asString()));
        }
    }

    private static void references(String platform, JsonNode rows, boolean fallback) {
        require(rows.isArray() && rows.size() <= 128);
        for (JsonNode row : rows) {
            require(row.isObject()
                    && row.path("platform").isString()
                    && row.path("lineId").isString());
            String target = row.path("platform").asString();
            require(LINES.containsKey(target)
                    && LINES.get(target).contains(row.path("lineId").asString()));
            require(!fallback || !target.equals(platform));
            require(target.equals(platform) || (!target.equals("bili") && !platform.equals("bili")));
            if (row.has("quality")) {
                require(!fallback
                        && row.size() == 3
                        && row.path("quality").isString()
                        && QUALITY.contains(row.path("quality").asString()));
            } else {
                require(row.size() == 2);
            }
        }
    }

    private static void require(boolean valid) {
        if (!valid) throw new QtException("插件线路或数据偏好不符合公开协议");
    }
}
