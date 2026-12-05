package cn.myscore.app;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.os.PersistableBundle;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;

/** Non-resident background refresh & finish-window push for single-match subscriptions. */
public final class CalendarJob extends JobService {
    private static final int ID=24701;
    private static final int ID_FINISH=24705;
    private static final String FINISH_AT="finish_at";
    private static final long FINISH_RESCHEDULE_TOLERANCE_MS=60_000L;
    private static final ExecutorService WORKER=Executors.newSingleThreadExecutor(r->{
        Thread t=new Thread(r,"myscore-calendar-job");
        t.setDaemon(true);
        return t;
    });
    private static final ExecutorService SCHEDULER=Executors.newSingleThreadExecutor(r->{
        Thread t=new Thread(r,"myscore-calendar-schedule");
        t.setDaemon(true);
        return t;
    });
    private final ConcurrentHashMap<Integer,Future<?>> tasks=new ConcurrentHashMap<>();

    static void scheduleAsync(Context context,Runnable onDone) {
        scheduleAsync(context,false,onDone);
    }

    private static void scheduleAsync(Context context,boolean finishedOneShot,Runnable onDone) {
        if(context==null) {
            if(onDone!=null)onDone.run();
            return;
        }
        Context app=context.getApplicationContext();
        Context target=app==null?context:app;
        SCHEDULER.execute(()->{
            try {
                applySchedule(target,finishedOneShot);
            } catch(RuntimeException ignored) {
            } finally {
                if(onDone!=null)onDone.run();
            }
        });
    }

    public static void schedule(Context context) {
        scheduleAsync(context,null);
    }

    private static void applySchedule(Context app,boolean finishedOneShot) {
        JobScheduler scheduler=app.getSystemService(JobScheduler.class);
        if(scheduler==null)return;
        CalendarSync calendar=new CalendarSync(app);
        if(!CalendarSync.permitted(app)||!calendar.hasSubscriptions()) {
            scheduler.cancel(ID);
            scheduler.cancel(ID_FINISH);
            return;
        }
        ComponentName component=new ComponentName(app,CalendarJob.class);
        if(scheduler.getPendingJob(ID)==null) {
            scheduler.schedule(new JobInfo.Builder(ID,component)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .setPeriodic(60*60_000L,15*60_000L)
                .build());
        }
        long now=System.currentTimeMillis();
        long finishDelay=nextFinishCheckDelay(calendar.subscriptions(),now);
        if(finishDelay<0) {
            scheduler.cancel(ID_FINISH);
        } else {
            JobInfo existing=scheduler.getPendingJob(ID_FINISH);
            long desiredAt=now+finishDelay;
            long existingAt=existing==null?0L:existing.getExtras().getLong(FINISH_AT,now+existing.getMinLatencyMillis());
            // A pending job can be waiting on connectivity. Do not keep pushing it back.
            if(shouldRescheduleFinish(existingAt,desiredAt,now,finishedOneShot)) {
                PersistableBundle extras=new PersistableBundle();
                extras.putLong(FINISH_AT,desiredAt);
                scheduler.schedule(new JobInfo.Builder(ID_FINISH,component)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true)
                    .setExtras(extras)
                    .setMinimumLatency(finishDelay)
                    .setBackoffCriteria(60_000L,JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                    .build());
            }
        }
    }

    static boolean shouldRescheduleFinish(long existingAt,long desiredAt,long now,boolean finishedOneShot) {
        if(finishedOneShot||existingAt==0L)return true;
        return existingAt>now&&Math.abs(existingAt-desiredAt)>=FINISH_RESCHEDULE_TOLERANCE_MS;
    }

    static long nextFinishCheckDelay(List<Match> subscriptions,long now) {
        if(subscriptions==null||subscriptions.isEmpty())return -1L;
        long best=Long.MAX_VALUE;
        for(Match m:subscriptions) {
            if(m==null||m.finalised()||m.cancelled())continue;
            long candidate;
            if(m.start<=0) {
                candidate=m.live()?8*60_000L:45*60_000L;
            } else {
                long expectedEnd=m.start+expectedFinishOffsetMs(m);
                if(now<expectedEnd)candidate=Math.max(2*60_000L,expectedEnd-now);
                else if(now-expectedEnd<3*3600_000L)candidate=8*60_000L;
                else if(now-expectedEnd<12*3600_000L)candidate=20*60_000L;
                else candidate=45*60_000L;
            }
            if(candidate<best)best=candidate;
        }
        return best==Long.MAX_VALUE?-1L:best;
    }

    static long expectedFinishOffsetMs(Match m) {
        return switch(m.group) {
            case "足球" -> 105*60_000L;
            case "NBA" -> 130*60_000L;
            case "NFL" -> 180*60_000L;
            case "F1" -> shortF1Session(m)?65*60_000L:100*60_000L;
            case "CS2" -> esportsFinishOffsetMs(m);
            default -> 120*60_000L;
        };
    }

    private static boolean shortF1Session(Match m) {
        String text=(m.title+" "+m.detail+" "+m.status).toLowerCase(Locale.ROOT);
        return text.contains("练习")||text.contains("排位")||text.contains("冲刺")
            ||text.contains("practice")||text.contains("qualifying")||text.contains("sprint");
    }

    private static long esportsFinishOffsetMs(Match m) {
        String text=(m.detail+" "+m.status+" "+m.title+" "+m.event).toUpperCase(Locale.ROOT);
        if(text.contains("BO1"))return 45*60_000L;
        if(text.contains("BO5"))return 165*60_000L;
        return 95*60_000L;
    }

    @Override public boolean onStartJob(JobParameters params) {
        Context app=getApplicationContext();
        int jobId=params.getJobId();
        FutureTask<Void>[] holder=new FutureTask[1];
        FutureTask<Void> task=new FutureTask<>(()-> {
            boolean retry=false;
            try {
                Http.init(app);
                CalendarSync calendar=new CalendarSync(app);
                if(!CalendarSync.permitted(app)||!calendar.hasSubscriptions()) {
                    return;
                }
                CalendarSync.Result result=calendar.sync(Collections.emptyList(),System.currentTimeMillis());
                retry=result.failed>0;
            } catch(RuntimeException e) {retry=true;}
            finally {
                boolean needsRetry=retry;
                getMainExecutor().execute(()->{
                    if(!tasks.remove(jobId,holder[0]))return;
                    jobFinished(params,needsRetry);
                    if(!needsRetry)scheduleAsync(app,jobId==ID_FINISH,null);
                });
            }
        },null);
        holder[0]=task;
        Future<?> previous=tasks.put(jobId,task);
        if(previous!=null)previous.cancel(true);
        WORKER.execute(task);
        return true;
    }
    @Override public boolean onStopJob(JobParameters params) {
        Future<?> running=tasks.remove(params.getJobId());
        if(running!=null)running.cancel(true);
        return true;
    }
}
