package cn.myscore.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.ContentObserver;
import android.os.Handler;
import android.os.Looper;
import android.provider.CalendarContract;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** One coalesced background writer for the exact source matches the app has already read. */
final class CalendarUpdates {
    private static final long OBSERVER_DEBOUNCE_MS=800L;
    private static final long RESUME_RECOVERY_COOLDOWN_MS=15_000L;
    private static final ExecutorService WORKER=Executors.newSingleThreadExecutor(r->{Thread thread=new Thread(r,"myscore-calendar-updates");thread.setDaemon(true);return thread;});
    private static final Map<String,Match> PENDING=new LinkedHashMap<>();
    private static final Map<String,String> CHECKED_ORPHANS=new HashMap<>();
    private static boolean running;
    private static boolean recoverPending;
    private static boolean recoveredOnce;
    private static long lastRecoveryAt;
    private static ContentObserver observer;
    private static final Handler MAIN=new Handler(Looper.getMainLooper());
    private static Runnable calendarChanged;
    /** Called on explicit start or after permission grant; always registers observer and runs recovery. */
    static void start(Context context) {
        startInternal(context,true);
    }
    /** Called on foreground/resume; avoids repeating local recovery within the cooldown window. */
    static void startIfNeeded(Context context) {
        startInternal(context,false);
    }
    private static void startInternal(Context context,boolean forceRecovery) {
        if(context==null||!CalendarSync.permitted(context))return;
        Context resolved=context.getApplicationContext();
        Context app=resolved==null?context:resolved;
        boolean newlyRegistered=false;
        synchronized(PENDING) {
            if(observer==null) {
                calendarChanged=()->recover(app);
                ContentObserver candidate=new ContentObserver(MAIN) {
                    @Override public void onChange(boolean selfChange) {
                        MAIN.removeCallbacks(calendarChanged);
                        MAIN.postDelayed(calendarChanged,OBSERVER_DEBOUNCE_MS);
                    }
                };
                try {
                    app.getContentResolver().registerContentObserver(CalendarContract.Events.CONTENT_URI,true,candidate);
                    app.getContentResolver().registerContentObserver(CalendarContract.Reminders.CONTENT_URI,true,candidate);
                    observer=candidate;
                    newlyRegistered=true;
                } catch(RuntimeException e) {
                    try {app.getContentResolver().unregisterContentObserver(candidate);} catch(RuntimeException ignored) {}
                    android.util.Log.w("MyScore","Calendar observer unavailable",e);
                }
            }
            if(!forceRecovery&&!newlyRegistered&&recoveredOnce
                &&!shouldRecoverOnResume(lastRecoveryAt,android.os.SystemClock.uptimeMillis(),RESUME_RECOVERY_COOLDOWN_MS)) {
                return;
            }
        }
        recover(app);
    }
    /** Unregisters provider observer when the app moves to background to avoid background wakeups/reads. */
    static void stop(Context context) {
        Context app=context==null?null:context.getApplicationContext();
        ContentObserver active;
        Runnable callback;
        synchronized(PENDING) {
            active=observer;
            callback=calendarChanged;
            observer=null;
        }
        if(callback!=null)MAIN.removeCallbacks(callback);
        if(active!=null&&app!=null) {
            try {app.getContentResolver().unregisterContentObserver(active);}
            catch(RuntimeException ignored) {}
        }
    }
    static boolean shouldRecoverOnResume(long lastRecoveryAtMs,long nowMs,long cooldownMs) {
        if(lastRecoveryAtMs<=0)return true;
        long elapsed=nowMs-lastRecoveryAtMs;
        return elapsed<0||elapsed>=cooldownMs;
    }
    private static void recover(Context app) {
        synchronized(PENDING) {
            recoverPending=true;
            if(running)return;running=true;WORKER.execute(()->drain(app));
        }
    }
    static void observe(Context context,List<Match> matches) {
        if(matches==null||matches.isEmpty()||!CalendarSync.permitted(context))return;
        Context app=context.getApplicationContext();SharedPreferences links=app.getSharedPreferences("calendar-links",0);
        synchronized(PENDING) {
            boolean skipOrphans=observer!=null&&recoveredOnce;
            for(Match match:matches) {
                if(match==null||match.id.isBlank())continue;
                Match previous=null;
                try{String record=links.getString("record:"+match.id,"");if(!record.isBlank())previous=Match.fromJson(new org.json.JSONObject(record));}catch(Exception ignored){}
                boolean linked=links.contains("match:"+match.id);
                if(linked) {
                    CHECKED_ORPHANS.remove(match.id);
                    if(previous!=null&&(previous.updated>match.updated||(!match.finalised()&&!match.cancelled()&&signature(previous).equals(signature(match)))))continue;
                } else {
                    // Once local recovery has scanned all app-owned events and the observer is live,
                    // unsubscribed matches cannot have unlinked owned events without an observer trigger.
                    if(skipOrphans)continue;
                    if(signature(match).equals(CHECKED_ORPHANS.get(match.id)))continue;
                    CHECKED_ORPHANS.put(match.id,signature(match));
                }
                Match queued=PENDING.get(match.id);if(queued!=null&&queued.updated>match.updated)continue;
                try{PENDING.put(match.id,Match.fromJson(match.json()));}catch(RuntimeException ignored){}
            }
            if(CHECKED_ORPHANS.size()>2000)CHECKED_ORPHANS.clear();
            if(running||PENDING.isEmpty())return;running=true;
            WORKER.execute(()->drain(app));
        }
    }
    private static void drain(Context app) {
        for(;;) {
            List<Match> batch;
            boolean local;
            synchronized(PENDING){if(PENDING.isEmpty()&&!recoverPending){running=false;return;}local=recoverPending;recoverPending=false;batch=new ArrayList<>(PENDING.values());PENDING.clear();}
            try {
                CalendarSync sync=new CalendarSync(app);
                if(local){
                    long started=android.os.SystemClock.uptimeMillis();
                    CalendarSync.Result result=sync.recoverLocal();
                    if(result.failed==0) {
                        synchronized(PENDING){recoveredOnce=true;lastRecoveryAt=android.os.SystemClock.uptimeMillis();}
                    }
                    if(result.inserted+result.cancelled>0)CalendarJob.schedule(app);
                    if(result.inserted+result.updated+result.cancelled>0)CalendarCloudSync.refreshAsync(app);
                    android.util.Log.i("MyScorePerf","calendar local recovery in "+(android.os.SystemClock.uptimeMillis()-started)+"ms links="+result.inserted+" reminders="+result.updated+" failed="+result.failed);
                    if(result.failed>0)android.util.Log.w("MyScore","Calendar recovery incomplete: "+result.error);
                }
                if(batch.isEmpty())continue;
                CalendarSync.Result result=sync.syncKnown(batch,System.currentTimeMillis());
                if(result.updated+result.completed+result.cancelled>0){CalendarJob.schedule(app);CalendarCloudSync.refreshAsync(app);}
                if(result.failed>0){synchronized(PENDING){for(Match m:batch)CHECKED_ORPHANS.remove(m.id);}android.util.Log.w("MyScore","Calendar source update incomplete: "+result.message());}
            }catch(RuntimeException e){synchronized(PENDING){for(Match m:batch)CHECKED_ORPHANS.remove(m.id);}android.util.Log.w("MyScore","Calendar source update failed",e);}
        }
    }
    private static String signature(Match m){return m.start+"|"+m.timeConfirmed+"|"+m.state+"|"+m.displayTitle();}
    static void awaitIdle()throws Exception {WORKER.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);}
}
