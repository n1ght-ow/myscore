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
    private static final String KEY_PREFS = "alert_prefs";
    private static final String KEY_FOLLOWED_TEAMS = "followed_teams";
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
    record AlertPreferences(boolean preMatch, boolean milestones, boolean finalScore, boolean spoilerFree, int quietStartHour, int quietEndHour) {
        static AlertPreferences defaults() { return new AlertPreferences(true, true, true, false, -1, -1); }
        JSONObject toJson() throws Exception {
            return new JSONObject()
                .put("preMatch", preMatch)
                .put("milestones", milestones)
                .put("finalScore", finalScore)
                .put("spoilerFree", spoilerFree)
                .put("quietStartHour", quietStartHour)
                .put("quietEndHour", quietEndHour);
        }
        static AlertPreferences fromJson(JSONObject obj) {
            if (obj == null) return defaults();
            return new AlertPreferences(
                obj.optBoolean("preMatch", true),
                obj.optBoolean("milestones", true),
                obj.optBoolean("finalScore", true),
                obj.optBoolean("spoilerFree", false),
                obj.optInt("quietStartHour", -1),
                obj.optInt("quietEndHour", -1)
            );
        }
        String summary() {
            List<String> parts = new ArrayList<>();
            if (preMatch) parts.add("Pre-5m");
            if (milestones) parts.add("HT/Maps");
            if (finalScore) parts.add("Final");
            if (parts.isEmpty()) parts.add("Muted");
            if (spoilerFree) parts.add("Spoiler-free");
            if (quietStartHour >= 0 && quietEndHour >= 0) {
                parts.add(String.format(Locale.US, "Quiet %02d–%02d", quietStartHour, quietEndHour));
            }
            return String.join(" · ", parts);
        }
    }
    record FollowedTeam(String teamKey, String league, String sportGroup, String teamId, String teamName, String logo) {}
    record Diagnostics(boolean ok, long lastCronAt, int tracking, int sent, int uncertain, int expired,
                       List<String> recentDeliveries, List<String> issues, String error) {}
    record TestPushResult(boolean ok, String channel, String message) {}

    private static final class PrefsStore implements Store {
        private final SharedPreferences prefs;

        PrefsStore(Context context) {
            this.prefs = context.getApplicationContext().getSharedPreferences(STORE, Context.MODE_PRIVATE);
        }

        @Override public boolean getBoolean(String key, boolean fallback) { return prefs.getBoolean(key, fallback); }
        @Override public long getLong(String key, long fallback) { return prefs.getLong(key, fallback); }
        @Override public String getString(String key, String fallback) {
            String raw = prefs.getString(key, fallback);
            if (KEY_TOKEN.equals(key) && raw != null && !raw.isEmpty()) {
                return CloudCrypto.decrypt(raw);
            }
            return raw;
        }

        @Override public void put(String key, Object value) {
            SharedPreferences.Editor ed = prefs.edit();
            if (value instanceof Boolean b) ed.putBoolean(key, b);
            else if (value instanceof Long l) ed.putLong(key, l);
            else if (value instanceof Integer i) ed.putLong(key, i.longValue());
            else if (value instanceof String s) {
                ed.putString(key, KEY_TOKEN.equals(key) && !s.isEmpty() ? CloudCrypto.encrypt(s) : s);
            }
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

    static void syncHttpRelay(Context context) {
        if (context == null) {
            Http.configureRelay("", "");
            return;
        }
        Store store = prefsStore(context);
        if (isEnabled(store)) {
            Http.configureRelay(normalizeEndpoint(store.getString(KEY_ENDPOINT, "")), store.getString(KEY_TOKEN, ""));
        } else {
            Http.configureRelay("", "");
        }
    }

    static void configure(Context context, String rawEndpoint, String rawToken) {
        if (context == null) return;
        configure(prefsStore(context), rawEndpoint, rawToken);
        syncHttpRelay(context);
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
        syncHttpRelay(context);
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
                        if (r == null) continue;
                        long rv = r.optLong("version", 0L);
                        if (rv > 0) advanceVersion(store, rv);
                        if (r.optBoolean("ok", false)) {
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

        if (cancels.size() == 1) {
            Map.Entry<String, Long> cancel = cancels.get(0);
            String id = cancel.getKey();
            long version = cancel.getValue();
            try {
                JSONObject body = new JSONObject().put("matchId", id).put("version", version);
                String raw = transport.postJson(baseUrl + "/v1/subscriptions/cancel", body.toString(), authToken);
                JSONObject response = new JSONObject(raw);
                if (!response.optBoolean("ok", false)) {
                    throw new IllegalStateException(response.optString("error", "Cancel rejected"));
                }
                long serverVersion = response.optLong("version", 0L);
                if (serverVersion > 0) advanceVersion(store, serverVersion);
                if ("ignored_stale".equals(response.optString("action", "")) && serverVersion > 0) {
                    long retryVersion = nextVersion(store);
                    JSONObject retryBody = new JSONObject().put("matchId", id).put("version", retryVersion);
                    String retryRaw = transport.postJson(baseUrl + "/v1/subscriptions/cancel", retryBody.toString(), authToken);
                    JSONObject retryResp = new JSONObject(retryRaw);
                    if (!retryResp.optBoolean("ok", false)) {
                        throw new IllegalStateException(retryResp.optString("error", "Cancel retry rejected"));
                    }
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
        } else if (cancels.size() > 1) {
            try {
                JSONArray batchArr = new JSONArray();
                Map<String, Long> cancelVersions = new LinkedHashMap<>();
                for (Map.Entry<String, Long> cancel : cancels) {
                    batchArr.put(new JSONObject().put("matchId", cancel.getKey()).put("version", cancel.getValue()));
                    cancelVersions.put(cancel.getKey(), cancel.getValue());
                }
                JSONObject body = new JSONObject().put("cancels", batchArr);
                String raw = transport.postJson(baseUrl + "/v1/subscriptions/cancel", body.toString(), authToken);
                JSONObject response = new JSONObject(raw);
                if (!response.optBoolean("ok", false)) {
                    throw new IllegalStateException(response.optString("error", "Batch cancel rejected"));
                }
                Set<String> accepted = new HashSet<>();
                JSONArray results = response.optJSONArray("results");
                if (results != null) {
                    for (int i = 0; i < results.length(); i++) {
                        JSONObject r = results.optJSONObject(i);
                        if (r == null) continue;
                        long rv = r.optLong("version", 0L);
                        if (rv > 0) advanceVersion(store, rv);
                        if (r.optBoolean("ok", false)) {
                            String cid = r.optString("matchId", "");
                            if (!cid.isEmpty()) accepted.add(cid);
                        }
                    }
                } else {
                    accepted.addAll(cancelVersions.keySet());
                }
                synchronized (LOCK) {
                    JSONObject pending = readObject(store, KEY_PENDING);
                    Set<String> synced = readSet(store, KEY_SYNCED);
                    for (Map.Entry<String, Long> item : cancelVersions.entrySet()) {
                        String id = item.getKey();
                        if (!accepted.contains(id)) continue;
                        JSONObject current = pending.optJSONObject(id);
                        if (current != null && "cancel".equals(current.optString("op")) && current.optLong("version", -1L) == item.getValue()) {
                            pending.remove(id);
                        }
                        synced.remove(id);
                    }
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
            long maxRemoteVersion = response.optLong("maxVersion", 0L);
            JSONArray subs = response.optJSONArray("subscriptions");
            if (subs != null) {
                for (int i = 0; i < subs.length(); i++) {
                    JSONObject row = subs.optJSONObject(i);
                    if (row == null) continue;
                    long rv = row.optLong("version", 0L);
                    if (rv > maxRemoteVersion) maxRemoteVersion = rv;
                    if ("tracking".equals(row.optString("status", ""))) {
                        String id = row.optString("match_id", "");
                        if (!id.isEmpty()) remoteTracking.put(id, row);
                    }
                }
            }
            if (maxRemoteVersion > 0) advanceVersion(store, maxRemoteVersion);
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

    private static void advanceVersion(Store store, long remoteVersion) {
        synchronized (LOCK) {
            long current = store.getLong(KEY_VERSION, 0L);
            if (remoteVersion > current) {
                store.put(KEY_VERSION, remoteVersion);
            }
        }
    }

    static AlertPreferences cachedPreferences(Context context) {
        if (context == null) return AlertPreferences.defaults();
        return cachedPreferences(prefsStore(context));
    }

    static AlertPreferences cachedPreferences(Store store) {
        String raw = store.getString(KEY_PREFS, "");
        if (raw == null || raw.isBlank()) return AlertPreferences.defaults();
        try {
            return AlertPreferences.fromJson(new JSONObject(raw));
        } catch (Exception e) {
            return AlertPreferences.defaults();
        }
    }

    static void fetchPreferencesAsync(Context context, Consumer<AlertPreferences> onDone) {
        if (context == null) return;
        Store store = prefsStore(context.getApplicationContext());
        if (!isEnabled(store)) {
            if (onDone != null) MAIN.post(() -> onDone.accept(cachedPreferences(store)));
            return;
        }
        WORKER.execute(() -> {
            AlertPreferences result = cachedPreferences(store);
            try {
                String baseUrl = normalizeEndpoint(store.getString(KEY_ENDPOINT, ""));
                String authToken = store.getString(KEY_TOKEN, "").trim();
                String raw = HTTP_TRANSPORT.getJson(baseUrl + "/v1/preferences", authToken);
                JSONObject obj = new JSONObject(raw);
                if (obj.optBoolean("ok", false)) {
                    result = AlertPreferences.fromJson(obj.optJSONObject("preferences"));
                    store.put(KEY_PREFS, result.toJson().toString());
                }
            } catch (Exception ignored) {}
            AlertPreferences finalResult = result;
            if (onDone != null) MAIN.post(() -> onDone.accept(finalResult));
        });
    }

    static void savePreferencesAsync(Context context, AlertPreferences prefs, Consumer<Boolean> onDone) {
        if (context == null || prefs == null) return;
        Store store = prefsStore(context.getApplicationContext());
        try { store.put(KEY_PREFS, prefs.toJson().toString()); } catch (Exception ignored) {}
        if (!isEnabled(store)) {
            if (onDone != null) MAIN.post(() -> onDone.accept(false));
            return;
        }
        WORKER.execute(() -> {
            boolean ok = false;
            try {
                String baseUrl = normalizeEndpoint(store.getString(KEY_ENDPOINT, ""));
                String authToken = store.getString(KEY_TOKEN, "").trim();
                String raw = HTTP_TRANSPORT.postJson(baseUrl + "/v1/preferences", prefs.toJson().toString(), authToken);
                JSONObject obj = new JSONObject(raw);
                ok = obj.optBoolean("ok", false);
                if (ok && obj.has("preferences")) {
                    AlertPreferences saved = AlertPreferences.fromJson(obj.optJSONObject("preferences"));
                    store.put(KEY_PREFS, saved.toJson().toString());
                }
            } catch (Exception ignored) {}
            boolean finalOk = ok;
            if (onDone != null) MAIN.post(() -> onDone.accept(finalOk));
        });
    }

    static List<FollowedTeam> followedTeams(Context context) {
        if (context == null) return new ArrayList<>();
        return followedTeams(prefsStore(context));
    }

    static List<FollowedTeam> followedTeams(Store store) {
        List<FollowedTeam> list = new ArrayList<>();
        String raw = store.getString(KEY_FOLLOWED_TEAMS, "");
        if (raw == null || raw.isBlank()) return list;
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String key = o.optString("team_key", o.optString("teamKey", ""));
                String league = o.optString("league", "");
                String teamId = o.optString("team_id", o.optString("teamId", ""));
                String teamName = o.optString("team_name", o.optString("teamName", ""));
                if (key.isEmpty() || league.isEmpty() || teamId.isEmpty()) continue;
                list.add(new FollowedTeam(key, league, o.optString("sport_group", o.optString("sportGroup", "")), teamId, teamName, o.optString("logo", "")));
            }
        } catch (Exception ignored) {}
        return list;
    }

    static boolean isTeamFollowed(Context context, Team team) {
        if (context == null || team == null || !team.usable()) return false;
        String targetKey = team.league + ":" + team.id;
        for (FollowedTeam ft : followedTeams(context)) {
            if (targetKey.equals(ft.teamKey())) return true;
        }
        return false;
    }

    static void refreshFollowedTeamsAsync(Context context, Consumer<List<FollowedTeam>> onDone) {
        if (context == null) return;
        Store store = prefsStore(context.getApplicationContext());
        if (!isEnabled(store)) {
            if (onDone != null) MAIN.post(() -> onDone.accept(new ArrayList<>()));
            return;
        }
        WORKER.execute(() -> {
            List<FollowedTeam> list = followedTeams(store);
            try {
                String baseUrl = normalizeEndpoint(store.getString(KEY_ENDPOINT, ""));
                String authToken = store.getString(KEY_TOKEN, "").trim();
                String raw = HTTP_TRANSPORT.getJson(baseUrl + "/v1/followed-teams", authToken);
                JSONObject obj = new JSONObject(raw);
                if (obj.optBoolean("ok", false)) {
                    JSONArray arr = obj.optJSONArray("teams");
                    store.put(KEY_FOLLOWED_TEAMS, arr == null ? "[]" : arr.toString());
                    list = followedTeams(store);
                }
            } catch (Exception ignored) {}
            List<FollowedTeam> finalList = list;
            if (onDone != null) MAIN.post(() -> onDone.accept(finalList));
        });
    }

    static void followTeamAsync(Context context, Team team, Consumer<String> onDone) {
        if (context == null || team == null || !team.usable()) return;
        Store store = prefsStore(context.getApplicationContext());
        if (!isEnabled(store)) {
            if (onDone != null) MAIN.post(() -> onDone.accept("Cloud alerts are turned off"));
            return;
        }
        WORKER.execute(() -> {
            String message;
            try {
                String baseUrl = normalizeEndpoint(store.getString(KEY_ENDPOINT, ""));
                String authToken = store.getString(KEY_TOKEN, "").trim();
                Competition comp = Competition.find(team.league);
                JSONObject body = new JSONObject()
                    .put("league", team.league)
                    .put("sportGroup", comp == null ? "" : comp.group)
                    .put("teamId", team.id)
                    .put("teamName", team.name)
                    .put("logo", team.logo == null ? "" : team.logo);
                String raw = HTTP_TRANSPORT.postJson(baseUrl + "/v1/followed-teams/follow", body.toString(), authToken);
                JSONObject obj = new JSONObject(raw);
                if (!obj.optBoolean("ok", false)) {
                    message = obj.optString("error", "Follow failed");
                } else {
                    int added = obj.optInt("added", 0);
                    String teamsRaw = HTTP_TRANSPORT.getJson(baseUrl + "/v1/followed-teams", authToken);
                    JSONObject teamsObj = new JSONObject(teamsRaw);
                    if (teamsObj.optBoolean("ok", false) && teamsObj.optJSONArray("teams") != null) {
                        store.put(KEY_FOLLOWED_TEAMS, teamsObj.optJSONArray("teams").toString());
                    }
                    syncAndVerify(store, HTTP_TRANSPORT, System.currentTimeMillis());
                    message = added > 0 ? "Following · auto-tracked " + added + " upcoming" : "Following " + team.name;
                }
            } catch (Exception e) {
                message = readableError(e);
            }
            String finalMsg = message;
            if (onDone != null) MAIN.post(() -> onDone.accept(finalMsg));
        });
    }

    static void unfollowTeamAsync(Context context, String teamKey, Consumer<Boolean> onDone) {
        if (context == null || teamKey == null || teamKey.isBlank()) return;
        Store store = prefsStore(context.getApplicationContext());
        if (!isEnabled(store)) {
            if (onDone != null) MAIN.post(() -> onDone.accept(false));
            return;
        }
        WORKER.execute(() -> {
            boolean ok = false;
            try {
                String baseUrl = normalizeEndpoint(store.getString(KEY_ENDPOINT, ""));
                String authToken = store.getString(KEY_TOKEN, "").trim();
                JSONObject body = new JSONObject().put("teamKey", teamKey);
                String raw = HTTP_TRANSPORT.postJson(baseUrl + "/v1/followed-teams/unfollow", body.toString(), authToken);
                JSONObject obj = new JSONObject(raw);
                ok = obj.optBoolean("ok", false);
                if (ok) {
                    String teamsRaw = HTTP_TRANSPORT.getJson(baseUrl + "/v1/followed-teams", authToken);
                    JSONObject teamsObj = new JSONObject(teamsRaw);
                    if (teamsObj.optBoolean("ok", false) && teamsObj.optJSONArray("teams") != null) {
                        store.put(KEY_FOLLOWED_TEAMS, teamsObj.optJSONArray("teams").toString());
                    }
                }
            } catch (Exception ignored) {}
            boolean finalOk = ok;
            if (onDone != null) MAIN.post(() -> onDone.accept(finalOk));
        });
    }

    static void sendTestPushAsync(Context context, Consumer<TestPushResult> onDone) {
        if (context == null) return;
        Store store = prefsStore(context.getApplicationContext());
        if (!isEnabled(store)) {
            if (onDone != null) MAIN.post(() -> onDone.accept(new TestPushResult(false, "", "Cloud alerts are turned off")));
            return;
        }
        WORKER.execute(() -> {
            TestPushResult result;
            try {
                String baseUrl = normalizeEndpoint(store.getString(KEY_ENDPOINT, ""));
                String authToken = store.getString(KEY_TOKEN, "").trim();
                String raw = HTTP_TRANSPORT.postJson(baseUrl + "/v1/test-push", "{}", authToken);
                JSONObject obj = new JSONObject(raw);
                boolean ok = obj.optBoolean("ok", false);
                String channel = obj.optString("channel", "scmax");
                String msg = ok ? "Test push sent via " + channel : obj.optString("error", "Test push failed");
                result = new TestPushResult(ok, channel, msg);
            } catch (Exception e) {
                result = new TestPushResult(false, "", readableError(e));
            }
            TestPushResult finalResult = result;
            if (onDone != null) MAIN.post(() -> onDone.accept(finalResult));
        });
    }

    static void fetchDiagnosticsAsync(Context context, Consumer<Diagnostics> onDone) {
        if (context == null) return;
        Store store = prefsStore(context.getApplicationContext());
        if (!isEnabled(store)) {
            if (onDone != null) MAIN.post(() -> onDone.accept(new Diagnostics(false, 0, 0, 0, 0, 0, List.of(), List.of(), "Cloud alerts are turned off")));
            return;
        }
        WORKER.execute(() -> {
            Diagnostics result;
            try {
                String baseUrl = normalizeEndpoint(store.getString(KEY_ENDPOINT, ""));
                String authToken = store.getString(KEY_TOKEN, "").trim();
                String raw = HTTP_TRANSPORT.getJson(baseUrl + "/v1/diagnostics", authToken);
                JSONObject obj = new JSONObject(raw);
                if (!obj.optBoolean("ok", false)) {
                    throw new IllegalStateException(obj.optString("error", "Diagnostics unavailable"));
                }
                JSONObject counts = obj.optJSONObject("counts");
                List<String> deliveries = new ArrayList<>();
                JSONArray sentArr = obj.optJSONArray("recentDeliveries");
                if (sentArr != null) {
                    for (int i = 0; i < sentArr.length(); i++) {
                        JSONObject d = sentArr.optJSONObject(i);
                        if (d == null) continue;
                        long at = d.optLong("sentAt", 0L);
                        String time = at > 0 ? Formats.instant(at, "MMM d HH:mm", "") : "";
                        deliveries.add((time.isEmpty() ? "" : time + " · ") + d.optString("title", d.optString("matchId", "")));
                    }
                }
                List<String> issues = new ArrayList<>();
                JSONArray issueArr = obj.optJSONArray("issues");
                if (issueArr != null) {
                    for (int i = 0; i < issueArr.length(); i++) {
                        JSONObject d = issueArr.optJSONObject(i);
                        if (d == null) continue;
                        String line = d.optString("title", d.optString("matchId", "")) + " [" + d.optString("status", "") + "]";
                        String err = d.optString("error", "");
                        if (!err.isEmpty()) line += " · " + err;
                        issues.add(line);
                    }
                }
                JSONObject prefsObj = obj.optJSONObject("preferences");
                if (prefsObj != null) {
                    store.put(KEY_PREFS, AlertPreferences.fromJson(prefsObj).toJson().toString());
                }
                result = new Diagnostics(
                    true,
                    obj.optLong("lastCronAt", 0L),
                    counts == null ? 0 : counts.optInt("tracking", 0),
                    counts == null ? 0 : counts.optInt("sent", 0),
                    counts == null ? 0 : counts.optInt("uncertain", 0),
                    counts == null ? 0 : counts.optInt("expired", 0),
                    deliveries,
                    issues,
                    ""
                );
            } catch (Exception e) {
                result = new Diagnostics(false, 0, 0, 0, 0, 0, List.of(), List.of(), readableError(e));
            }
            Diagnostics finalResult = result;
            if (onDone != null) MAIN.post(() -> onDone.accept(finalResult));
        });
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

    static String readableError(Exception e) {
        if (e == null) return "Cloud sync failed";
        if (e instanceof Http.HttpStatusException status) {
            if (status.code == 404) {
                return "Cloud Worker HTTP 404 · Redeploy cloud-worker or check Worker URL";
            }
            if (status.code == 401 || status.code == 403) {
                return "Cloud Worker HTTP " + status.code + " · Check sync token";
            }
            return "Cloud Worker returned HTTP " + status.code;
        }
        String msg = e.getMessage();
        if (msg == null || msg.isBlank()) return e.getClass().getSimpleName();
        return msg.length() > 80 ? msg.substring(0, 77) + "…" : msg;
    }
}
