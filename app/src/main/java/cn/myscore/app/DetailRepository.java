package cn.myscore.app;

import android.content.Context;
import android.util.AtomicFile;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import org.json.JSONObject;

final class DetailRepository {
    private static final Object CACHE_LOCK=new Object();
    private static final int HOT_CACHE_LIMIT=24;
    private record CachedDetail(long fetched,String json){}
    private static final java.util.Map<String,CachedDetail> HOT_CACHE=new java.util.LinkedHashMap<String,CachedDetail>(HOT_CACHE_LIMIT,0.75f,true) {
        @Override protected boolean removeEldestEntry(java.util.Map.Entry<String,CachedDetail> eldest) {return size()>HOT_CACHE_LIMIT;}
    };
    private static final java.util.concurrent.atomic.AtomicLong WRITES=new java.util.concurrent.atomic.AtomicLong();
    private static final Set<String> ENRICHING=ConcurrentHashMap.newKeySet();
    private static final ExecutorService PROFILES=Executors.newSingleThreadExecutor(r->{
        Thread thread=new Thread(r,"myscore-football-profiles");
        thread.setDaemon(true);
        return thread;
    });
    private final File dir;
    private final Context context;
    DetailRepository(Context c){context=c.getApplicationContext();dir=new File(c.getCacheDir(),"details-v4");if(!dir.exists())dir.mkdirs();}

    static void trimMemory(int level) {
        if(level>=android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE
            || level==android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
            || level==android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
            || level==android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            synchronized(CACHE_LOCK) {HOT_CACHE.clear();}
        }
    }
    private File file(Match m){return new File(dir,m.id.replaceAll("[^a-zA-Z0-9_-]","_")+".json");}
    MatchDetail cached(Match m){
        File f=file(m);
        String key=f.getAbsolutePath();
        String raw=null;
        synchronized(CACHE_LOCK){
            CachedDetail entry=HOT_CACHE.get(key);
            if(entry!=null)raw=entry.json();
            else if(f.exists()) {
                try {raw=new String(new AtomicFile(f).readFully(),StandardCharsets.UTF_8);}
                catch(Exception e){return null;}
            }
        }
        if(raw==null)return null;
        try {
            MatchDetail d=MatchDetail.fromJson(new JSONObject(raw));
            if(!d.match.id.equals(m.id))return null;
            synchronized(CACHE_LOCK){HOT_CACHE.putIfAbsent(key,new CachedDetail(d.fetched,raw));}
            DetailParsers.restrictPregame(d);
            d.bodySignature();
            return d;
        } catch(Exception e){
            synchronized(CACHE_LOCK){HOT_CACHE.remove(key);}
            return null;
        }
    }
    MatchDetail fetch(Match m,boolean force)throws Exception {
        MatchDetail old=cached(m);
        boolean migration=old!=null&&(old.match.needsScoreRefresh()||needsSideRefresh(m,old)||(m.group.equals("CS2")&&old.facts.stream().noneMatch(f->f.label().equals("级别")))||(m.group.equals("足球")&&old.facts.stream().noneMatch(f->f.label().equals("阵容资料版本"))));
        long now=System.currentTimeMillis();
        // A detail already fetched after both sides reached a terminal state is the final record.
        // After SETTLED_RECHECK it is re-read once so a source correction can still land.
        boolean frozen=old!=null&&old.fetched>0&&RefreshPolicy.frozenDetail(m,old.match)
            && now-old.fetched>=0&&now-old.fetched<RefreshPolicy.SETTLED_RECHECK;
        boolean fresh=old!=null&&RefreshPolicy.freshDetail(m,old.match,old.fetched,now);
        if(RefreshPolicy.incompleteF1(old)) {
            frozen=false;
            fresh&=now-old.fetched<RefreshPolicy.SLOW_POLL;
        }
        if(!force&&old!=null&&!migration&&(frozen||fresh))return observed(old);
        MatchDetail next=DetailSources.fetch(m);
        if(m.group.equals("足球")&&next.facts.stream().noneMatch(f->f.label().equals("阵容资料版本")))next.fact("阵容资料版本","0");
        next.bodySignature();
        if(Thread.currentThread().isInterrupted())throw new InterruptedException();
        return observed(write(next));
    }
    private MatchDetail observed(MatchDetail detail){CalendarUpdates.observe(context,List.of(detail.match));return detail;}
    /** Add expensive football profile data after the base detail is already visible. */
    void enrichProfiles(MatchDetail detail,Consumer<MatchDetail> done) {
        if(detail==null||!"足球".equals(detail.match.group)||hasProfiles(detail)) {done.accept(detail);return;}
        String key=detail.match.id+"|"+detail.fetched;
        if(!ENRICHING.add(key)) {done.accept(detail);return;}
        PROFILES.execute(() -> {
            MatchDetail enriched=null;
            try {
                enriched=MatchDetail.fromJson(detail.json());
                new FootballProfiles(context).enrich(enriched);
                MatchDetail stored=write(enriched);
                if(stored!=null)enriched=stored;
            } catch(Throwable e) {
                android.util.Log.i("MyScore","Football profiles deferred: "+(e.getMessage()==null?e.getClass().getSimpleName():e.getMessage()));
            } finally {ENRICHING.remove(key);}
            done.accept(enriched==null?detail:enriched);
        });
    }
    private static boolean hasProfiles(MatchDetail detail) {
        for(MatchDetail.Fact fact:detail.facts) {
            if(fact.label().equals("阵容资料版本")&&fact.value().equals("1"))return true;
        }
        return false;
    }
    private MatchDetail write(MatchDetail next) {
        String payload;
        try {payload=next.json().toString();}
        catch(Exception e){return next;}
        File target=file(next.match);
        String key=target.getAbsolutePath();
        String newerRaw=null;
        synchronized(CACHE_LOCK) {
            // Concurrent reads may finish the same match out of order.
            CachedDetail current=HOT_CACHE.get(key);
            if(current!=null&&current.fetched()>next.fetched) {
                newerRaw=current.json();
            } else if(current==null&&target.exists()) {
                try {
                    String diskRaw=new String(new AtomicFile(target).readFully(),StandardCharsets.UTF_8);
                    long diskFetched=new JSONObject(diskRaw).optLong("fetched");
                    HOT_CACHE.put(key,new CachedDetail(diskFetched,diskRaw));
                    if(diskFetched>next.fetched)newerRaw=diskRaw;
                } catch(Exception ignored) {}
            }
            if(newerRaw==null) {
                HOT_CACHE.put(key,new CachedDetail(next.fetched,payload));
                AtomicFile atomic=new AtomicFile(target);FileOutputStream out=null;
                try{out=atomic.startWrite();out.write(payload.getBytes(StandardCharsets.UTF_8));atomic.finishWrite(out);}catch(Exception e){if(out!=null)atomic.failWrite(out);}
            }
        }
        if(newerRaw==null&&WRITES.incrementAndGet()%32==1) {
            Repository.scheduleCacheCleanup(dir,14L*86400_000,CACHE_LOCK,HOT_CACHE::remove);
        }
        if(newerRaw!=null) {
            try {
                MatchDetail d=MatchDetail.fromJson(new JSONObject(newerRaw));
                DetailParsers.restrictPregame(d);
                d.bodySignature();
                return d;
            } catch(Exception ignored) {}
        }
        return next;
    }
    /** Old CS2 caches stored half labels or T/CT without the opening side; one live read adds roles. */
    static boolean needsSideRefresh(Match match,MatchDetail old){
        if(old==null||!match.group.equals("CS2"))return false;
        for(MatchDetail.Table table:old.tables){
            if(!table.tab.equals("events"))continue;
            boolean oldHalves=table.columns.contains("上半场"),sidesWithoutStart=table.columns.contains("T 方")&&!table.columns.contains("首开方");
            if(!oldHalves&&!sidesWithoutStart)continue;
            for(List<String> row:table.rows)for(int i=1;i<row.size();i++){String value=row.get(i);if(!value.equals("—")&&!value.equals("0"))return true;}
        }
        return false;
    }
}
