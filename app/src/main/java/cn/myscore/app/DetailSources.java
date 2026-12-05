package cn.myscore.app;

import org.json.*;
import java.util.*;
import java.util.concurrent.*;

/** Read-only adapters for the exact event/session. No third-party proxy or API key. */
public final class DetailSources {
    private static final long F1_STATS_DEADLINE_MS=20_000L;
    private static final ExecutorService F1_WORKERS=Executors.newFixedThreadPool(4,r->{
        Thread t=new Thread(r,"myscore-f1-detail");
        t.setDaemon(true);
        return t;
    });
    private DetailSources(){}
    public static MatchDetail fetch(Match previous)throws Exception {
        Competition c=Competition.find(previous.league);if(c==null)throw new Exception("未知赛事");long now=System.currentTimeMillis();
        if(previous.id.startsWith("espn:")){
            String[] ids=previous.id.split(":");if(ids.length!=4||!ids[2].matches("[0-9]+")||!ids[3].matches("[0-9]+"))throw new Exception("比赛标识无效");
            if(c.id.equals("f1"))return f1(previous,ids,now);
            return DetailParsers.espn(new JSONObject(Repository.get("https://site.api.espn.com/apis/site/v2/sports/"+c.path+"/summary?event="+ids[2])),previous,now);
        }
        if(previous.id.startsWith("five:cs2:")){
            String id=previous.id.substring(9);if(!id.matches("csgo_mc_[0-9]+"))throw new Exception("比赛标识无效");
            JSONObject root=new JSONObject(Repository.get(DomesticEsports.FIVE+"matches/"+id+"/data"));
            Map<String,String[]> liveBouts=needsLiveBouts(root,previous)?DomesticEsports.liveBoutScores(id):Collections.emptyMap();
            return DetailParsers.five(root,previous,now,liveBouts);
        }
        throw new Exception("暂不支持该来源详情");
    }
    private static boolean needsLiveBouts(JSONObject root,Match previous) {
        if(previous!=null&&previous.live()) return true;
        JSONObject match=DetailParsers.obj(DetailParsers.obj(root,"data"),"match");
        if("1".equals(DetailParsers.obj(match,"global_state").optString("status"))) return true;
        JSONArray bouts=DetailParsers.arr(match,"bouts_state");
        for(int i=0;i<bouts.length();i++) {
            if("1".equals(DetailParsers.objAt(bouts,i).optString("status"))) return true;
        }
        return false;
    }
    static String https(String url){
        if(url==null||url.isBlank())return "";
        if(url.startsWith("//"))return "https:"+url;
        // Every allow-listed image host serves HTTPS; upgrading avoids a blocked cleartext load.
        if(url.startsWith("http://"))return "https://"+url.substring(7);
        return url;
    }
    private static MatchDetail f1(Match previous,String[] ids,long now)throws Exception {
        int year=previous.day()==null?Match.today(now).getYear():previous.day().getYear();JSONObject board=new JSONObject(Repository.get("https://site.api.espn.com/apis/site/v2/sports/racing/f1/scoreboard?dates="+year+"&limit=1000"));JSONObject event=null,session=null;
        JSONArray events=DetailParsers.arr(board,"events");for(int i=0;i<events.length();i++){JSONObject e=DetailParsers.objAt(events,i);if(e.optString("id").equals(ids[2])){event=e;JSONArray cs=DetailParsers.arr(e,"competitions");for(int j=0;j<cs.length();j++){JSONObject co=DetailParsers.objAt(cs,j);if(co.optString("id").equals(ids[3]))session=co;}}}
        if(event==null||session==null)throw new Exception("来源未找到该 F1 场次");
        JSONObject core=new JSONObject(Repository.get("https://sports.core.api.espn.com/v2/sports/racing/leagues/f1/events/"+ids[2]+"/competitions/"+ids[3]+"?lang=en&region=us"));if(!core.optString("id").equals(ids[3]))throw new Exception("F1 场次身份不匹配");
        JSONArray drivers=DetailParsers.arr(core,"competitors");Map<String,Future<JSONObject>> tasks=new LinkedHashMap<>();
        long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(F1_STATS_DEADLINE_MS);
        try{
            for(int i=0;i<drivers.length();i++){JSONObject driver=DetailParsers.objAt(drivers,i);String id=driver.optString("id");if(!id.matches("[0-9]+"))continue;tasks.put(id,F1_WORKERS.submit(()->new JSONObject(Repository.get("https://sports.core.api.espn.com/v2/sports/racing/leagues/f1/events/"+ids[2]+"/competitions/"+ids[3]+"/competitors/"+id+"/statistics?lang=en&region=us"))));}
            Map<String,JSONObject> statistics=new LinkedHashMap<>();int failures=0;
            for(Map.Entry<String,Future<JSONObject>> t:tasks.entrySet()){
                long remaining=deadline-System.nanoTime();
                try{
                    // A completed driver is still usable after another driver used up the budget.
                    statistics.put(t.getKey(),t.getValue().get(Math.max(0L,remaining),TimeUnit.NANOSECONDS));
                }catch(InterruptedException e){
                    Thread.currentThread().interrupt();
                    throw e;
                }catch(Exception e){
                    t.getValue().cancel(true);
                    failures++;
                }
            }
            MatchDetail d=DetailParsers.f1(event,session,core,statistics,previous,now);if(failures>0)d.warning=failures+" 位车手的统计暂未获取，空缺不代表 0。";return d;
        }finally{
            for(Future<JSONObject> task:tasks.values())if(!task.isDone())task.cancel(true);
        }
    }
}
