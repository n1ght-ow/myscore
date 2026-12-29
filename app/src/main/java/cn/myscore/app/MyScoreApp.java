package cn.myscore.app;

import android.app.Application;
import android.content.SharedPreferences;
import java.io.File;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/** Process-wide hooks for memory pressure and cloud subscription sync. */
public final class MyScoreApp extends Application {
    private final Executor trimWorker=Executors.newSingleThreadExecutor(r->{
        Thread t=new Thread(r,"myscore-cache-trim");
        t.setDaemon(true);
        return t;
    });
    @Override public void onCreate() {
        super.onCreate();
        Http.init(this);
        CloudPushSync.syncHttpRelay(this);
        Http.onNetworkChanged(() -> CloudPushSync.flushAsync(MyScoreApp.this));
        Thread cleanup=new Thread(this::removeLegacyData,"myscore-legacy-migration");
        cleanup.setDaemon(true);
        cleanup.setPriority(Thread.MIN_PRIORITY);
        cleanup.start();
        registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
            private int started;
            private boolean rotating;
            @Override public void onActivityStarted(android.app.Activity activity) {
                if(started++==0&&!rotating) {
                    CloudPushSync.pullIfStaleAsync(MyScoreApp.this);
                }
                rotating=false;
            }
            @Override public void onActivityStopped(android.app.Activity activity) {
                started=Math.max(0,started-1);
                if(started==0)rotating=activity.isChangingConfigurations();
            }
            @Override public void onActivityCreated(android.app.Activity activity,android.os.Bundle state) {}
            @Override public void onActivityResumed(android.app.Activity activity) {}
            @Override public void onActivityPaused(android.app.Activity activity) {}
            @Override public void onActivitySaveInstanceState(android.app.Activity activity,android.os.Bundle state) {}
            @Override public void onActivityDestroyed(android.app.Activity activity) {}
        });
    }
    private void removeLegacyData() {
        SharedPreferences settings=getSharedPreferences("data-migrations",MODE_PRIVATE);
        if(!settings.getBoolean("retired-lol",false)) {
            boolean removed=deleteLegacyCache("scores-v1","(?:view_|day_)lol_.*\\.json(?:\\.bak|\\.new)?")
                & deleteLegacyCache("teams-v1","lol_.*\\.json(?:\\.bak|\\.new)?")
                & deleteLegacyCache("details-v4","qq_lol_[0-9]+\\.json(?:\\.bak|\\.new)?")
                & deleteLegacyCache("watch-v1","bilibili\\.json(?:\\.bak|\\.new)?");
            if(removed)settings.edit().putBoolean("retired-lol",true).apply();
        }
    }
    private boolean deleteLegacyCache(String directory,String pattern) {
        File folder=new File(getCacheDir(),directory);
        if(!folder.exists())return true;
        File[] files=folder.listFiles((dir,name)->name.matches(pattern));
        if(files==null)return false;
        boolean removed=true;
        for(File file:files)if(file.isFile()&&!file.delete()&&file.exists())removed=false;
        return removed;
    }
    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        Logos.trimMemory(level);
        trimWorker.execute(()->{
            FootballProfiles.trimMemory(level);
            Repository.trimMemory(level);
            DetailRepository.trimMemory(level);
            TeamRepository.trimMemory(level);
            DomesticEsports.trimMemory(level);
            StandingsStore.trimMemory(level);
        });
    }
}
