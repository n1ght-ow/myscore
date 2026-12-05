package cn.myscore.app;

import android.content.Context;
import android.util.AtomicFile;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.Set;
import java.util.concurrent.*;

public final class Repository {
    public static final class Batch {
        public final Competition competition;
        public final List<Match> matches=new ArrayList<>();
        public long fetched=0;
        public long retryAt=0;
        public String error="";
        public Batch(Competition c) {competition=c;}
    }
    public static final class Snapshot {
        public final List<Batch> batches=new ArrayList<>();
        private List<Match> sorted;
        public List<Match> matches() {
            if(sorted!=null)return sorted;
            List<Match> all=new ArrayList<>();for(Batch b:batches) all.addAll(b.matches);
            all.sort(Comparator.comparingLong((Match m)->m.start==0?Long.MAX_VALUE:m.start).thenComparing(m->m.id));
            sorted=all;return sorted;
        }
        public boolean failed() {for(Batch b:batches)if(!b.error.isEmpty())return true;return false;}
        /** A newer exact-match detail can arrive before the next scoreboard poll. */
        boolean updateMatch(Match next) {
            for(int b=0;b<batches.size();b++) {
                Batch current=batches.get(b);
                if(!current.competition.id.equals(next.league))continue;
                for(int i=0;i<current.matches.size();i++) {
                    Match previous=current.matches.get(i);
                    if(!previous.id.equals(next.id))continue;
                    if(next.updated<=previous.updated)return false;
                    // Day memories may share the old batch. Replace it rather than mutating it.
                    Batch replacement=new Batch(current.competition);
                    replacement.fetched=current.fetched;replacement.retryAt=current.retryAt;replacement.error=current.error;
                    replacement.matches.addAll(current.matches);replacement.matches.set(i,next);
                    batches.set(b,replacement);sorted=null;return true;
                }
            }
            return false;
        }
        public void merge(Batch batch) {
            for(int i=0;i<batches.size();i++)if(batches.get(i).competition.id.equals(batch.competition.id)) {batches.set(i,batch);sorted=null;return;}
            batches.add(batch);sorted=null;
        }
    }
    private static final ExecutorService NETWORK=Executors.newFixedThreadPool(16,r->{
        Thread t=new Thread(r,"myscore-network");
        t.setDaemon(true);
        return t;
    });
    private static final ExecutorService SOURCE_DAYS=Executors.newFixedThreadPool(12,r->{
        Thread t=new Thread(r,"myscore-source-days");
        t.setDaemon(true);
        return t;
    });
    private static final ExecutorService CACHE_CLEANUP=Executors.newSingleThreadExecutor(r->{
        Thread t=new Thread(r,"myscore-cache-cleanup");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });
    private static final Set<String> CLEANUP_IN_FLIGHT=ConcurrentHashMap.newKeySet();
    private record Request(String url,Map<String,String> headers){}
    private static final SingleFlight<Request,String> REQUESTS=new SingleFlight<>();
    private final Context context;
    private static final Object CACHE_LOCK=new Object();
    private static final int HOT_CACHE_LIMIT=64;
    private static final Map<String,String> HOT_CACHE=new java.util.LinkedHashMap<String,String>(HOT_CACHE_LIMIT,0.75f,true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String,String> eldest) {return size()>HOT_CACHE_LIMIT;}
    };
    // Bump when the CS2 source scope or cached identity fields change; older view caches are ignored.
    private static final int CS2_CACHE_SCHEMA=3;
    private static final java.util.concurrent.atomic.AtomicLong CACHE_WRITES=new java.util.concurrent.atomic.AtomicLong();
    private record Failure(int count,long until,long epoch,String message){}
    private final Map<String,Failure> failures=new ConcurrentHashMap<>();
    public Repository(Context c) {context=c.getApplicationContext();}

    static void trimMemory(int level) {
        if(level>=android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE
            || level==android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
            || level==android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
            || level==android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            synchronized(CACHE_LOCK) {HOT_CACHE.clear();}
        }
    }

    static void scheduleCacheCleanup(File dir,long maxAgeMs,Object writeLock,java.util.function.Consumer<String> onDeleted) {
        if(dir==null)return;
        String dirKey=dir.getAbsolutePath();
        if(!CLEANUP_IN_FLIGHT.add(dirKey))return;
        CACHE_CLEANUP.execute(()->{
            try {
                File[] files=dir.listFiles();
                if(files==null)return;
                long cutoff=System.currentTimeMillis()-maxAgeMs;
                for(File old:files) {
                    if(!old.isFile()||old.lastModified()>=cutoff)continue;
                    synchronized(writeLock) {
                        if(!old.isFile()||old.lastModified()>=cutoff)continue;
                        if(old.delete()&&onDeleted!=null)onDeleted.accept(old.getAbsolutePath());
                    }
                }
            } catch(RuntimeException ignored) {
            } finally {
                CLEANUP_IN_FLIGHT.remove(dirKey);
            }
        });
    }

    public Snapshot cached(LocalDate from, LocalDate to, String group) {
        Snapshot result=new Snapshot();
        for(Competition c:Competition.ALL) if(Competition.matchesFilter(group,c.id,c.group)) result.batches.add(load(c,from,to));
        return result;
    }
    public Snapshot fetch(LocalDate from, LocalDate to, String group, boolean force) {
        return fetch(from,to,group,force,null);
    }
    /** Reports each source as soon as it finishes, so the first cards do not wait for every feed. */
    public Snapshot fetch(LocalDate from, LocalDate to, String group, boolean force, java.util.function.Consumer<Batch> onBatch) {
        Snapshot result=new Snapshot();
        java.util.concurrent.CompletionService<Batch> completed=new java.util.concurrent.ExecutorCompletionService<>(NETWORK);
        Map<Future<Batch>,Competition> tasks=new HashMap<>();
        int count=0;
        for(Competition c:Competition.ALL) if(Competition.matchesFilter(group,c.id,c.group)) {tasks.put(completed.submit(()->fetchOne(c,from,to,force)),c);count++;}
        Set<String> added=new HashSet<>();
        long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(RefreshPolicy.REFRESH_DEADLINE);
        try {
            for(int i=0;i<count;i++) {
                Future<Batch> task;
                long remaining=deadline-System.nanoTime();
                try{task=remaining>0?completed.poll(remaining,TimeUnit.NANOSECONDS):completed.poll();}
                catch(InterruptedException e){Thread.currentThread().interrupt();return result;}
                if(task==null) {
                    // A hung source must not keep every other source and the next tick waiting.
                    android.util.Log.w("MyScore","Source refresh deadline reached");
                    for(Future<Batch> pending:tasks.keySet())if(!pending.isDone())pending.cancel(true);
                    addTimedOut(tasks,result,added,from,to,onBatch);
                    break;
                }
                Competition c=tasks.get(task);
                if(c==null||added.contains(c.id))continue;
                Batch batch;
                try{batch=task.get();}
                catch(InterruptedException e){Thread.currentThread().interrupt();return result;}
                catch(ExecutionException e){batch=load(c,from,to);batch.error="Source temporarily unavailable. Try again later";batch.retryAt=recordFailure(c.id+":"+from+":"+to,failures.get(c.id+":"+from+":"+to),batch.error).until();android.util.Log.w("MyScore","Source task failed",e.getCause());}
                catch(CancellationException e){batch=load(c,from,to);batch.error="Source response timed out";batch.retryAt=recordFailure(c.id+":"+from+":"+to,failures.get(c.id+":"+from+":"+to),batch.error).until();}
                added.add(c.id);result.batches.add(batch);
                if(batch.error.isEmpty())CalendarUpdates.observe(context,batch.matches);
                if(onBatch!=null)onBatch.accept(batch);
            }
        } finally {
            for(Future<Batch> pending:tasks.keySet())if(!pending.isDone())pending.cancel(true);
        }
        return result;
    }

    /** Fill every selected source after the deadline, using a real cache when one exists. */
    private void addTimedOut(Map<Future<Batch>,Competition> tasks,Snapshot result,Set<String> added,LocalDate from,LocalDate to,java.util.function.Consumer<Batch> onBatch) {
        for(Map.Entry<Future<Batch>,Competition> entry:tasks.entrySet()) {
            Competition c=entry.getValue();if(added.contains(c.id))continue;
            Future<Batch> task=entry.getKey();Batch batch=null;
            if(task.isDone()&&!task.isCancelled()) {
                try{batch=task.get();}catch(Exception ignored){}
            }
            if(batch==null) {
                batch=load(c,from,to);batch.error="Source response timed out";
                String key=c.id+":"+from+":"+to;batch.retryAt=recordFailure(key,failures.get(key),batch.error).until();
            }
            added.add(c.id);result.batches.add(batch);
            if(batch.error.isEmpty())CalendarUpdates.observe(context,batch.matches);
            if(onBatch!=null)onBatch.accept(batch);
        }
    }
    private Batch fetchOne(Competition c,LocalDate from,LocalDate to,boolean force) {
        Batch b=load(c,from,to);long now=System.currentTimeMillis();
        boolean scoreMigration=b.matches.stream().anyMatch(Match::needsScoreRefresh);
        String key=c.id+":"+from+":"+to;long currentEpoch=Http.epoch();
        Failure previous=failures.get(key);
        if(previous!=null&&previous.epoch!=currentEpoch){failures.remove(key,previous);previous=null;}
        // A settled view is re-read only after a long interval, so a later reschedule or a
        // source correction can still reach an open page without polling every ten seconds.
        if(!force && previous==null && !scoreMigration && b.error.isEmpty() && b.fetched>0 && RefreshPolicy.settled(b.matches)
            && now-b.fetched>=0 && now-b.fetched<RefreshPolicy.SETTLED_RECHECK) {
            android.util.Log.i("MyScorePerf","skip settled view source="+c.id);
            return b;
        }
        if(!force&&previous!=null&&previous.until>now){b.error=previous.message;b.retryAt=previous.until;return b;}
        long age=now-b.fetched;
        boolean allowTerminalUpdate=!force && b.error.isEmpty() && b.fetched>0
            && RefreshPolicy.settled(b.matches) && age>=RefreshPolicy.SETTLED_RECHECK;
        long ttl=to.isAfter(from)?300_000:RefreshPolicy.cacheTtl(b.matches,from,Match.today(now),now);
        // A previous failure must be retried for real after its backoff, not hidden by a fresh TTL.
        boolean retry=previous!=null||!b.error.isEmpty();
        if(!force && !scoreMigration && !retry && b.error.isEmpty() && b.fetched>0 && now-b.fetched>=0 && now-b.fetched<ttl) return b;
        try {
            if(Thread.currentThread().isInterrupted())throw new InterruptedException();
            b.error="";
            List<Match> matches;
            if(c.id.equals("cs2")) {
                DomesticEsports.Schedule schedule=DomesticEsports.cs2Schedule(from,to,now,force);
                matches=schedule.matches();
                if(schedule.incomplete()) {
                    b.error="Some CS2 schedule sources are unavailable";
                    matches=DomesticEsports.mergeLive(b.matches,matches);
                }
            }
            else if(c.id.equals(NationalTeams.LEAGUE)) matches=national(b,force);
            else {
                matches=espn(c,from,to,now,force,retry,b);
            }
            if(Thread.currentThread().isInterrupted())throw new InterruptedException();
            if(!force) matches=mergeTerminal(b.matches,matches,allowTerminalUpdate);
            b.matches.clear();
            boolean today=from.equals(to)&&from.equals(Match.today(now));
            for(Match m:matches) {
                if(m.day()==null) {
                    // Unknown-time entries cannot be assigned to a specific day; only surface them
                    // on today's view instead of duplicating them into every browsed date.
                    if(today)b.matches.add(m);
                } else if(!m.day().isBefore(from)&&!m.day().isAfter(to)) b.matches.add(m);
            }
            if(b.error.isEmpty()){b.fetched=System.currentTimeMillis();b.retryAt=0;failures.remove(key);}
            else b.retryAt=recordFailure(key,previous,b.error).until();
            save(b,from,to);
        } catch(InterruptedException e) {
            Thread.currentThread().interrupt();b.error="Request cancelled";
        } catch(Exception e) {
            b.error=e instanceof java.net.SocketTimeoutException?"Connection timed out":e.getMessage()==null?"Connection failed":e.getMessage();
            if(!Thread.currentThread().isInterrupted())b.retryAt=recordFailure(key,previous,b.error).until();
        }
        return b;
    }
    private Failure recordFailure(String key,Failure previous,String message){
        long currentEpoch=Http.epoch();
        int count=previous==null||previous.epoch!=currentEpoch?1:previous.count+1;
        if(failures.size()>100){long now=System.currentTimeMillis();failures.entrySet().removeIf(entry->entry.getValue().until()<=now||entry.getValue().epoch!=currentEpoch);if(failures.size()>100)failures.clear();}
        Failure next=new Failure(count,System.currentTimeMillis()+RefreshPolicy.retry(RefreshPolicy.SCORES,count),currentEpoch,message);
        failures.put(key,next);return next;
    }
    private List<Match> national(Batch view,boolean force)throws Exception {
        TeamRepository teams=new TeamRepository(context);
        List<Future<Batch>> tasks=new ArrayList<>();
        try {
            for(NationalTeams.Entry entry:NationalTeams.FOLLOWED)tasks.add(SOURCE_DAYS.submit(()->{
                TeamRepository.Result result=teams.fetch(entry.team(),force,false);
                Batch team=new Batch(view.competition);
                team.matches.addAll(result.matches);
                if(!result.error.isEmpty())team.error=entry.name()+": "+result.error;
                return team;
            }));
            List<Batch> schedules=new ArrayList<>();
            for(Future<Batch> task:tasks)schedules.add(task.get());
            return mergeDays(view,schedules);
        } finally {
            for(Future<Batch> task:tasks)if(!task.isDone())task.cancel(true);
        }
    }
    private List<Match> espn(Competition c,LocalDate from,LocalDate to,long now,boolean force,boolean retry,Batch view) throws Exception {
        if(c.id.equals("f1")) {
            String dates=from.minusDays(7).format(DateTimeFormatter.BASIC_ISO_DATE)+"-"+to.plusDays(1).format(DateTimeFormatter.BASIC_ISO_DATE);
            return Parsers.espn(new JSONObject(get("https://site.api.espn.com/apis/site/v2/sports/"+c.path+"/scoreboard?dates="+dates+"&limit=1000")),c,now);
        }
        List<LocalDate> dates=new ArrayList<>();
        for(LocalDate d=from.minusDays(1);!d.isAfter(to);d=d.plusDays(1))dates.add(d);
        if(dates.size()<=1) {
            List<Batch> single=new ArrayList<>();
            for(LocalDate d:dates)single.add(fetchSourceDay(c,d,now,force,retry));
            return mergeDays(view,single);
        }
        List<Future<Batch>> tasks=new ArrayList<>(dates.size());
        List<Batch> batches=new ArrayList<>();
        try {
            for(LocalDate d:dates)tasks.add(SOURCE_DAYS.submit(()->fetchSourceDay(c,d,now,force,retry)));
            for(Future<Batch> task:tasks) {
                if(Thread.currentThread().isInterrupted())throw new InterruptedException();
                try{batches.add(task.get());}
                catch(ExecutionException e){
                    if(e.getCause() instanceof InterruptedException ie)throw ie;
                    if(e.getCause() instanceof Exception ex)throw ex;
                    throw new RuntimeException(e.getCause());
                }
            }
        } finally {
            for(Future<Batch> task:tasks)if(!task.isDone())task.cancel(true);
        }
        return mergeDays(view,batches);
    }
    private Batch fetchSourceDay(Competition c,LocalDate day,long now,boolean force,boolean retry)throws InterruptedException {
        Batch cached=load(c,day,day,"day_");
        boolean scoreMigration=cached.matches.stream().anyMatch(Match::needsScoreRefresh);
        LocalDate utc=InstantNow.utcDay(now);
        // Every match on this source date is final/cancelled and the last read succeeded.
        if(!force && !scoreMigration && cached.error.isEmpty() && cached.fetched>0 && RefreshPolicy.settled(cached.matches)
            && now-cached.fetched>=0 && now-cached.fetched<RefreshPolicy.SETTLED_RECHECK) {
            android.util.Log.i("MyScorePerf","skip settled source="+c.id+" day="+day);
            return cached;
        }
        long ttl=RefreshPolicy.cacheTtl(cached.matches,day,utc,now);
        if(!force && !scoreMigration && !retry && cached.fetched>0 && now-cached.fetched>=0 && now-cached.fetched<ttl)return cached;
        String url="https://site.api.espn.com/apis/site/v2/sports/"+c.path+"/scoreboard?dates="+day.format(DateTimeFormatter.BASIC_ISO_DATE)+"&limit=1000";
        try{
            List<Match> parsed=Parsers.espn(new JSONObject(get(url)),c,System.currentTimeMillis());
            if(Thread.currentThread().isInterrupted())throw new InterruptedException();
            boolean allowTerminalUpdate=force || (cached.error.isEmpty() && cached.fetched>0
                && RefreshPolicy.settled(cached.matches) && now-cached.fetched>=RefreshPolicy.SETTLED_RECHECK);
            List<Match> merged=force?parsed:mergeTerminal(cached.matches,parsed,allowTerminalUpdate);
            Batch fresh=new Batch(c);fresh.matches.addAll(merged);fresh.fetched=System.currentTimeMillis();save(fresh,day,day,"day_");
            return fresh;
        }catch(InterruptedException e){Thread.currentThread().interrupt();throw e;}
        catch(Exception e){android.util.Log.w("MyScore","Score date "+c.id+" "+day+" failed: "+e.getClass().getSimpleName()+": "+e.getMessage());cached.error="Schedule for "+day+" was not updated";return cached;}
    }
    static List<Match> mergeDays(Batch view,List<Batch> days)throws java.io.IOException {
        List<String> errors=new ArrayList<>();for(Batch day:days)if(!day.error.isEmpty())errors.add(day.error);
        view.error=String.join("; ",errors);
        if(errors.size()==days.size())throw new java.io.IOException(view.error);
        Map<String,Match> unique=new java.util.LinkedHashMap<>();
        // Read stale days first, then let a successful source replace the same event identity.
        for(boolean failed:new boolean[]{true,false})for(Batch day:days)if((!day.error.isEmpty())==failed)for(Match m:day.matches){Match old=unique.get(m.id);if(old==null||m.updated>=old.updated)unique.put(m.id,m);}
        return new ArrayList<>(unique.values());
    }
    /**
     * Automatic reads keep a source-confirmed terminal match exactly as it was stored. A fresh
     * terminal entry replaces a live one; a terminal entry missing from a successful response is
     * retained, so a temporary source omission cannot erase a finished result.
     */
    static List<Match> mergeTerminal(List<Match> cached,List<Match> fresh) {
        return mergeTerminal(cached,fresh,false);
    }
    /**
     * @param allowTerminalUpdate after a long recheck, a source-confirmed terminal entry is
     *        allowed to replace the stored one so a corrected final score/cancellation recovers.
     */
    static List<Match> mergeTerminal(List<Match> cached,List<Match> fresh,boolean allowTerminalUpdate) {
        Map<String,Match> locked=new java.util.LinkedHashMap<>();
        if(cached!=null)for(Match m:cached)if(m!=null&&RefreshPolicy.terminal(m))locked.put(m.id,m);
        List<Match> merged=new ArrayList<>();Set<String> seen=new HashSet<>();
        if(fresh!=null)for(Match m:fresh) {
            if(m==null)continue;Match use=locked.get(m.id);
            if(seen.add(m.id))merged.add(allowTerminalUpdate||(use!=null&&use.needsScoreRefresh()&&!m.needsScoreRefresh())?m:(use==null?m:use));
        }
        for(Match m:locked.values())if(seen.add(m.id))merged.add(m);
        return merged;
    }
    private static final class InstantNow {
        static LocalDate utcDay(long now){return java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneOffset.UTC).toLocalDate();}
    }
    public static String get(String url) throws Exception {
        return get(url,java.util.Collections.emptyMap());
    }
    static String get(String url,Map<String,String> headers) throws Exception {
        Request request=new Request(url,Map.copyOf(headers));
        return REQUESTS.execute(request,()->download(request.url,request.headers));
    }
    private static String download(String url,Map<String,String> headers) throws Exception {
        return Http.get(url,headers);
    }
    private File cacheFile(Competition c,LocalDate from,LocalDate to) {return cacheFile(c,from,to,"view_");}
    private File cacheFile(Competition c,LocalDate from,LocalDate to,String prefix) {
        File dir=new File(context.getCacheDir(),"scores-v1");
        if(!dir.exists()&&!dir.mkdirs())android.util.Log.w("MyScore","Cannot create cache directory");
        return new File(dir,prefix+c.id+"_"+from+"_"+to+".json");
    }
    private Batch load(Competition c,LocalDate from,LocalDate to) {return load(c,from,to,"view_");}
    private static int cacheSchema(Competition competition) {
        return switch(competition.id) {
            case "cs2" -> CS2_CACHE_SCHEMA;
            case NationalTeams.LEAGUE -> NationalTeams.SCHEDULE_SCHEMA;
            default -> 0;
        };
    }
    private Batch load(Competition c,LocalDate from,LocalDate to,String prefix) {
        Batch b=new Batch(c);
        File file=cacheFile(c,from,to,prefix);
        String cacheKey=file.getAbsolutePath();
        String raw=null;
        synchronized(CACHE_LOCK) {
            raw=HOT_CACHE.get(cacheKey);
            if(raw==null&&file.exists()) {
                try {
                    raw=new String(new AtomicFile(file).readFully(),StandardCharsets.UTF_8);
                    HOT_CACHE.put(cacheKey,raw);
                } catch(Exception e) {android.util.Log.w("MyScore","Ignoring unreadable score cache");}
            }
        }
        if(raw==null)return b;
        try {
            JSONObject root=new JSONObject(raw);
            b.fetched=root.optLong("fetched");b.error=root.optString("error");JSONArray a=root.optJSONArray("matches");
            // The CS2 list changed from Spirit-only to tier-one + Spirit; old view caches must be
            // ignored once so an empty Spirit day or a locked terminal match cannot hide tier-one.
            boolean reset=root.optInt("schema",0)<cacheSchema(c);
            if(reset){b.fetched=0;b.error="";}
            if(a!=null&&(!reset||NationalTeams.LEAGUE.equals(c.id)))for(int i=0;i<a.length();i++)if(a.optJSONObject(i)!=null)b.matches.add(Match.fromJson(a.optJSONObject(i)));
        } catch(Exception e) {
            synchronized(CACHE_LOCK){HOT_CACHE.remove(cacheKey);}
            android.util.Log.w("MyScore","Ignoring unreadable score cache");
        }
        return b;
    }
    private void save(Batch b,LocalDate from,LocalDate to) {save(b,from,to,"view_");}
    private void save(Batch b,LocalDate from,LocalDate to,String prefix) {
        String payload;
        try {
            JSONArray a=new JSONArray();for(Match m:b.matches)a.put(m.json());
            payload=new JSONObject().put("fetched",b.fetched).put("error",b.error).put("schema",cacheSchema(b.competition)).put("matches",a).toString();
        } catch(Exception e) {android.util.Log.w("MyScore","Cannot serialize score cache");return;}
        File target=cacheFile(b.competition,from,to,prefix);
        String cacheKey=target.getAbsolutePath();
        synchronized(CACHE_LOCK) {
            HOT_CACHE.put(cacheKey,payload);
            AtomicFile file=new AtomicFile(target);FileOutputStream out=null;
            try {
                out=file.startWrite();out.write(payload.getBytes(StandardCharsets.UTF_8));file.finishWrite(out);
            } catch(Exception e) {if(out!=null)file.failWrite(out);android.util.Log.w("MyScore","Cannot persist score cache");}
        }
        // Keep score cache bounded without holding CACHE_LOCK across directory scans.
        if(CACHE_WRITES.incrementAndGet()%32==1) {
            scheduleCacheCleanup(target.getParentFile(),14L*24*60*60_000,CACHE_LOCK,HOT_CACHE::remove);
        }
    }
}
