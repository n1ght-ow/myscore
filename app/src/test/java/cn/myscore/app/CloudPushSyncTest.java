package cn.myscore.app;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import static org.junit.Assert.*;

public class CloudPushSyncTest {
    private static final class MemoryStore implements CloudPushSync.Store {
        private final Map<String, Object> data = new HashMap<>();

        @Override public boolean getBoolean(String key, boolean fallback) {
            Object v = data.get(key);
            return v instanceof Boolean b ? b : fallback;
        }

        @Override public long getLong(String key, long fallback) {
            Object v = data.get(key);
            return v instanceof Long l ? l : fallback;
        }

        @Override public String getString(String key, String fallback) {
            Object v = data.get(key);
            return v instanceof String s ? s : fallback;
        }

        @Override public void put(String key, Object value) {
            data.put(key, value);
        }

        @Override public void remove(String... keys) {
            for (String k : keys) data.remove(k);
        }
    }

    private static Match sampleMatch(String id, String league, String group, String state, long startMs) {
        Match m = new Match();
        m.id = id;
        m.league = league;
        m.group = group;
        m.source = id.startsWith("five:") ? "5EPlay" : "ESPN";
        m.home = "Arsenal";
        m.away = "Chelsea";
        m.event = "Premier League";
        m.state = state;
        m.start = startMs;
        m.timeConfirmed = startMs > 0;
        return m;
    }

    @Test public void normalizeEndpointValidatesHttpsAndStripsSlashes() {
        assertEquals(
            "https://myscore-notify.example.workers.dev",
            CloudPushSync.normalizeEndpoint("  https://myscore-notify.example.workers.dev///  ")
        );
        assertEquals("", CloudPushSync.normalizeEndpoint("http://myscore-notify.example.workers.dev"));
        assertEquals("", CloudPushSync.normalizeEndpoint(""));
        assertEquals("", CloudPushSync.normalizeEndpoint("not a url"));
        assertEquals("", CloudPushSync.normalizeEndpoint("https://"));
    }

    @Test public void upsertPayloadMatchesWorkerContractAndSyncLifecycle() throws Exception {
        MemoryStore store = new MemoryStore();
        assertEquals("Off · Tap to connect", CloudPushSync.status(store));

        CloudPushSync.configure(store, "https://worker.example.workers.dev/", "tok-123");
        Match m = sampleMatch("espn:epl:1001:1001", "epl", "足球", "scheduled", 1_800_000_000_000L);
        assertTrue(CloudPushSync.enqueueSubscribe(store, m));
        assertEquals("Pending sync (1)", CloudPushSync.status(store));
        assertEquals("Pending cloud sync", CloudPushSync.matchStatusTag(store, m.id));

        List<String> urls = new ArrayList<>();
        List<String> bodies = new ArrayList<>();
        List<String> tokens = new ArrayList<>();

        CloudPushSync.Transport okTransport = new CloudPushSync.Transport() {
            @Override public String postJson(String url, String body, String token) {
                urls.add(url);
                bodies.add(body);
                tokens.add(token);
                return "{\"ok\":true,\"results\":[{\"ok\":true,\"matchId\":\"espn:epl:1001:1001\",\"action\":\"inserted\"}]}";
            }

            @Override public String getJson(String url, String token) {
                return "{\"ok\":true,\"subscriptions\":[]}";
            }
        };

        assertTrue(CloudPushSync.flush(store, okTransport, 1_800_000_001_000L));
        assertEquals("https://worker.example.workers.dev/v1/subscriptions/upsert", urls.get(0));
        assertEquals("tok-123", tokens.get(0));

        JSONObject sent = new JSONObject(bodies.get(0));
        JSONArray matches = sent.getJSONArray("matches");
        assertEquals(1, matches.length());
        JSONObject item = matches.getJSONObject(0);
        assertEquals("espn:epl:1001:1001", item.getString("matchId"));
        assertEquals("epl", item.getString("league"));
        assertEquals("足球", item.getString("sportGroup"));
        assertEquals("ESPN", item.getString("source"));
        assertEquals("Arsenal", item.getString("home"));
        assertEquals("Chelsea", item.getString("away"));
        assertEquals(1_800_000_000_000L, item.getLong("startMs"));
        assertEquals(1L, item.getLong("version"));

        assertEquals("Synced · 1 match", CloudPushSync.status(store));
        assertEquals("Cloud synced", CloudPushSync.matchStatusTag(store, m.id));

        // Offline failure keeps pending item and surfaces error until retry succeeds.
        Match m2 = sampleMatch("espn:nba:2002:2002", "nba", "NBA", "scheduled", 1_800_000_500_000L);
        assertTrue(CloudPushSync.enqueueSubscribe(store, m2));
        CloudPushSync.Transport offline = new CloudPushSync.Transport() {
            @Override public String postJson(String url, String body, String token) throws Exception {
                throw new IOException("Network unreachable");
            }

            @Override public String getJson(String url, String token) throws Exception {
                throw new IOException("Network unreachable");
            }
        };
        assertFalse(CloudPushSync.flush(store, offline, 1_800_000_002_000L));
        assertEquals("Pending sync (1) · Tap to retry", CloudPushSync.status(store));
        assertEquals("Pending cloud sync", CloudPushSync.matchStatusTag(store, m2.id));

        CloudPushSync.Transport retryOk = new CloudPushSync.Transport() {
            @Override public String postJson(String url, String body, String token) {
                return "{\"ok\":true,\"results\":[{\"ok\":true,\"matchId\":\"espn:nba:2002:2002\",\"action\":\"inserted\"}]}";
            }

            @Override public String getJson(String url, String token) {
                return "{\"ok\":true,\"subscriptions\":[]}";
            }
        };
        assertTrue(CloudPushSync.flush(store, retryOk, 1_800_000_003_000L));
        assertEquals("Synced · 2 matches", CloudPushSync.status(store));
    }

    @Test public void cancelDuringInFlightUpsertIsPreservedAndSentNext() {
        MemoryStore store = new MemoryStore();
        CloudPushSync.configure(store, "https://worker.example.workers.dev", "tok-race");
        Match m = sampleMatch("espn:epl:3003:3003", "epl", "足球", "scheduled", 1_800_000_000_000L);
        CloudPushSync.enqueueSubscribe(store, m);

        List<String> calls = new ArrayList<>();
        CloudPushSync.Transport racing = new CloudPushSync.Transport() {
            @Override public String postJson(String url, String body, String token) {
                calls.add(url + "|" + body);
                if (url.endsWith("/upsert")) {
                    // User cancels while the upsert request is in flight.
                    CloudPushSync.enqueueCancel(store, m.id);
                    return "{\"ok\":true,\"results\":[{\"ok\":true,\"matchId\":\"espn:epl:3003:3003\",\"action\":\"inserted\"}]}";
                }
                return "{\"ok\":true,\"matchId\":\"espn:epl:3003:3003\",\"action\":\"cancelled\"}";
            }

            @Override public String getJson(String url, String token) {
                return "{\"ok\":true,\"subscriptions\":[]}";
            }
        };

        assertTrue(CloudPushSync.flush(store, racing, 1_800_000_010_000L));
        assertEquals(1, calls.size());
        // Cancel must remain pending and NOT marked synced.
        assertEquals("Pending sync (1)", CloudPushSync.status(store));
        assertEquals("Pending cloud sync", CloudPushSync.matchStatusTag(store, m.id));
        assertFalse(CloudPushSync.consumeCloudHandled(store, m.id));

        assertTrue(CloudPushSync.flush(store, racing, 1_800_000_011_000L));
        assertEquals(2, calls.size());
        assertTrue(calls.get(1).contains("/v1/subscriptions/cancel"));
        assertTrue(calls.get(1).contains("\"version\":2"));
        assertEquals("Connected · No active matches", CloudPushSync.status(store));
    }

    @Test public void importSubscriptionsFiltersFinishedAndAlreadySynced() {
        MemoryStore store = new MemoryStore();
        CloudPushSync.configure(store, "https://worker.example.workers.dev", "tok-imp");

        Match activeNew = sampleMatch("espn:epl:4001:4001", "epl", "足球", "scheduled", 1_800_000_000_000L);
        Match finished = sampleMatch("espn:epl:4002:4002", "epl", "足球", "final", 1_799_000_000_000L);
        Match cancelled = sampleMatch("espn:epl:4003:4003", "epl", "足球", "cancelled", 1_800_000_000_000L);
        Match unsupported = sampleMatch("custom:foo:1", "foo", "Other", "scheduled", 1_800_000_000_000L);
        Match cs2 = sampleMatch("five:cs2:csgo_mc_999", "cs2", "CS2", "scheduled", 1_800_000_000_000L);

        assertEquals(2, CloudPushSync.importSubscriptions(store, List.of(activeNew, finished, cancelled, unsupported, cs2)));
        // Re-importing the same set adds 0 duplicates.
        assertEquals(0, CloudPushSync.importSubscriptions(store, List.of(activeNew, cs2)));
    }

    @Test public void consumeCloudHandledSuppressesLocalOnceAndIgnoresDisabledOrCancelled() {
        MemoryStore store = new MemoryStore();
        Match m = sampleMatch("espn:epl:5001:5001", "epl", "足球", "scheduled", 1_800_000_000_000L);
        assertFalse(CloudPushSync.consumeCloudHandled(store, m.id));

        CloudPushSync.configure(store, "https://worker.example.workers.dev", "tok-con");
        CloudPushSync.enqueueSubscribe(store, m);
        CloudPushSync.Transport ok = new CloudPushSync.Transport() {
            @Override public String postJson(String url, String body, String token) {
                return "{\"ok\":true,\"results\":[{\"ok\":true,\"matchId\":\"espn:epl:5001:5001\",\"action\":\"inserted\"}]}";
            }

            @Override public String getJson(String url, String token) {
                return "{\"ok\":true,\"subscriptions\":[{\"match_id\":\"espn:epl:5001:5001\",\"status\":\"tracking\"}]}";
            }
        };
        assertTrue(CloudPushSync.flush(store, ok, 1_800_000_000_000L));
        assertTrue(CloudPushSync.consumeCloudHandled(store, m.id));
        // Second call returns false (already consumed).
        assertFalse(CloudPushSync.consumeCloudHandled(store, m.id));
        assertEquals("Connected · No active matches", CloudPushSync.status(store));

        // Verify disabled state returns false even after configuring off.
        CloudPushSync.VerifyResult verify = CloudPushSync.syncAndVerify(store, ok, List.of(m), 1_800_000_005_000L);
        assertTrue(verify.ok());
        assertEquals(1, verify.syncedCount());
        CloudPushSync.disable(store, false);
        assertFalse(CloudPushSync.consumeCloudHandled(store, m.id));
        assertEquals("", CloudPushSync.matchStatusTag(store, m.id));
    }
}
