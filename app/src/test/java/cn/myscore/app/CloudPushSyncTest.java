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

    @Test public void normalizeEndpointAndCanSubscribe() {
        assertEquals(
            "https://myscore-notify.example.workers.dev",
            CloudPushSync.normalizeEndpoint("  https://myscore-notify.example.workers.dev///  ")
        );
        assertEquals("", CloudPushSync.normalizeEndpoint("http://myscore-notify.example.workers.dev"));
        assertEquals("", CloudPushSync.normalizeEndpoint(""));
        assertEquals("", CloudPushSync.normalizeEndpoint("https://"));

        // Upcoming with confirmed time AND live matches are both eligible; finished/cancelled are not.
        assertTrue(CloudPushSync.canSubscribe(sampleMatch("espn:epl:1:1", "epl", "足球", "scheduled", 1_800_000_000_000L)));
        assertTrue(CloudPushSync.canSubscribe(sampleMatch("espn:epl:2:2", "epl", "足球", "live", 1_800_000_000_000L)));
        assertTrue(CloudPushSync.canSubscribe(sampleMatch("five:cs2:csgo_mc_1", "cs2", "CS2", "live", 0L)));
        assertFalse(CloudPushSync.canSubscribe(sampleMatch("espn:epl:3:3", "epl", "足球", "final", 1_800_000_000_000L)));
        assertFalse(CloudPushSync.canSubscribe(sampleMatch("espn:epl:4:4", "epl", "足球", "cancelled", 1_800_000_000_000L)));
        assertFalse(CloudPushSync.canSubscribe(sampleMatch("custom:1", "x", "Other", "scheduled", 1_800_000_000_000L)));
    }

    @Test public void subscribeFlushRetryAndLocalRecords() throws Exception {
        MemoryStore store = new MemoryStore();
        assertEquals("Off · Tap to connect", CloudPushSync.status(store));

        CloudPushSync.configure(store, "https://worker.example.workers.dev/", "tok-123");
        Match m = sampleMatch("espn:epl:1001:1001", "epl", "足球", "scheduled", 1_800_000_000_000L);
        assertTrue(CloudPushSync.subscribe(store, m));
        assertTrue(CloudPushSync.isSubscribed(store, m.id));
        assertEquals(1, CloudPushSync.subscriptionCount(store));
        assertEquals(1, CloudPushSync.pendingCount(store));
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
        assertEquals(1_800_000_000_000L, item.getLong("startMs"));
        assertEquals(1L, item.getLong("version"));

        assertEquals("Synced · 1 match", CloudPushSync.status(store));
        assertEquals("Cloud synced", CloudPushSync.matchStatusTag(store, m.id));

        // Offline failure keeps pending item and surfaces error until retry succeeds.
        Match m2 = sampleMatch("espn:nba:2002:2002", "nba", "NBA", "scheduled", 1_800_000_500_000L);
        assertTrue(CloudPushSync.subscribe(store, m2));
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
        assertEquals(2, CloudPushSync.subscriptions(store).size());
    }

    @Test public void unsubscribeDuringInFlightSubscribeIsPreserved() {
        MemoryStore store = new MemoryStore();
        CloudPushSync.configure(store, "https://worker.example.workers.dev", "tok-race");
        Match m = sampleMatch("espn:epl:3003:3003", "epl", "足球", "scheduled", 1_800_000_000_000L);
        CloudPushSync.subscribe(store, m);

        List<String> calls = new ArrayList<>();
        CloudPushSync.Transport racing = new CloudPushSync.Transport() {
            @Override public String postJson(String url, String body, String token) {
                calls.add(url + "|" + body);
                if (url.endsWith("/upsert")) {
                    CloudPushSync.unsubscribe(store, m.id);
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
        assertFalse(CloudPushSync.isSubscribed(store, m.id));
        assertEquals("Pending sync (1)", CloudPushSync.status(store));

        assertTrue(CloudPushSync.flush(store, racing, 1_800_000_011_000L));
        assertEquals(2, calls.size());
        assertTrue(calls.get(1).contains("/v1/subscriptions/cancel"));
        assertTrue(calls.get(1).contains("\"version\":2"));
        assertEquals("Connected · No active matches", CloudPushSync.status(store));
    }

    @Test public void syncAndVerifyReconcilesMultiDeviceAddsUpdatesAndPrunes() {
        MemoryStore store = new MemoryStore();
        CloudPushSync.configure(store, "https://worker.example.workers.dev", "tok-sync");

        Match localOld = sampleMatch("espn:epl:4001:4001", "epl", "足球", "scheduled", 1_800_000_000_000L);
        localOld.homeLogo = "https://a.espncdn.com/home.png";
        Match localFinishedRemotely = sampleMatch("espn:nba:4002:4002", "nba", "NBA", "scheduled", 1_799_000_000_000L);
        CloudPushSync.subscribe(store, localOld);
        CloudPushSync.subscribe(store, localFinishedRemotely);

        CloudPushSync.Transport fakeCloud = new CloudPushSync.Transport() {
            @Override public String postJson(String url, String body, String token) {
                return "{\"ok\":true,\"results\":["
                    + "{\"ok\":true,\"matchId\":\"espn:epl:4001:4001\",\"action\":\"inserted\"},"
                    + "{\"ok\":true,\"matchId\":\"espn:nba:4002:4002\",\"action\":\"inserted\"}"
                    + "]}";
            }

            @Override public String getJson(String url, String token) {
                return "{\"ok\":true,\"subscriptions\":["
                    + "{\"match_id\":\"espn:epl:4001:4001\",\"league\":\"epl\",\"sport_group\":\"足球\",\"source\":\"ESPN\",\"home\":\"Arsenal\",\"away\":\"Chelsea\",\"start_ms\":1800003600000,\"status\":\"tracking\",\"last_state\":\"scheduled\"},"
                    + "{\"match_id\":\"espn:nba:4002:4002\",\"league\":\"nba\",\"sport_group\":\"NBA\",\"status\":\"sent\",\"start_ms\":1799000000000},"
                    + "{\"match_id\":\"five:cs2:csgo_mc_999\",\"league\":\"cs2\",\"sport_group\":\"CS2\",\"source\":\"5EPlay\",\"home\":\"Spirit\",\"away\":\"Vitality\",\"start_ms\":1800007200000,\"status\":\"tracking\",\"last_state\":\"live\"}"
                    + "]}";
            }
        };

        CloudPushSync.VerifyResult res = CloudPushSync.syncAndVerify(store, fakeCloud, 1_800_000_005_000L);
        assertTrue(res.ok());
        assertEquals(2, res.syncedCount());
        assertEquals(0, res.pendingCount());

        // Finished match pruned; remote device CS2 match added; local EPL match kept logo and updated start.
        assertFalse(CloudPushSync.isSubscribed(store, "espn:nba:4002:4002"));
        assertTrue(CloudPushSync.isSubscribed(store, "five:cs2:csgo_mc_999"));
        assertTrue(CloudPushSync.isSubscribed(store, "espn:epl:4001:4001"));

        List<Match> subs = CloudPushSync.subscriptions(store);
        assertEquals(2, subs.size());
        Match epl = subs.get(0);
        assertEquals(1_800_003_600_000L, epl.start);
        assertEquals("https://a.espncdn.com/home.png", epl.homeLogo);
        Match cs2 = subs.get(1);
        assertEquals("live", cs2.state);
        assertEquals("Spirit", cs2.home);
    }

    @Test public void syncAdvancesLocalVersionAndRetriesStaleCancel() throws Exception {
        MemoryStore store = new MemoryStore();
        CloudPushSync.configure(store, "https://worker.example.workers.dev", "tok-ver");

        CloudPushSync.Transport pullHighVersion = new CloudPushSync.Transport() {
            @Override public String postJson(String url, String body, String token) {
                return "{\"ok\":true}";
            }
            @Override public String getJson(String url, String token) {
                return "{\"ok\":true,\"maxVersion\":50,\"subscriptions\":["
                    + "{\"match_id\":\"espn:epl:5001:5001\",\"league\":\"epl\",\"sport_group\":\"足球\",\"source\":\"ESPN\",\"home\":\"Arsenal\",\"away\":\"Spurs\",\"start_ms\":1800000000000,\"version\":50,\"status\":\"tracking\",\"last_state\":\"scheduled\"}"
                    + "]}";
            }
        };

        CloudPushSync.syncAndVerify(store, pullHighVersion, 1_800_000_001_000L);
        assertTrue(CloudPushSync.unsubscribe(store, "espn:epl:5001:5001"));

        List<String> cancelBodies = new ArrayList<>();
        CloudPushSync.Transport recordCancel = new CloudPushSync.Transport() {
            @Override public String postJson(String url, String body, String token) {
                cancelBodies.add(body);
                return "{\"ok\":true,\"matchId\":\"espn:epl:5001:5001\",\"action\":\"cancelled\",\"version\":51}";
            }
            @Override public String getJson(String url, String token) {
                return "{\"ok\":true,\"subscriptions\":[]}";
            }
        };

        assertTrue(CloudPushSync.flush(store, recordCancel, 1_800_000_002_000L));
        assertEquals(1, cancelBodies.size());
        assertEquals(51L, new JSONObject(cancelBodies.get(0)).getLong("version"));
    }

    @Test public void flushBatchesMultipleCancelsIntoSingleRequest() throws Exception {
        MemoryStore store = new MemoryStore();
        CloudPushSync.configure(store, "https://worker.example.workers.dev", "tok-batch");
        assertTrue(CloudPushSync.unsubscribe(store, "espn:epl:6001:6001"));
        assertTrue(CloudPushSync.unsubscribe(store, "espn:nba:6002:6002"));

        List<String> calls = new ArrayList<>();
        CloudPushSync.Transport batchTransport = new CloudPushSync.Transport() {
            @Override public String postJson(String url, String body, String token) {
                calls.add(body);
                return "{\"ok\":true,\"results\":["
                    + "{\"ok\":true,\"matchId\":\"espn:epl:6001:6001\",\"action\":\"cancelled\",\"version\":1},"
                    + "{\"ok\":true,\"matchId\":\"espn:nba:6002:6002\",\"action\":\"cancelled\",\"version\":2}"
                    + "]}";
            }
            @Override public String getJson(String url, String token) {
                return "{\"ok\":true,\"subscriptions\":[]}";
            }
        };

        assertTrue(CloudPushSync.flush(store, batchTransport, 1_800_000_003_000L));
        assertEquals(1, calls.size());
        JSONObject sent = new JSONObject(calls.get(0));
        assertEquals(2, sent.getJSONArray("cancels").length());
        assertEquals(0, CloudPushSync.pendingCount(store));
    }

    @Test public void alertPreferencesSummaryReflectsFlags() {
        CloudPushSync.AlertPreferences prefs = new CloudPushSync.AlertPreferences(true, false, true, true, 1, 7);
        String summary = prefs.summary();
        assertTrue(summary.contains("Pre-5m"));
        assertFalse(summary.contains("HT/Maps"));
        assertTrue(summary.contains("Final"));
        assertTrue(summary.contains("Spoiler-free"));
        assertTrue(summary.contains("Quiet 01–07"));
    }

    @Test public void readableErrorExplainsWorkerHttpStatus() {
        String err404 = CloudPushSync.readableError(new Http.HttpStatusException(404, "Source returned HTTP "));
        assertFalse(err404.startsWith("Source returned"));
        assertTrue(err404.contains("404"));
        assertTrue(err404.contains("Redeploy cloud-worker"));

        String err401 = CloudPushSync.readableError(new Http.HttpStatusException(401, "Source returned HTTP "));
        assertTrue(err401.contains("401"));
        assertTrue(err401.contains("sync token"));

        assertEquals(
            "Cloud Worker returned HTTP 502",
            CloudPushSync.readableError(new Http.HttpStatusException(502, "Source returned HTTP "))
        );

        assertEquals("Connection reset", CloudPushSync.readableError(new IOException("Connection reset")));
    }
}
