package cn.myscore.app;

import org.json.JSONArray;
import org.json.JSONObject;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Public website feeds; no login, SDK, API key, or third-party relay. */
public final class DomesticEsports {
    public static final String FIVE="https://esports-data.5eplaycdn.com/v1/api/csgo/";
    // Major (1), S+ (7) and S (2) are tier one; A/B/C, qualifiers and showmatches are not.
    static final String TIER_ONE="https://app.5eplay.com/api/tournament/session_list?game_type=1&game_status=0&grades=1%2C2%2C7&limit=100";
    static final String CURRENT_SESSIONS="https://app.5eplay.com/api/tournament/session_list?game_type=1&game_status=1&grades=&limit=100";
    static final int MAX_TIER_PAGES=8;
    private static final long TIER_CACHE_MS=20_000L;
    private static final long LIVE_CACHE_MS=8_000L;
    private static final int FEED_CACHE_LIMIT=32;
    private record CachedFeed(String body,long fetched,long epoch){}
    private static final Object FEED_CACHE_LOCK=new Object();
    private static final Map<String,CachedFeed> FEED_CACHE=new LinkedHashMap<String,CachedFeed>(FEED_CACHE_LIMIT,0.75f,true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String,CachedFeed> eldest) {return size()>FEED_CACHE_LIMIT;}
    };
    private static final ExecutorService WORKERS=Executors.newFixedThreadPool(8,r->{
        Thread t=new Thread(r,"myscore-esports");
        t.setDaemon(true);
        return t;
    });
    interface Source {String get(String url) throws Exception;}
    private static JSONObject obj(JSONObject o,String k){JSONObject v=o.optJSONObject(k);return v==null?new JSONObject():v;}
    private static JSONArray arr(JSONObject o,String k){JSONArray v=o.optJSONArray(k);return v==null?new JSONArray():v;}
    private static String score(JSONObject o,String k){return o.isNull(k)?"":o.optString(k).trim();}
    private static long seconds(String s){try{return Long.parseLong(s)*1000;}catch(RuntimeException e){return 0;}}
    static String cachedGet(String url,boolean force) throws Exception {
        return cachedGet(url,force,Repository::get);
    }
    static String cachedGet(String url,boolean force,Source source) throws Exception {
        long ttl=url.contains("game_status=1")?LIVE_CACHE_MS:TIER_CACHE_MS;
        long now=System.currentTimeMillis();
        long epoch=Http.epoch();
        if(!force) {
            synchronized(FEED_CACHE_LOCK) {
                CachedFeed cached=FEED_CACHE.get(url);
                if(cached!=null && cached.epoch==epoch && now-cached.fetched>=0 && now-cached.fetched<ttl) {
                    return cached.body;
                }
            }
        }
        String body=source.get(url);
        synchronized(FEED_CACHE_LOCK) {
            FEED_CACHE.put(url,new CachedFeed(body,System.currentTimeMillis(),epoch));
        }
        return body;
    }
    static void clearCacheForTests() {
        synchronized(FEED_CACHE_LOCK) {FEED_CACHE.clear();}
    }
    static void trimMemory(int level) {
        if(level>=android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE
            || level==android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
            || level==android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
            || level==android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            synchronized(FEED_CACHE_LOCK) {FEED_CACHE.clear();}
        }
    }
    static boolean isTierOne(String grade,String label){
        return "1".equals(grade)||"2".equals(grade)||"7".equals(grade)
            ||"Major".equals(label)||"S+赛事".equals(label)||"S级赛事".equals(label);
    }
    static boolean tierOne(JSONObject row){
        JSONObject mc=obj(row,"mc_info"),tt=obj(row,"tt_info");
        return isTierOne(DetailParsers.text(tt,"grade",DetailParsers.text(mc,"grade")),DetailParsers.text(tt,"grade_label"));
    }
    static String teamName(JSONObject team){
        String name=DetailParsers.text(team,"disp_name").trim();
        return name.isEmpty()||name.equalsIgnoreCase("TBD")||name.equals("待定")?"对阵待定":name;
    }
    static String crest(JSONObject team){
        String url=DetailSources.https(DetailParsers.text(team,"logo"));
        return url.endsWith("/null.png")?"":url;
    }
    static boolean spiritMatch(Match match){
        if(match==null)return false;
        if(!match.homeId.isEmpty()||!match.awayId.isEmpty()) {
            return "csgo_tm_7020".equals(match.homeId)||"csgo_tm_7020".equals(match.awayId);
        }
        return "SPIRIT".equals(BilibiliVods.cs2Team(match.home))||"SPIRIT".equals(BilibiliVods.cs2Team(match.away));
    }
    static String rankTag(JSONObject team) {
        String rank = DetailParsers.text(team, "rank").trim();
        if (!rank.matches("[1-9][0-9]*")) {
            rank = DetailParsers.text(obj(team, "v_rank"), "rank").trim();
        }
        return rank.matches("[1-9][0-9]*") ? "#" + rank : "";
    }
    private static String mapScore(JSONObject map,boolean confirmed,boolean home) {
        if(!confirmed) return score(map,home?"t1_score":"t2_score");
        JSONObject stats=obj(map,home?"t1_stats":"t2_stats");
        String value=score(stats,"all_score");
        if(value.isEmpty()) value=score(stats,"quick_score");
        return value;
    }
    static String liveMapStatus(String boutNum,String mapName,String hs,String as) {
        String cleanMap=mapName==null?"":mapName.trim();
        if(cleanMap.isEmpty()||cleanMap.equalsIgnoreCase("TBD")||cleanMap.equals("待定")) return "";
        String cleanNum=boutNum==null?"":boutNum.trim();
        String prefix=cleanNum.matches("[1-9][0-9]*")?"M"+cleanNum+" ":"";
        if(!hs.isEmpty()&&!as.isEmpty()) return prefix+cleanMap+" "+hs+":"+as;
        return prefix+cleanMap;
    }
    private static Match fiveBase(JSONObject mc,JSONObject tournament,long fetched) {
        Match m=new Match();m.id="five:cs2:"+mc.optString("id");m.league="cs2";m.group="CS2";m.source="5EPlay";m.updated=fetched;
        JSONObject home=obj(mc,"t1_info"),away=obj(mc,"t2_info");
        m.home=teamName(home);m.away=teamName(away);
        m.homeId=DetailParsers.text(home,"id");m.awayId=DetailParsers.text(away,"id");
        m.homeLogo=crest(home);m.awayLogo=crest(away);
        m.homeRecord=rankTag(home);m.awayRecord=rankTag(away);
        // The live feed uses ts for the scheduled start; the team feed may only carry plan_ts.
        m.start=seconds(mc.optString("ts"));if(m.start==0)m.start=seconds(mc.optString("plan_ts"));m.timeConfirmed=m.start>0;
        m.event=DetailParsers.text(tournament,"disp_name").trim();
        m.eventId=DetailParsers.text(tournament,"id");
        m.tierOne=isTierOne(DetailParsers.text(tournament,"grade",DetailParsers.text(mc,"grade")),DetailParsers.text(tournament,"grade_label"));
        String format=DetailParsers.text(mc,"format"),stage=DetailParsers.text(mc,"tt_stage_desc"),detail=m.event;
        if(!format.isEmpty())detail+=(detail.isEmpty()?"":" · ")+"BO"+format;
        if(!stage.isEmpty())detail+=(detail.isEmpty()?"":" · ")+stage;
        m.detail=detail;m.url="https://www.5eplay.com/";return m;
    }
    public static boolean spirit(JSONObject first,JSONObject second){return first.optString("id").equals("csgo_tm_7020")||second.optString("id").equals("csgo_tm_7020");}
    /** Any 5EPlay match may be opened from the main list or from a team page. */
    public static Match fiveMatch(JSONObject match,long fetched,boolean confirmed) throws Exception {
        JSONObject mc=obj(match,"mc_info");
        Match m=fiveBase(mc,obj(match,"tt_info"),fetched);JSONObject state=obj(match,confirmed?"global_state":"state");
        m.state=switch(state.optString("status")){case "0"->"scheduled";case "1"->"live";case "2"->"final";default->"unknown";};m.status=Rules.stateLabel(m.state);
        if(!m.scheduled()){m.homeScore=score(state,"t1_score");m.awayScore=score(state,"t2_score");}
        JSONArray maps=arr(confirmed?match:state,confirmed?"bouts_state":"bout_states");
        for(int i=0;i<maps.length();i++) {
            JSONObject map=maps.optJSONObject(i);if(map==null)continue;
            String mapStatus=map.optString("status");
            String boutNum=map.optString("bout_num").trim();
            String mapName=map.optString("map_name").trim();
            if("2".equals(mapStatus)) {
                String text="第 "+boutNum+" 图 · "+mapName;
                if(!confirmed && !score(map,"t1_score").isEmpty() && !score(map,"t2_score").isEmpty())text+=" · "+score(map,"t1_score")+" : "+score(map,"t2_score");
                String winner=map.optString("result");text+=winner.equals("t1")?" · "+m.home+" 获胜":winner.equals("t2")?" · "+m.away+" 获胜":" · 已结束";m.results.add(text);
            } else if("1".equals(mapStatus)) {
                String hs=mapScore(map,confirmed,true),as=mapScore(map,confirmed,false);
                if(!mapName.isEmpty()) {
                    String text="第 "+boutNum+" 图 · "+mapName;
                    if(!hs.isEmpty()&&!as.isEmpty()) text+=" · "+hs+" : "+as;
                    text+=" · 进行中";
                    m.results.add(text);
                }
                if(m.live()) {
                    String liveLabel=liveMapStatus(boutNum,mapName,hs,as);
                    if(!liveLabel.isEmpty()) m.status=liveLabel;
                }
            }
        }
        return m;
    }
    static Match tierOneMatch(JSONObject row,long fetched) throws Exception {
        if(!tierOne(row))return null;
        JSONObject mc=obj(row,"mc_info");String id=mc.optString("id");
        if(!id.matches("csgo_mc_[0-9]+"))return null;
        return fiveMatch(row,fetched,false);
    }
    public static List<Match> tierOneMatches(LocalDate from,LocalDate to,long now) throws Exception {
        return tierOneMatches(from,to,now,false);
    }
    static List<Match> tierOneMatches(LocalDate from,LocalDate to,long now,boolean force) throws Exception {
        return tierOneMatches(from,to,now,url->cachedGet(url,force));
    }
    static List<Match> tierOneMatches(LocalDate from,LocalDate to,long now,Source source) throws Exception {
        if(to.isBefore(from))to=from;
        long fromStart=from.atStartOfDay(Match.ZONE).toInstant().toEpochMilli();
        long toEnd=to.plusDays(1).atStartOfDay(Match.ZONE).toInstant().toEpochMilli()-1;
        Map<String,Match> all=new LinkedHashMap<>();
        for(int page=1;page<=MAX_TIER_PAGES;page++) {
            if(Thread.currentThread().isInterrupted())throw new InterruptedException();
            JSONObject root=new JSONObject(source.get(TIER_ONE+"&page="+page));
            if(!root.optBoolean("success"))throw new Exception("5EPlay 一线赛程读取失败");
            JSONArray rows=obj(root,"data").optJSONArray("matches");
            if(rows==null)throw new Exception("5EPlay 一线赛程格式变化");
            if(rows.length()==0)break;
            long oldest=Long.MAX_VALUE;
            for(int i=0;i<rows.length();i++) {
                JSONObject row=rows.optJSONObject(i);if(row==null)continue;
                JSONObject mc=obj(row,"mc_info");
                long start=seconds(mc.optString("ts"));if(start==0)start=seconds(mc.optString("plan_ts"));
                if(start>0)oldest=Math.min(oldest,start);
                if(start<fromStart||start>toEnd)continue;
                Match m=tierOneMatch(row,now);if(m!=null)all.putIfAbsent(m.id,m);
            }
            // The list is newest-first. Once a page reaches before the requested day, later pages
            // cannot contain it; a short page is the end of the feed.
            if(oldest==Long.MAX_VALUE)throw new Exception("5EPlay 一线赛程缺少开赛时间");
            if(oldest<fromStart||rows.length()<100)break;
            if(page==MAX_TIER_PAGES)throw new Exception("CS2 一线赛事仅提供最近约 1 年");
        }
        return new ArrayList<>(all.values());
    }
    static List<Match> merge(List<Match> spirit,List<Match> tierOne) {
        Map<String,Match> all=new LinkedHashMap<>();
        if(spirit!=null)for(Match m:spirit)if(m!=null)all.put(m.id,m);
        // Keep the team-feed version of a duplicate so its home/opponent orientation stays stable.
        if(tierOne!=null)for(Match m:tierOne)if(m!=null)all.putIfAbsent(m.id,m);
        return new ArrayList<>(all.values());
    }
    static List<Match> mergeLive(List<Match> base,List<Match> live) {
        Map<String,Match> all=new LinkedHashMap<>();
        if(base!=null)for(Match m:base)if(m!=null)all.put(m.id,m);
        if(live!=null) {
            for(Match m:live) {
                if(m==null)continue;
                Match existing=all.get(m.id);
                if(existing!=null) {
                    if(existing.tierOne) m.tierOne=true;
                    if(existing.finalised()&&!m.finalised()) continue;
                }
                all.put(m.id,m);
            }
        }
        return new ArrayList<>(all.values());
    }
    public static List<Match> cs2(LocalDate from,LocalDate to,long now) throws Exception {
        return cs2(from,to,now,false);
    }
    /** Flat parallel submission prevents nested pool starvation inside WORKERS. */
    public static List<Match> cs2(LocalDate from,LocalDate to,long now,boolean force) throws Exception {
        return cs2Schedule(from,to,now,force).matches();
    }

    record Schedule(List<Match> matches, boolean incomplete) {}

    static Schedule cs2Schedule(LocalDate from,LocalDate to,long now,boolean force) throws Exception {
        Future<List<Match>> spiritFutureTask=WORKERS.submit(()->spiritPages("future",from,now));
        Future<List<Match>> spiritPastTask=WORKERS.submit(()->spiritPages("past",from,now));
        Future<List<Match>> liveTask=WORKERS.submit(()->liveSessions(now,force));
        Future<List<Match>> tierTask=WORKERS.submit(()->tierOneMatches(from,to,now,force));
        try {
            List<Match> spiritMatches=new ArrayList<>();
            boolean spiritOk=false;
            Exception failure=null;
            try {
                spiritMatches.addAll(awaitTask(spiritFutureTask));
                spiritOk=true;
            } catch(Exception e) {
                if(e instanceof InterruptedException) throw e;
                failure=e;
            }
            try {
                spiritMatches.addAll(awaitTask(spiritPastTask));
                spiritOk=true;
            } catch(Exception e) {
                if(e instanceof InterruptedException) throw e;
                if(failure==null) failure=e;
            }
            List<Match> tierMatches=null;
            try {
                tierMatches=awaitTask(tierTask);
            } catch(Exception e) {
                if(e instanceof InterruptedException) throw e;
                if(failure==null) failure=e;
            }
            boolean scheduleIncomplete=failure!=null;
            List<Match> liveMatches=null;
            try {
                liveMatches=awaitTask(liveTask);
            } catch(Exception e) {
                if(e instanceof InterruptedException) throw e;
                if(failure==null) failure=e;
            }
            if(!spiritOk && tierMatches==null && liveMatches==null) {
                throw failure!=null?failure:new Exception("CS2 赛程读取失败");
            }
            boolean liveIncomplete=liveMatches==null&&!Match.today(now).isBefore(from)&&!Match.today(now).isAfter(to);
            return new Schedule(mergeLive(merge(spiritOk?spiritMatches:null,tierMatches),liveMatches),
                scheduleIncomplete||liveIncomplete);
        } finally {
            if(!spiritFutureTask.isDone())spiritFutureTask.cancel(true);
            if(!spiritPastTask.isDone())spiritPastTask.cancel(true);
            if(!liveTask.isDone())liveTask.cancel(true);
            if(!tierTask.isDone())tierTask.cancel(true);
        }
    }
    private static <T> T awaitTask(Future<T> task) throws Exception {
        try{return task.get();}catch(ExecutionException e){throw unwrap(e);}
    }
    private static Exception unwrap(ExecutionException e) throws InterruptedException {
        Throwable c=e.getCause();
        if(c instanceof InterruptedException ie)throw ie;
        if(c instanceof Exception ex)return ex;
        return new RuntimeException(c);
    }
    public static List<Match> history(JSONObject root,long fetched) throws Exception {
        if(!root.optBoolean("success"))throw new Exception("5EPlay 战队赛程返回失败");
        JSONObject data=obj(root,"data"),items=obj(data,"items");if(items.optJSONArray("matches")==null)throw new Exception("5EPlay 战队赛程格式变化");
        List<Match> all=new ArrayList<>();JSONArray rows=arr(items,"matches");
        for(int i=0;i<rows.length();i++) {
            JSONObject row=rows.optJSONObject(i);if(row==null)continue;JSONObject mc=obj(row,"mc_info"),home=obj(mc,"home_info"),away=obj(mc,"opponent_info");
            if(!spirit(home,away))continue;
            Match m=fiveBase(mc,obj(row,"tt_info"),fetched);m.home=teamName(home);m.away=teamName(away);m.start=seconds(mc.optString("ts"));if(m.start==0)m.start=seconds(mc.optString("plan_ts"));m.timeConfirmed=m.start>0;
            m.homeId=DetailParsers.text(home,"id");m.awayId=DetailParsers.text(away,"id");m.homeLogo=crest(home);m.awayLogo=crest(away);
            m.homeRecord=rankTag(home);m.awayRecord=rankTag(away);
            m.state=switch(mc.optString("status")){case "past"->"final";case "future","upcoming"->"scheduled";case "live"->"live";default->"unknown";};m.status=Rules.stateLabel(m.state);
            // History is in home/opponent coordinates, not t1/t2 coordinates.
            if(!m.scheduled()){m.homeScore=score(mc,"home_score");m.awayScore=score(mc,"opponent_score");}
            all.add(m);
        }
        return all;
    }
    public static List<Match> spirit(LocalDate from,long now) throws Exception {
        Map<String,Match> all=new LinkedHashMap<>();
        Future<List<Match>> futureTask=WORKERS.submit(()->spiritPages("future",from,now));
        Future<List<Match>> pastTask=WORKERS.submit(()->spiritPages("past",from,now));
        Future<List<Match>> liveTask=WORKERS.submit(()->liveSessions(now,false,true));
        try {
            for(Match m:awaitTask(futureTask))all.put(m.id,m);
            for(Match m:awaitTask(pastTask))all.put(m.id,m);
            for(Match m:awaitTask(liveTask))all.put(m.id,m);
        } finally {
            if(!futureTask.isDone())futureTask.cancel(true);
            if(!pastTask.isDone())pastTask.cancel(true);
            if(!liveTask.isDone())liveTask.cancel(true);
        }
        return new ArrayList<>(all.values());
    }
    private static List<Match> spiritPages(String status,LocalDate from,long now) throws Exception {
        List<Match> collected=new ArrayList<>();
        for(int page=1;page<=5;page++) {
            if(Thread.currentThread().isInterrupted())throw new InterruptedException();
            JSONObject root=new JSONObject(Repository.get(FIVE+"team/matches_v1/csgo_tm_7020?page="+page+"&limit=30&status="+status));
            List<Match> parsed=history(root,now);collected.addAll(parsed);
            int pages=obj(root,"data").optInt("total_page");
            boolean reachedOld=parsed.stream().anyMatch(m->m.day()!=null&&m.day().isBefore(from));
            if(page>=pages || (status.equals("past")&&reachedOld))break;
            if(page==5)throw new Exception("Spirit 战队赛程超过分页上限");
        }
        return collected;
    }
    static List<Match> liveMatches(long now,boolean force) throws Exception {
        return liveSessions(now,force,false);
    }
    private static List<Match> liveSessions(long now,boolean force) throws Exception {
        return liveSessions(now,force,false);
    }
    private static List<Match> liveSessions(long now,boolean force,boolean spiritOnly) throws Exception {
        return liveSessions(now,url->cachedGet(url,force),spiritOnly,true);
    }
    static List<Match> liveSessions(long now,Source source,boolean spiritOnly,boolean enrichSpirit) throws Exception {
        Map<String,Match> current=new LinkedHashMap<>();
        boolean foundSpirit=false;
        for(int page=1;page<=2&&(!spiritOnly||!foundSpirit);page++) {
            if(Thread.currentThread().isInterrupted())throw new InterruptedException();
            JSONObject root=new JSONObject(source.get(CURRENT_SESSIONS+"&page="+page));
            if(!root.optBoolean("success") || obj(root,"data").optJSONArray("matches")==null)throw new Exception("5EPlay 当前赛程读取失败");
            JSONArray rows=arr(obj(root,"data"),"matches");
            for(int i=0;i<rows.length();i++) {
                JSONObject row=rows.optJSONObject(i);if(row==null)continue;
                JSONObject mc=obj(row,"mc_info");
                boolean isSpirit=spirit(obj(mc,"t1_info"),obj(mc,"t2_info"));
                if(spiritOnly?!isSpirit:(!isSpirit&&!tierOne(row))) continue;
                String id=mc.optString("id");if(!id.matches("csgo_mc_[0-9]+"))continue;
                Match m=fiveMatch(row,now,false);
                if(isSpirit && m.live() && enrichSpirit) {
                    try {
                        JSONObject detail=new JSONObject(Repository.get(FIVE+"matches/"+id+"/data"));
                        if(detail.optBoolean("success")) {
                            Match authoritative=fiveMatch(obj(obj(detail,"data"),"match"),now,true);
                            if(authoritative.id.equals(m.id)) {
                                if(authoritative.home.equals(m.home)&&authoritative.away.equals(m.away)) {
                                    if(!m.results.isEmpty()) {authoritative.results.clear();authoritative.results.addAll(m.results);}
                                    if(authoritative.live()&&authoritative.status.equals(Rules.stateLabel("live"))&&!m.status.isBlank()) {
                                        authoritative.status=m.status;
                                    }
                                }
                                m=authoritative;
                            }
                        }
                    } catch(InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw e;
                    } catch(Exception ignored) {
                        // Keep the live session_list snapshot if per-match detail is briefly unavailable.
                    }
                    foundSpirit=true;
                }
                current.put(m.id,m);
            }
            if(rows.length()<100)break;
        }
        return new ArrayList<>(current.values());
    }
    /** Best-effort live map scores from the cached CURRENT_SESSIONS feed for a single match. */
    static Map<String,String[]> liveBoutScores(String matchId) {
        if(matchId==null||!matchId.matches("csgo_mc_[0-9]+")) return Collections.emptyMap();
        try {
            return extractLiveBoutScores(new JSONObject(cachedGet(CURRENT_SESSIONS+"&page=1",false)),matchId);
        } catch(Exception ignored) {
            return Collections.emptyMap();
        }
    }
    static Map<String,String[]> extractLiveBoutScores(JSONObject root,String matchId) {
        if(root==null||!root.optBoolean("success")||matchId==null) return Collections.emptyMap();
        JSONArray rows=arr(obj(root,"data"),"matches");
        for(int i=0;i<rows.length();i++) {
            JSONObject row=rows.optJSONObject(i);if(row==null)continue;
            if(!matchId.equals(obj(row,"mc_info").optString("id"))) continue;
            JSONArray maps=arr(obj(row,"state"),"bout_states");
            Map<String,String[]> scores=new LinkedHashMap<>();
            for(int j=0;j<maps.length();j++) {
                JSONObject map=maps.optJSONObject(j);if(map==null)continue;
                String hs=score(map,"t1_score"),as=score(map,"t2_score");
                if(hs.isEmpty()||as.isEmpty()) continue;
                String[] pair=new String[]{hs,as};
                String num=map.optString("bout_num").trim();
                String name=map.optString("map_name").trim().toLowerCase(Locale.ROOT);
                if(!num.isEmpty()) scores.put("num:"+num,pair);
                if(!name.isEmpty()) scores.put("map:"+name,pair);
            }
            return scores;
        }
        return Collections.emptyMap();
    }
}
