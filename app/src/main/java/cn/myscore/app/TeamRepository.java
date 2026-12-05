package cn.myscore.app;

import android.content.Context;
import android.util.AtomicFile;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Disk cache for team schedules. A failed refresh keeps the last real schedule and reports why it
 * could not update; an empty successful response is cached as an empty schedule, never as a failure.
 */
final class TeamRepository {
    private static final Object LOCK=new Object();
    private static final int HOT_CACHE_LIMIT=32;
    private static final java.util.Map<String,String> HOT_CACHE=new java.util.LinkedHashMap<String,String>(HOT_CACHE_LIMIT,0.75f,true) {
        @Override protected boolean removeEldestEntry(java.util.Map.Entry<String,String> eldest) {return size()>HOT_CACHE_LIMIT;}
    };
    private static final java.util.concurrent.atomic.AtomicLong WRITES=new java.util.concurrent.atomic.AtomicLong();
    // Older CS2 team caches predate the tier-one upcoming-match enrichment; read them once, then refresh.
    private static final int CS2_TEAM_SCHEMA=1;
    static final class Result {
        final List<Match> matches=new ArrayList<>();
        long fetched=0;
        String source="", error="";
        boolean stale() {return fetched>0&&!error.isEmpty();}
    }
    private final Context context;
    TeamRepository(Context c){context=c.getApplicationContext();}

    static void trimMemory(int level) {
        if(level>=android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE
            || level==android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
            || level==android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
            || level==android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            synchronized(LOCK) {HOT_CACHE.clear();}
        }
    }

    Result cached(Team team) {
        Result result=new Result();
        File file=file(team);
        String cacheKey=file.getAbsolutePath();
        String raw=null;
        synchronized(LOCK) {
            raw=HOT_CACHE.get(cacheKey);
            if(raw==null&&file.exists()) {
                try {
                    raw=new String(new AtomicFile(file).readFully(),StandardCharsets.UTF_8);
                    HOT_CACHE.put(cacheKey,raw);
                } catch(Exception e) {
                    android.util.Log.w("MyScore","Ignoring unreadable team cache");
                }
            }
        }
        if(raw==null)return result;
        try {
            JSONObject root=new JSONObject(raw);
            if(!key(team).equals(root.optString("team")))return result;
            boolean reset=root.optInt("schema",0)<cacheSchema(team);
            result.fetched=root.optLong("fetched");
            result.source=root.optString("source");
            JSONArray matches=root.optJSONArray("matches");
            if(matches!=null)for(int i=0;i<matches.length();i++)if(matches.optJSONObject(i)!=null)result.matches.add(Match.fromJson(matches.optJSONObject(i)));
            // Keep the last real list for a failed refresh, but never let it satisfy the freshness check.
            if(reset)result.fetched=0;
        } catch(Exception e) {
            synchronized(LOCK){HOT_CACHE.remove(cacheKey);}
            android.util.Log.w("MyScore","Ignoring unreadable team cache");
        }
        return result;
    }

    Result fetch(Team team,boolean force) {
        return fetch(team,force,true);
    }
    Result fetch(Team team,boolean force,boolean observeCalendar) {
        Result cached=cached(team);
        long now=System.currentTimeMillis();
        if(!force&&fresh(cached,now)){if(observeCalendar)CalendarUpdates.observe(context,cached.matches);return cached;}
        try {
            TeamSchedule.Result fresh=TeamSchedule.fetch(team,now);
            if(fresh.fetched<=0)fresh.fetched=now;
            save(team,fresh);
            Result result=new Result();
            result.matches.addAll(fresh.matches);result.fetched=fresh.fetched;result.source=fresh.source;
            if(observeCalendar)CalendarUpdates.observe(context,result.matches);return result;
        } catch(Exception e) {
            cached.error=friendly(e);
            return cached;
        }
    }
    static boolean fresh(Result result,long now) {
        if(result==null||!result.error.isEmpty()||result.fetched<=0)return false;
        if(result.matches.stream().anyMatch(Match::needsScoreRefresh))return false;
        long age=now-result.fetched;
        return age>=0&&age<RefreshPolicy.teamCacheTtl(result.matches,now);
    }
    static String friendly(Exception e) {
        if(e instanceof InterruptedException)return "Request cancelled";
        if(e instanceof java.net.SocketTimeoutException)return "Connection timed out";
        String message=e.getMessage();
        return message==null||message.isBlank()?"Connection failed":message;
    }
    private String key(Team team){return team.league+":"+team.id;}
    private static int cacheSchema(Team team) {
        if(team.league.equals("cs2"))return CS2_TEAM_SCHEMA;
        return NationalTeams.follows(team)?NationalTeams.SCHEDULE_SCHEMA:0;
    }
    private File file(Team team) {
        File dir=new File(context.getCacheDir(),"teams-v1");
        if(!dir.exists()&&!dir.mkdirs())android.util.Log.w("MyScore","Cannot create team cache directory");
        return new File(dir,team.league+"_"+team.id.replaceAll("[^a-zA-Z0-9_-]","_")+".json");
    }
    private void save(Team team,TeamSchedule.Result value) {
        String payload;
        try {
            JSONArray matches=new JSONArray();
            for(Match m:value.matches)matches.put(m.json());
            payload=new JSONObject().put("team",key(team)).put("fetched",value.fetched).put("source",value.source).put("schema",cacheSchema(team)).put("matches",matches).toString();
        } catch(Exception e) {
            android.util.Log.w("MyScore","Cannot serialize team cache");
            return;
        }
        File target=file(team);
        String cacheKey=target.getAbsolutePath();
        synchronized(LOCK) {
            HOT_CACHE.put(cacheKey,payload);
            AtomicFile file=new AtomicFile(target);
            FileOutputStream out=null;
            try {
                out=file.startWrite();out.write(payload.getBytes(StandardCharsets.UTF_8));file.finishWrite(out);
            } catch(Exception e) {
                if(out!=null)file.failWrite(out);
                android.util.Log.w("MyScore","Cannot persist team cache");
            }
        }
        if(WRITES.incrementAndGet()%32==1) {
            Repository.scheduleCacheCleanup(target.getParentFile(),14L*24*60*60_000,path->{
                synchronized(LOCK) {HOT_CACHE.remove(path);}
            });
        }
    }
}
