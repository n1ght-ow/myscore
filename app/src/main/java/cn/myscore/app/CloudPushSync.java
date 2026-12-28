package cn.myscore.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import java.net.URI;
import java.util.ArrayList;
import java.util.Comparator;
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
 * Pure cloud subscription store and sync engine backed by the user's Cloudflare Worker + D1.
 * All pre-match, in-play milestone, CS2 live-start, and final-score alerts run in the cloud.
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
    private static final String KEY_RECORDS = "records";
    private static final String KEY_LAST_SYNC_AT = "last_sync_at";
    private static final String KEY_LAST_ERROR = "last_error";
    private static final long PULL_COOLDOWN_MS = 20_000L;

    private static final Object LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile long lastPullAtMs;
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

    /** Cloud alerts support both upcoming (confirmed kickoff) and live matches. */
    static boolean canSubscribe(Match match) {
        if (match == null || !supportsMatchId(match.id)) return false;
        if (match.finalised() || match.cancelled()) return false;
        return match.live() || (match.scheduled() && match.timeConfirmed && match.start > 0);
    }

    static boolean isEnabled(Context context) {
        return context != null && isEnabled(prefsStore(context));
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

    static boolean hasCredentials(Context context) {
        return !endpoint(context).isBlank() && !token(context).isBlank();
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
            store.remove(KEY_PENDING, KEY_SYNCED, KEY_RECORDS, KEY_LAST_ERROR);
            if (clearCredentials) {
                store.remove(KEY_ENDPOINT, KEY_TOKEN);
            }
        }
    }

    static boolean isSubscribed(Context context, String matchId) {
        if (context == null || matchId == null || matchId.isEmpty()) return false;
        return isSubscribed(prefsStore(context), matchId);
    }

    static boolean isSubscribed(Store store, String matchId) {
        if (matchId == null || matchId.isEmpty()) return false;
        synchronized (LOCK) {
            return isEnabled(store) && readObject(store, KEY_RECORDS).has(matchId);
        }
    }

    static Set<String> subscribedIds(Context context) {
        if (context == null) return new HashSet<>();
        return subscribedIds(prefsStore(context));
    }

    static Set<String> subscribedIds(Store store) {
        Set<String> ids = new HashSet<>();
        synchronized (LOCK) {
            if (!isEnabled(store)) return ids;
            JSONObject records = readObject(store, KEY_RECORDS);
            Iterator<String> keys = records.keys();
            while (keys.hasNext()) {
                String id = keys.next();
                if (!id.isEmpty()) ids.add(id);
            }
        }
        return ids;
    }

    static int subscriptionCount(Context context) {
        if (context == null) return 0;
        return subscriptionCount(prefsStore(context));
    }

    static int subscriptionCount(Store store) {
        synchronized (LOCK) {
            if (!isEnabled(store)) return 0;
            return readObject(store, KEY_RECORDS).length();
        }
    }

    static int pendingCount(Context context) {
        if (context == null) return 0;
        return pendingCount(prefsStore(context));
    }

    static int pendingCount(Store store) {
        synchronized (LOCK) {
            if (!isEnabled(store)) return 0;
            return readObject(store, KEY_PENDING).length();
        }
    }

    static List<Match> subscriptions(Context context) {
        if (context == null) return new ArrayList<>();
        return subscriptions(prefsStore(context));
    }

    static List<Match> subscriptions(Store store) {
        List<Match> list = new ArrayList<>();
        synchronized (LOCK) {
            if (!isEnabled(store)) return list;
            JSONObject records = readObject(store, KEY_RECORDS);
            Iterator<String> keys = records.keys();
            while (keys.hasNext()) {
                JSONObject obj = records.optJSONObject(keys.next());
                if (obj == null) continue;
                try {
                    list.add(Match.fromJson(obj));
                } catch (Exception ignored) {}
            }
        }
        list.sort(Comparator.comparingLong((Match m) -> m.start == 0 ? Long.MAX_VALUE : m.start).thenComparing(m -> m.id));
        return list;
    }

    static boolean subscribe(Context context, Match match) {
        if (context == null || match == null) return false;
        if (!subscribe(prefsStore(context), match)) return false;
        flushAsync(context);
        return true;
    }

    static boolean subscribe(Store store, Match match) {
        if (!canSubscribe(match)) return false;
        synchronized (LOCK) {
            if (!isEnabled(store)) return false;
            long version = nextVersion(store);
            JSONObject pending = readObject(store, KEY_PENDING);
            JSONObject records = readObject(store, KEY_RECORDS);
            JSONObject entry = new JSONObject();
            try {
                entry.put("op", "upsert");
                entry.put("version", version);
                entry.put("match", compactMatch(match, version));
                pending.put(match.id, entry);
                records.put(match.id, match.json());
            } catch (Exception e) {
                return false;
            }
            store.put(KEY_PENDING, pending.toString());
            store.put(KEY_RECORDS, records.toString());
            return true;
        }
    }

    static boolean unsubscribe(Context context, String matchId) {
        if (context == null) return false;
        if (!unsubscribe(prefsStore(context), matchId)) return false;
        flushAsync(context);
        return true;
    }

    static boolean unsubscribe(Store store, String matchId) {
        if (!supportsMatchId(matchId)) return false;
        synchronized (LOCK) {
            if (!isEnabled(store)) return false;
            long version = nextVersion(store);
            JSONObject pending = readObject(store, KEY_PENDING);
            JSONObject records = readObject(store, KEY_RECORDS);
            Set<String> synced = readSet(store, KEY_SYNCED);
            JSONObject entry = new JSONObject();
            try {
                entry.put("op", "cancel");
                entry.put("version", version);
                pending.put(matchId, entry);
            } catch (Exception e) {
                return false;
            }
            records.remove(matchId);
            synced.remove(matchId);
            store.put(KEY_PENDING, pending.toString());
            store.put(KEY_RECORDS, records.toString());
            writeSet(store, KEY_SYNCED, synced);
            return true;
        }
    }

    static void flushAsync(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        Store store = prefsStore(app);
        if (!isEnabled(store)) return;
        WORKER.execute(() -> flush(store, HTTP_TRANSPORT, System.currentTimeMillis()));
    }

    static void pullIfStaleAsync(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        Store store = prefsStore(app);
        if (!isEnabled(store)) return;
        long now = System.currentTimeMillis();
        if (now - lastPullAtMs >= 0 && now - lastPullAtMs < PULL_COOLDOWN_MS) return;
        lastPullAtMs = now;
        WORKER.execute(() -> syncAndVerify(store, HTTP_TRANSPORT, System.currentTimeMillis()));
    }

    static void syncWithCloudAsync(Context context, Consumer<VerifyResult> onDone) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        Store store = prefsStore(app);
        lastPullAtMs = System.currentTimeMillis();
        WORKER.execute(() -> {
            VerifyResult result = syncAndVerify(store, HTTP_TRANSPORT, System.currentTimeMillis());
            if (onDone != null) MAIN.post(() -> onDone.accept(result));
        });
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

    static VerifyResult syncAndVerify(Store store, Transport transport, long nowMs) {
        if (!isEnabled(store)) {
            return new VerifyResult(false, 0, 0, "Cloud alerts are turned off");
        }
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
            Map<String, JSONObject> remoteTracking = new LinkedHashMap<>();
            JSONArray subs = response.optJSONArray("subscriptions");
            if (subs != null) {
                for (int i = 0; i < subs.length(); i++) {
                    JSONObject row = subs.optJSONObject(i);
                    if (row == null) continue;
                    if ("tracking".equals(row.optString("status", ""))) {
                        String id = row.optString("match_id", "");
                        if (!id.isEmpty()) remoteTracking.put(id, row);
                    }
                }
            }
            int syncedCount;
            int pendingCount;
            synchronized (LOCK) {
                JSONObject pending = readObject(store, KEY_PENDING);
                JSONObject records = readObject(store, KEY_RECORDS);
                JSONObject nextRecords = new JSONObject();
                Set<String> nextSynced = new HashSet<>();

                for (Map.Entry<String, JSONObject> entry : remoteTracking.entrySet()) {
                    String id = entry.getKey();
                    JSONObject pendingOp = pending.optJSONObject(id);
                    if (pendingOp != null && "cancel".equals(pendingOp.optString("op"))) {
                        continue;
                    }
                    nextSynced.add(id);
                    JSONObject merged = mergeRecord(records.optJSONObject(id), entry.getValue());
                    if (merged != null) {
                        try { nextRecords.put(id, merged); } catch (Exception ignored) {}
                    }
                }

                // Preserve any local pending upserts so the UI stays optimistic while offline.
                Iterator<String> pendingKeys = pending.keys();
                while (pendingKeys.hasNext()) {
                    String id = pendingKeys.next();
                    JSONObject op = pending.optJSONObject(id);
                    if (op == null || !"upsert".equals(op.optString("op"))) continue;
                    if (nextRecords.has(id)) continue;
                    JSONObject existingLocal = records.optJSONObject(id);
                    if (existingLocal != null) {
                        try { nextRecords.put(id, existingLocal); } catch (Exception ignored) {}
                    }
                }

                store.put(KEY_RECORDS, nextRecords.toString());
                writeSet(store, KEY_SYNCED, nextSynced);
                store.put(KEY_LAST_SYNC_AT, nowMs);
                if (flushed) store.remove(KEY_LAST_ERROR);
                syncedCount = nextSynced.size();
                pendingCount = pending.length();
            }
            if (!flushed) {
                return new VerifyResult(false, syncedCount, pendingCount, "Connected, but " + pendingCount + " change(s) are still pending sync");
            }
            String msg = syncedCount == 0
                ? "Connected · No active matches"
                : "Synced · " + syncedCount + (syncedCount == 1 ? " match" : " matches");
            return new VerifyResult(true, syncedCount, pendingCount, msg);
        } catch (Exception e) {
            String err = readableError(e);
            synchronized (LOCK) {
                store.put(KEY_LAST_ERROR, err);
                return new VerifyResult(false, readSet(store, KEY_SYNCED).size(), readObject(store, KEY_PENDING).length(), err);
            }
        }
    }

    private static JSONObject mergeRecord(JSONObject localJson, JSONObject remoteRow) {
        try {
            long remoteStart = remoteRow.optLong("start_ms", 0L);
            String remoteState = remoteRow.optString("last_state", "");
            if (localJson != null) {
                Match local = Match.fromJson(localJson);
                if (remoteStart > 0 && remoteStart != local.start) {
                    local.start = remoteStart;
                    local.timeConfirmed = true;
                }
                if ("live".equals(remoteState)) local.state = "live";
                return local.json();
            }
            Match m = new Match();
            m.id = remoteRow.optString("match_id", "");
            m.league = remoteRow.optString("league", "");
            m.group = remoteRow.optString("sport_group", "");
            m.source = remoteRow.optString("source", "");
            m.title = remoteRow.optString("title", "");
            m.home = remoteRow.optString("home", "");
            m.away = remoteRow.optString("away", "");
            m.event = remoteRow.optString("event_name", "");
            m.start = remoteStart;
            m.timeConfirmed = remoteStart > 0;
            m.state = "live".equals(remoteState) ? "live" : "scheduled";
            m.status = Rules.stateLabel(m.state);
            return m.json();
        } catch (Exception e) {
            return localJson;
        }
    }

    static String status(Context context) {
        return context == null ? "Off · Tap to connect" : status(prefsStore(context));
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
