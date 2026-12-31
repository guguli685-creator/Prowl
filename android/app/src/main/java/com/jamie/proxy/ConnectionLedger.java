package com.jamie.proxy;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 连接账本（吸收 FlClash connection_book 结构）：内核进程
 * 推 snapshot 后增量（upsert/remove），主进程账本一处
 * 维护，活动页/诊断/流量共读，不轮询内核。
 * 背压：桥侧合并待推只留最新，seq 跳号触发 resync 全量。
 */
final class ConnectionLedger {
    private ConnectionLedger() {}

    /** id -> 连接记录（纯字段 Map，与快照 connections 同形）。 */
    private static final Map<String, Map<String, Object>> book =
            new LinkedHashMap<>();
    private static long seq = 0;

    static synchronized long seq() { return seq; }

    static synchronized void applySnapshot(long newSeq,
            JSONArray conns) {
        book.clear();
        if (conns != null) {
            for (int i = 0; i < conns.length(); i++) {
                JSONObject o = conns.optJSONObject(i);
                if (o == null) continue;
                Map<String, Object> rec = fromJson(o);
                String id = String.valueOf(rec.get("id"));
                if (!id.isEmpty()) book.put(id, rec);
            }
        }
        seq = newSeq;
    }

    /** 返回 false=seq 跳号，调用方请求 resync。 */
    static synchronized boolean applyDelta(long newSeq,
            JSONArray upserts, JSONArray removes) {
        if (newSeq != seq + 1 && seq != 0) return false;
        if (upserts != null) {
            for (int i = 0; i < upserts.length(); i++) {
                JSONObject o = upserts.optJSONObject(i);
                if (o == null) continue;
                Map<String, Object> rec = fromJson(o);
                String id = String.valueOf(rec.get("id"));
                if (!id.isEmpty()) book.put(id, rec);
            }
        }
        if (removes != null) {
            for (int i = 0; i < removes.length(); i++) {
                book.remove(removes.optString(i));
            }
        }
        seq = newSeq;
        return true;
    }

    static synchronized List<Map<String, Object>> records() {
        return new ArrayList<>(book.values());
    }

    static synchronized void clear() {
        book.clear();
        seq = 0;
    }

    static Map<String, Object> fromJson(JSONObject o) {
        Map<String, Object> m = new LinkedHashMap<>();
        java.util.Iterator<String> keys = o.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            m.put(k, codecSafe(o.opt(k)));
        }
        return m;
    }

    /** 递归转 StandardMessageCodec 安全类型。旧版浅转：
     *  Concord timing JSONObject 直达 Flutter codec，
     *  Unsupported value 反复崩主进程。嵌套对象/数组
     *  任意深度全转 Map/List，NULL 转 null，未知类型
     *  转 String，绝不把 JSONObject/JSONArray 交出去。 */
    static Object codecSafe(Object v) {
        if (v == null || v == JSONObject.NULL) return null;
        if (v instanceof JSONObject) {
            return fromJson((JSONObject) v);
        }
        if (v instanceof JSONArray) {
            JSONArray arr = (JSONArray) v;
            List<Object> list = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                list.add(codecSafe(arr.opt(i)));
            }
            return list;
        }
        if (v instanceof Map) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) {
                out.put(String.valueOf(e.getKey()),
                        codecSafe(e.getValue()));
            }
            return out;
        }
        if (v instanceof Iterable) {
            List<Object> list = new ArrayList<>();
            for (Object item : (Iterable<?>) v) {
                list.add(codecSafe(item));
            }
            return list;
        }
        if (v instanceof String || v instanceof Boolean
                || v instanceof Integer || v instanceof Long
                || v instanceof Double || v instanceof Float
                || v instanceof byte[]) {
            return v;
        }
        if (v instanceof Number) {
            return ((Number) v).doubleValue();
        }
        return String.valueOf(v);
    }

    static JSONObject toJson(Map<String, Object> m) {
        JSONObject o = new JSONObject();
        try {
            for (Map.Entry<String, Object> e : m.entrySet()) {
                Object v = e.getValue();
                o.put(e.getKey(), jsonSafe(v));
            }
        } catch (Exception ignored) { }
        return o;
    }

    private static Object jsonSafe(Object v) {
        if (v == null) return JSONObject.NULL;
        if (v instanceof Map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> m = (Map<String, Object>) v;
            return toJson(m);
        }
        if (v instanceof Iterable) {
            JSONArray arr = new JSONArray();
            for (Object item : (Iterable<?>) v) {
                arr.put(jsonSafe(item));
            }
            return arr;
        }
        return v;
    }
}
