package cn.myscore.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Optional personal cloud result push backed by the user's Cloudflare Worker + D1 endpoint.
 * Never embeds any endpoint URL or secret in the APK; credentials live in MODE_PRIVATE storage.
 */
final class CloudPushSync {
    static final String STORE = "cloud-push-sync";
    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_ENDPOINT = "endpoint";
    private static final String KEY_TOKEN = "token";
    private static final String KEY_VERSION = "version";
    private static final String KEY_PENDING = "pending";
    private static final String KEY_SYNCED = "synced";
    private static final String KEY_LAST_SYNC_AT = "last_sync_at";
    private static final String KEY_LAST_ERROR = "last_error";

    private static final Object LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "myscore-cloud-push");
        t.setDaemon(true);
        return t;
    });

    interface Store {
        boolean getBoolean(String key, boolean fallback);
        long getLong(String key, long fallback);
        String getString(String key, String fallback);
        void put(String key, Object value);
        void remove(String... keys);
    }

    interface Transport {
        String postJson(String url, String body, String token) throws Exception;
        String getJson(String url, String token) throws Exception;
    }

    record VerifyResult(boolean ok, int syncedCount, int pendingCount, String message) {}

    private static final class PrefsStore implements Store {
        private final SharedPreferences prefs;

        PrefsStore(Context context) {
            this.prefs = context.getApplicationContext().getSharedPreferences(STORE, Context.MODE_PRIVATE);
        }

        @Override public boolean getBoolean(String key, boolean fallback) { return prefs.getBoolean(key, fallback); }
        @Override public long getLong(String key, long fallback) { return prefs.getLong(key, fallback); }
        @Override public String getString(String key, String fallback) { return prefs.getString(key, fallback); }

        @Override public void put(String key, Object value) {
            SharedPreferences.Editor ed = prefs.edit();
            if (value instanceof Boolean b) ed.putBoolean(key, b);
            else if (value instanceof Long l) ed.putLong(key, l);
            else if (value instanceof Integer i) ed.putLong(key, i.longValue());
            else if (value instanceof String s) ed.putString(key, s);
            ed.apply();
        }

        @Override public void remove(String... keys) {
            SharedPreferences.Editor ed = prefs.edit();
            for (String k : keys) ed.remove(k);
            ed.apply();
        }
    }

    private static final Transport HTTP_TRANSPORT = new Transport() {
        @Override public String postJson(String url, String body, String token) throws Exception {
            Map<String, String> headers = new HashMap<>();
            headers.put("Authorization", "Bearer " + token);
            headers.put("Content-Type", "application/json; charset=utf-8");
            return Http.post(url, body, headers);
        }

        @Override public String getJson(String url, String token) throws Exception {
            Map<String, String> headers = new HashMap<>();
            headers.put("Authorization", "Bearer " + token);
            return Http.getRaw(url, headers, true);
        }
    };

    private CloudPushSync() {}

    static Store prefsStore(Context context) {
        return new PrefsStore(context);
    }

    static String normalizeEndpoint(String raw) {
        if (raw == null) return "";
        String value = raw.trim();
        while (value.endsWith("/")) value = value.substring(0, value.length() - 1);
        if (value.isEmpty() || !value.toLowerCase(Locale.ROOT).startsWith("https://")) return "";
        try {
            URI uri = URI.create(value);
            if (!"https".equalsIgnoreCase(uri.getScheme())) return "";
            String host = uri.getHost();
            if (host == null || host.isBlank()) return "";
            return value;
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    static boolean supportsMatchId(String id) {
        return id != null && (id.startsWith("espn:") || id.startsWith("five:cs2:"));
    }

    static boolean isEnabled(Context context) {
        if (context == null) return false;
        return isEnabled(prefsStore(context));
    }

    static boolean isEnabled(Store store) {
        return store.getBoolean(KEY_ENABLED, false)
            && !normalizeEndpoint(store.getString(KEY_ENDPOINT, "")).isEmpty()
            && !store.getString(KEY_TOKEN, "").trim().isEmpty();
    }

    static String endpoint(Context context) {
        return context == null ? "" : prefsStore(context).getString(KEY_ENDPOINT, "");
    }

    static String token(Context context) {
        return context == null ? "" : prefsStore(context).getString(KEY_TOKEN, "");
    }

    static void configure(Context context, String rawEndpoint, String rawToken) {
        if (context == null) return;
        configure(prefsStore(context), rawEndpoint, rawToken);
    }

    static void configure(Store store, String rawEndpoint, String rawToken) {
        String cleanEndpoint = normalizeEndpoint(rawEndpoint);
        String cleanToken = rawToken == null ? "" : rawToken.trim();
        if (cleanEndpoint.isEmpty() || cleanToken.isEmpty()) {
            throw new IllegalArgumentException("Enter a valid https:// Worker URL and sync token");
        }
        synchronized (LOCK) {
            store.put(KEY_ENDPOINT, cleanEndpoint);
            store.put(KEY_TOKEN, cleanToken);
            store.put(KEY_ENABLED, true);
            store.remove(KEY_LAST_ERROR);
        }
    }

    static void disable(Context context, boolean clearCredentials) {
        if (context == null) return;
        disable(prefsStore(context), clearCredentials);
    }

    static void disable(Store store, boolean clearCredentials) {
        synchronized (LOCK) {
            store.put(KEY_ENABLED, false);
            store.remove(KEY_PENDING, KEY_SYNCED, KEY_LAST_ERROR);
            if (clearCredentials) {
                store.remove(KEY_ENDPOINT, KEY_TOKEN);
            }
        }
    }

    static void enqueueSubscribe(Context context, Match match) {
        if (context == null || match == null) return;
        Store store = prefsStore(context);
        if (!enqueueSubscribe(store, match)) return;
        flushAsync(context);
    }

    static boolean enqueueSubscribe(Store store, Match match) {
        if (match == null || !supportsMatchId(match.id)) return false;
        synchronized (LOCK) {
            if (!isEnabled(store)) return false;
            long version = nextVersion(store);
            JSONObject pending = readObject(store, KEY_PENDING);
            JSONObject entry = new JSONObject();
            try {
                entry.put("op", "upsert");
                entry.put("version", version);
                entry.put("match", compactMatch(match, version));
                pending.put(match.id, entry);
            } catch (Exception e) {
                return false;
            }
            store.put(KEY_PENDING, pending.toString());
            return true;
        }
    }

    static void enqueueCancel(Context context, String matchId) {
        if (context == null) return;
        Store store = prefsStore(context);
        if (!enqueueCancel(store, matchId)) return;
        flushAsync(context);
    }

    static boolean enqueueCancel(Store store, String matchId) {
        if (!supportsMatchId(matchId)) return false;
        synchronized (LOCK) {
            if (!isEnabled(store)) return false;
            long version = nextVersion(store);
            JSONObject pending = readObject(store, KEY_PENDING);
            JSONObject entry = new JSONObject();
            try {
                entry.put("op", "cancel");
                entry.put("version", version);
                pending.put(matchId, entry);
            } catch (Exception e) {
                return false;
            }
            Set<String> synced = readSet(store, KEY_SYNCED);
            synced.remove(matchId);
            store.put(KEY_PENDING, pending.toString());
            writeSet(store, KEY_SYNCED, synced);
            return true;
        }
    }

    static int importSubscriptions(Context context, List<Match> matches) {
        if (context == null || matches == null || matches.isEmpty()) return 0;
        return importSubscriptions(prefsStore(context), matches);
    }

    static int importSubscriptions(Store store, List<Match> matches) {
        if (matches == null || matches.isEmpty()) return 0;
        int added = 0;
        synchronized (LOCK) {
            if (!isEnabled(store)) return 0;
            JSONObject pending = readObject(store, KEY_PENDING);
            Set<String> synced = readSet(store, KEY_SYNCED);
            for (Match match : matches) {
                if (match == null || !supportsMatchId(match.id)) continue;
                if (match.finalised() || match.cancelled()) continue;
                if (synced.contains(match.id) || pending.has(match.id)) continue;
                long version = nextVersion(store);
                try {
                    JSONObject entry = new JSONObject();
                    entry.put("op", "upsert");
                    entry.put("version", version);
                    entry.put("match", compactMatch(match, version));
                    pending.put(match.id, entry);
                    added++;
                } catch (Exception ignored) {}
            }
            if (added > 0) {
                store.put(KEY_PENDING, pending.toString());
            }
        }
        return added;
    }

    static void flushAsync(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        Store store = prefsStore(app);
        if (!isEnabled(store)) return;
        WORKER.execute(() -> flush(store, HTTP_TRANSPORT, System.currentTimeMillis()));
    }

    static boolean flush(Store store, Transport transport, long nowMs) {
        String baseUrl;
        String authToken;
        JSONArray upserts = new JSONArray();
        Map<String, Long> upsertVersions = new LinkedHashMap<>();
        List<Map.Entry<String, Long>> cancels = new ArrayList<>();

        synchronized (LOCK) {
            if (!isEnabled(store)) return true;
            baseUrl = normalizeEndpoint(store.getString(KEY_ENDPOINT, ""));
            authToken = store.getString(KEY_TOKEN, "").trim();
            JSONObject pending = readObject(store, KEY_PENDING);
            if (pending.length() == 0) return true;
            Iterator<String> keys = pending.keys();
            while (keys.hasNext()) {
                String matchId = keys.next();
                JSONObject entry = pending.optJSONObject(matchId);
                if (entry == null) continue;
                String op = entry.optString("op", "");
                long version = entry.optLong("version", 0L);
                if ("upsert".equals(op)) {
                    JSONObject match = entry.optJSONObject("match");
                    if (match != null) {
                        upserts.put(match);
                        upsertVersions.put(matchId, version);
                    }
                } else if ("cancel".equals(op)) {
                    cancels.add(Map.entry(matchId, version));
                }
            }
        }

        String firstError = "";
        if (upserts.length() > 0) {
            try {
                JSONObject body = new JSONObject().put("matches", upserts);
                String raw = transport.postJson(baseUrl + "/v1/subscriptions/upsert", body.toString(), authToken);
                JSONObject response = new JSONObject(raw);
                if (!response.optBoolean("ok", false)) {
                    throw new IllegalStateException(response.optString("error", "Upsert rejected"));
                }
                Set<String> accepted = new HashSet<>();
                JSONArray results = response.optJSONArray("results");
                if (results != null) {
                    for (int i = 0; i < results.length(); i++) {
                        JSONObject r = results.optJSONObject(i);
                        if (r != null && r.optBoolean("ok", false)) {
                            String id = r.optString("matchId", "");
                            if (!id.isEmpty()) accepted.add(id);
                        }
                    }
                } else {
                    accepted.addAll(upsertVersions.keySet());
                }
                synchronized (LOCK) {
                    JSONObject pending = readObject(store, KEY_PENDING);
                    Set<String> synced = readSet(store, KEY_SYNCED);
                    for (Map.Entry<String, Long> item : upsertVersions.entrySet()) {
                        String id = item.getKey();
                        if (!accepted.contains(id)) continue;
                        JSONObject current = pending.optJSONObject(id);
                        // Only clear if no newer local op (e.g. a cancel) superseded this version.
                        if (current != null && "upsert".equals(current.optString("op")) && current.optLong("version", -1L) == item.getValue()) {
                            pending.remove(id);
                            synced.add(id);
                        }
                    }
                    store.put(KEY_PENDING, pending.toString());
                    writeSet(store, KEY_SYNCED, synced);
                }
            } catch (Exception e) {
                firstError = readableError(e);
            }
        }

        for (Map.Entry<String, Long> cancel : cancels) {
            String id = cancel.getKey();
            long version = cancel.getValue();
            try {
                JSONObject body = new JSONObject().put("matchId", id).put("version", version);
                String raw = transport.postJson(baseUrl + "/v1/subscriptions/cancel", body.toString(), authToken);
                JSONObject response = new JSONObject(raw);
                if (!response.optBoolean("ok", false)) {
                    throw new IllegalStateException(response.optString("error", "Cancel rejected"));
                }
                synchronized (LOCK) {
                    JSONObject pending = readObject(store, KEY_PENDING);
                    JSONObject current = pending.optJSONObject(id);
                    if (current != null && "cancel".equals(current.optString("op")) && current.optLong("version", -1L) == version) {
                        pending.remove(id);
                    }
                    Set<String> synced = readSet(store, KEY_SYNCED);
                    synced.remove(id);
                    store.put(KEY_PENDING, pending.toString());
                    writeSet(store, KEY_SYNCED, synced);
                }
            } catch (Exception e) {
                if (firstError.isEmpty()) firstError = readableError(e);
            }
        }

        synchronized (LOCK) {
            if (firstError.isEmpty()) {
                store.put(KEY_LAST_SYNC_AT, nowMs);
                store.remove(KEY_LAST_ERROR);
                return true;
            }
            store.put(KEY_LAST_ERROR, firstError);
            return false;
        }
    }

    static void syncAndVerifyAsync(Context context, List<Match> existingSubs, Consumer<VerifyResult> onDone) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        Store store = prefsStore(app);
        WORKER.execute(() -> {
            VerifyResult result = syncAndVerify(store, HTTP_TRANSPORT, existingSubs, System.currentTimeMillis());
            if (onDone != null) MAIN.post(() -> onDone.accept(result));
        });
    }

    static VerifyResult syncAndVerify(Store store, Transport transport, List<Match> existingSubs, long nowMs) {
        if (!isEnabled(store)) {
            return new VerifyResult(false, 0, 0, "Cloud result push is turned off");
        }
        int imported = importSubscriptions(store, existingSubs);
        boolean flushed = flush(store, transport, nowMs);
        String baseUrl;
        String authToken;
        synchronized (LOCK) {
            baseUrl = normalizeEndpoint(store.getString(KEY_ENDPOINT, ""));
            authToken = store.getString(KEY_TOKEN, "").trim();
        }
        try {
            String raw = transport.getJson(baseUrl + "/v1/subscriptions", authToken);
            JSONObject response = new JSONObject(raw);
            if (!response.optBoolean("ok", false)) {
                throw new IllegalStateException(response.optString("error", "Verification failed"));
            }
            Set<String> remoteTracking = new HashSet<>();
            JSONArray subs = response.optJSONArray("subscriptions");
            if (subs != null) {
                for (int i = 0; i < subs.length(); i++) {
                    JSONObject row = subs.optJSONObject(i);
                    if (row == null) continue;
                    if ("tracking".equals(row.optString("status", ""))) {
                        String id = row.optString("match_id", "");
                        if (!id.isEmpty()) remoteTracking.add(id);
                    }
                }
            }
            int syncedCount;
            int pendingCount;
            synchronized (LOCK) {
                JSONObject pending = readObject(store, KEY_PENDING);
                // Do not show a match as synced if a local cancel is still waiting to flush.
                for (Iterator<String> it = remoteTracking.iterator(); it.hasNext(); ) {
                    String id = it.next();
                    JSONObject entry = pending.optJSONObject(id);
                    if (entry != null && "cancel".equals(entry.optString("op"))) {
                        it.remove();
                    }
                }
                writeSet(store, KEY_SYNCED, remoteTracking);
                store.put(KEY_LAST_SYNC_AT, nowMs);
                if (flushed) store.remove(KEY_LAST_ERROR);
                syncedCount = remoteTracking.size();
                pendingCount = pending.length();
            }
            if (!flushed) {
                return new VerifyResult(false, syncedCount, pendingCount, "Connected, but " + pendingCount + " change(s) are still pending sync");
            }
            String msg = imported > 0
                ? "Synced " + syncedCount + " active match(es) (" + imported + " imported)"
                : "Connected · " + syncedCount + " active match(es) synced";
            return new VerifyResult(true, syncedCount, pendingCount, msg);
        } catch (Exception e) {
            String err = readableError(e);
            synchronized (LOCK) {
                store.put(KEY_LAST_ERROR, err);
                return new VerifyResult(false, readSet(store, KEY_SYNCED).size(), readObject(store, KEY_PENDING).length(), err);
            }
        }
    }

    /** Returns true once for a match handled by the cloud worker, suppressing duplicate local notification. */
    static boolean consumeCloudHandled(Context context, String matchId) {
        if (context == null) return false;
        return consumeCloudHandled(prefsStore(context), matchId);
    }

    static boolean consumeCloudHandled(Store store, String matchId) {
        if (matchId == null || matchId.isEmpty()) return false;
        synchronized (LOCK) {
            if (!isEnabled(store)) return false;
            JSONObject pending = readObject(store, KEY_PENDING);
            JSONObject entry = pending.optJSONObject(matchId);
            if (entry != null && "cancel".equals(entry.optString("op"))) return false;
            Set<String> synced = readSet(store, KEY_SYNCED);
            if (!synced.remove(matchId)) return false;
            writeSet(store, KEY_SYNCED, synced);
            return true;
        }
    }

    static String status(Context context) {
        if (context == null) return "Off · Tap to connect";
        return status(prefsStore(context));
    }

    static String status(Store store) {
        if (!isEnabled(store)) return "Off · Tap to connect";
        synchronized (LOCK) {
            int pending = readObject(store, KEY_PENDING).length();
            int synced = readSet(store, KEY_SYNCED).size();
            String error = store.getString(KEY_LAST_ERROR, "");
            if (pending > 0 && !error.isEmpty()) return "Pending sync (" + pending + ") · Tap to retry";
            if (pending > 0) return "Pending sync (" + pending + ")";
            if (!error.isEmpty()) return "Sync error · Tap to retry";
            if (synced > 0) return "Synced · " + synced + (synced == 1 ? " match" : " matches");
            return "Connected · No active matches";
        }
    }

    static String matchStatusTag(Context context, String matchId) {
        if (context == null || matchId == null || matchId.isEmpty()) return "";
        return matchStatusTag(prefsStore(context), matchId);
    }

    static String matchStatusTag(Store store, String matchId) {
        if (!isEnabled(store)) return "";
        synchronized (LOCK) {
            JSONObject pending = readObject(store, KEY_PENDING);
            if (pending.has(matchId)) return "Pending cloud sync";
            if (readSet(store, KEY_SYNCED).contains(matchId)) return "Cloud synced";
            return "";
        }
    }

    static String lastError(Context context) {
        return context == null ? "" : prefsStore(context).getString(KEY_LAST_ERROR, "");
    }

    private static long nextVersion(Store store) {
        long next = store.getLong(KEY_VERSION, 0L) + 1L;
        store.put(KEY_VERSION, next);
        return next;
    }

    private static JSONObject compactMatch(Match match, long version) throws Exception {
        JSONObject obj = new JSONObject();
        obj.put("matchId", match.id);
        obj.put("league", match.league == null ? "" : match.league);
        obj.put("sportGroup", match.group == null ? "" : match.group);
        obj.put("source", match.source == null ? "" : match.source);
        obj.put("title", match.title == null ? "" : match.title);
        obj.put("home", match.home == null ? "" : match.home);
        obj.put("away", match.away == null ? "" : match.away);
        obj.put("eventName", match.event == null ? "" : match.event);
        obj.put("startMs", match.start);
        obj.put("version", version);
        return obj;
    }

    private static JSONObject readObject(Store store, String key) {
        String raw = store.getString(key, "");
        if (raw == null || raw.isBlank()) return new JSONObject();
        try {
            return new JSONObject(raw);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private static Set<String> readSet(Store store, String key) {
        Set<String> set = new HashSet<>();
        String raw = store.getString(key, "");
        if (raw == null || raw.isBlank()) return set;
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                String id = arr.optString(i, "");
                if (!id.isEmpty()) set.add(id);
            }
        } catch (Exception ignored) {}
        return set;
    }

    private static void writeSet(Store store, String key, Set<String> set) {
        JSONArray arr = new JSONArray();
        for (String id : set) arr.put(id);
        store.put(key, arr.toString());
    }

    private static String readableError(Exception e) {
        if (e == null) return "Cloud sync failed";
        String msg = e.getMessage();
        if (msg == null || msg.isBlank()) return e.getClass().getSimpleName();
        return msg.length() > 80 ? msg.substring(0, 77) + "…" : msg;
    }
}
