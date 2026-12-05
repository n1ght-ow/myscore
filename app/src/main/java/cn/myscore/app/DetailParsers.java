package cn.myscore.app;

import org.json.*;
import java.util.*;

/** Each adapter maps native source fields; unavailable values stay unavailable. */
public final class DetailParsers {
    private DetailParsers(){}
    static JSONObject obj(JSONObject o,String k){JSONObject r=o.optJSONObject(k);return r==null?new JSONObject():r;}
    static JSONArray arr(JSONObject o,String k){JSONArray r=o.optJSONArray(k);return r==null?new JSONArray():r;}
    static String val(JSONObject o,String k){return plain(o.opt(k));}
    static String text(JSONObject o,String key){return text(o,key,"");}
    static String text(JSONObject o,String key,String fallback){
        if(o==null||!o.has(key))return fallback;
        Object raw=o.opt(key);
        if(raw==null||raw==JSONObject.NULL||raw instanceof JSONObject||raw instanceof JSONArray)return fallback;
        String value=String.valueOf(raw);
        return value.isBlank()||"null".equals(value)?fallback:value;
    }
    static String plain(Object value){
        if(value==null||value==JSONObject.NULL||value instanceof JSONArray)return "";
        if(value instanceof JSONObject){JSONObject o=(JSONObject)value;for(String key:new String[]{"displayValue","displayName","name","value"}){Object v=o.opt(key);if(v!=null&&v!=JSONObject.NULL&&!(v instanceof JSONObject)&&!(v instanceof JSONArray))return String.valueOf(v);}return "";}
        String text=String.valueOf(value);if(text.trim().startsWith("{"))try{return plain(new JSONObject(text));}catch(JSONException ignored){return text;}return text;
    }
    static String venueLocation(JSONObject venue){
        JSONObject address=obj(venue,"address");
        Map<String,String> parts=new LinkedHashMap<>();
        for(String key:new String[]{"city","region","state","country"}){
            String value=text(address,key).strip();
            if(!value.isEmpty())parts.putIfAbsent(value.toLowerCase(Locale.ROOT),value);
        }
        return String.join(" · ",parts.values());
    }
    static void venueFacts(MatchDetail detail,String label,JSONObject venue){
        detail.fact(label,text(venue,"fullName").strip());
        detail.fact("地点",venueLocation(venue));
        if(Boolean.TRUE.equals(venue.opt("grass")))detail.fact("场地类型","草地");
    }
    static String cleanOfficialText(String value){
        String clean=value==null?"":value.strip();
        if(clean.isEmpty()||clean.equalsIgnoreCase("null")||clean.startsWith("{")||clean.startsWith("["))return "";
        return clean;
    }
    static String officialRole(JSONObject official){
        Object raw=official.opt("position");
        String role="";
        if(raw instanceof JSONObject){
            JSONObject position=(JSONObject)raw;
            role=text(position,"displayName");
            if(role.isBlank())role=text(position,"name");
            if(role.isBlank())role=text(position,"value");
        }else role=plain(raw);
        role=cleanOfficialText(role);
        return role.isEmpty()?"Referee":role;
    }
    static String officialName(JSONObject official){
        String name=cleanOfficialText(plain(text(official,"displayName")));
        if(name.isEmpty())name=cleanOfficialText(plain(text(official,"fullName")));
        if(name.isEmpty())name=cleanOfficialText(plain(text(official,"name")));
        return name.isEmpty()?"Official":name;
    }
    static String show(String s){return s.isBlank()?"—":s;}
    public static MatchDetail espn(JSONObject root,Match previous,long now)throws Exception {
        Competition c=Competition.find(previous.league);if(c==null)throw new Exception("未知赛事");
        JSONObject header=obj(root,"header");List<Match> ms=Parsers.espn(new JSONObject().put("events",new JSONArray().put(header)),c,now);Match actual=null;
        for(Match m:ms)if(m.id.equals(previous.id))actual=m;if(actual==null)throw new Exception("比赛详情身份不匹配");
        if(actual.event.isBlank())actual.event=previous.event;
        MatchDetail d=new MatchDetail(actual);d.fetched=now;
        JSONObject gi=obj(root,"gameInfo");venueFacts(d,"场地",obj(gi,"venue"));
        JSONArray comp=arr(header,"competitions");JSONObject co=comp.optJSONObject(0);
        if(co!=null&&Boolean.TRUE.equals(co.opt("neutralSite")))d.fact("中立场地","是");
        d.fact("观众",val(gi,"attendance"));d.fact("赛事",MatchLabel.of(actual));
        JSONArray officials=arr(gi,"officials");for(int i=0;i<officials.length();i++){JSONObject o=officials.optJSONObject(i);if(o!=null)d.fact(label(officialRole(o)),officialName(o));}
        if(co!=null){
            JSONArray notes=arr(co,"notes");for(int i=0;i<notes.length();i++)d.fact("说明",objAt(notes,i).optString("headline"));
            JSONArray series=arr(co,"series");for(int i=0;i<series.length();i++){String sum=text(objAt(series,i),"summary").strip();if(!sum.isEmpty()){d.fact("系列赛",sum);break;}}
            String broadcast=broadcasts(arr(co,"broadcasts"));if(!broadcast.isEmpty())d.fact("转播",broadcast);
            if(c.group.equals("足球"))soccerGoals(d,arr(co,"details"));
            lineScores(d,co);
        }
        teamStats(d,arr(obj(root,"boxscore"),"teams"));
        if(c.group.equals("足球"))d.stats.sort(Comparator.comparingInt(s->switch(s.label()){case "控球率 %"->0;case "射门"->1;case "射正"->2;case "角球"->3;case "成功传球"->4;case "传球"->5;default->6;}));
        if(c.group.equals("足球"))soccerRoster(d,arr(root,"rosters"),arr(root,"keyEvents"));else players(d,arr(obj(root,"boxscore"),"players"));
        JSONArray events=arr(root,c.group.equals("足球")?"keyEvents":c.id.equals("nfl")?"scoringPlays":"plays");
        for(int i=events.length()-1;i>=0;i--){JSONObject e=events.optJSONObject(i);if(e==null)continue;String clock=obj(e,"clock").optString("displayValue");int period=obj(e,"period").optInt("number");String time=(c.group.equals("足球")?"":period>0?"Q"+period+" ":"")+clock;String type=obj(e,"type").optString("text");String text=e.optString("text");if(text.isEmpty())continue;d.events.add(new MatchDetail.Event(time,label(type),text));}
        JSONArray injuries=arr(root,"injuries");for(int i=0;i<injuries.length();i++){JSONObject team=objAt(injuries,i);MatchDetail.Table t=new MatchDetail.Table("lineup",obj(team,"team").optString("displayName")+" · 伤停","球员","状态","说明");t.teamId=obj(team,"team").optString("id");t.category="伤停";JSONArray list=arr(team,"injuries");for(int j=0;j<list.length();j++){JSONObject r=objAt(list,j);t.row(obj(r,"athlete").optString("displayName"),label(r.optString("status")),r.optString("shortComment"));t.people.add(person(r,obj(team,"team"),d.match));}d.table(t);}
        if(c.group.equals("NBA"))for(MatchDetail.Table table:d.tables)if(table.category.equals("球员"))orderColumns(table,List.of("球员","时间","得分","篮板","助攻","抢断","盖帽","失误","投篮","三分","罚球","前场板","后场板","犯规","正负值"));
        restrictPregame(d);
        return d;
    }
    /** ESPN summary supplies season totals before tip-off; those are not this match's stats. */
    static void restrictPregame(MatchDetail detail) {
        if(!detail.match.id.startsWith("espn:")||!detail.match.scheduled()||detail.match.group.equals("F1"))return;
        detail.stats.clear();detail.events.clear();detail.goals.clear();
        detail.tables.removeIf(table->table.tab.equals("overview")||(!detail.match.group.equals("足球")&&table.tab.equals("lineup")&&!table.category.equals("伤停")));
    }
    private static String broadcasts(JSONArray list) {
        LinkedHashSet<String> names = new LinkedHashSet<>();
        for (int i = 0; i < list.length(); i++) {
            JSONObject item = list.optJSONObject(i);
            if (item == null) continue;
            String name = text(obj(item, "media"), "shortName").strip();
            if (name.isEmpty()) name = text(item, "shortName").strip();
            if (!name.isEmpty()) names.add(name);
            if (names.size() >= 3) break;
        }
        return String.join(" · ", names);
    }
    private static void soccerGoals(MatchDetail d, JSONArray details) {
        for (int i = 0; i < details.length(); i++) {
            JSONObject item = details.optJSONObject(i);
            if (item == null) continue;
            boolean scoring = item.optBoolean("scoringPlay");
            boolean redCard = item.optBoolean("redCard");
            if (!scoring && !redCard) continue;
            String teamId = text(obj(item, "team"), "id");
            String clock = text(obj(item, "clock"), "displayValue").strip();
            JSONArray people = arr(item, "participants");
            JSONObject athlete = people.length() > 0 ? obj(objAt(people, 0), "athlete") : new JSONObject();
            String player = text(athlete, "shortName").strip();
            if (player.isEmpty()) player = DetailFormat.shortName(text(athlete, "displayName").strip());
            if (teamId.isEmpty() || player.isEmpty()) continue;
            d.goals.add(new MatchDetail.Goal(teamId, clock, player, item.optBoolean("penaltyKick"), item.optBoolean("ownGoal"), redCard));
        }
    }
    private static void orderColumns(MatchDetail.Table table,List<String> preferred){List<String> columns=new ArrayList<>(table.columns);List<Integer> order=new ArrayList<>();for(String label:preferred){int index=columns.indexOf(label);if(index>=0&&!order.contains(index))order.add(index);}for(int i=0;i<columns.size();i++)if(!order.contains(i))order.add(i);table.columns.clear();for(int index:order)table.columns.add(columns.get(index));for(int i=0;i<table.rows.size();i++){List<String> before=table.rows.get(i),row=new ArrayList<>();for(int index:order)row.add(index<before.size()?before.get(index):"—");table.rows.set(i,row);}}
    private static void lineScores(MatchDetail d,JSONObject co){
        JSONObject h=null,a=null;JSONArray teams=arr(co,"competitors");for(int i=0;i<teams.length();i++){JSONObject t=objAt(teams,i);if(t.optString("homeAway").equals("home"))h=t;else if(t.optString("homeAway").equals("away"))a=t;}
        if(h==null||a==null||d.match.group.equals("足球"))return;JSONArray hs=arr(h,"linescores"),as=arr(a,"linescores");if(hs.length()==0&&as.length()==0)return;
        MatchDetail.Table t=new MatchDetail.Table("overview","分节比分","球队");for(int i=0;i<Math.max(hs.length(),as.length());i++)t.columns.add(i<4?"Q"+(i+1):"OT"+(i-3));
        for(JSONObject team:new JSONObject[]{h,a}){List<String> row=new ArrayList<>();row.add(text(obj(team,"team"),"shortDisplayName",text(obj(team,"team"),"displayName")));JSONArray scores=arr(team,"linescores");for(int i=0;i<t.columns.size()-1;i++){JSONObject s=objAt(scores,i);row.add(show(text(s,"displayValue",val(s,"value"))));}t.rows.add(row);}d.table(t);
    }
    private static void teamStats(MatchDetail d,JSONArray teams){
        JSONObject h=null,a=null;for(int i=0;i<teams.length();i++){JSONObject t=objAt(teams,i);String id=obj(t,"team").optString("id");if(id.equals(d.match.homeId))h=t;if(id.equals(d.match.awayId))a=t;}
        if(h==null||a==null)return;Map<String,JSONObject> away=new LinkedHashMap<>();JSONArray aa=arr(a,"statistics");for(int i=0;i<aa.length();i++){JSONObject s=objAt(aa,i);away.put(s.optString("name"),s);}
        JSONArray hh=arr(h,"statistics");for(int i=0;i<hh.length();i++){JSONObject s=objAt(hh,i);String key=s.optString("name"),v=val(s,"displayValue");JSONObject other=away.get(key);String av=other==null?"":val(other,"displayValue");String title=key.equals("possessionPct")?"控球率 %":key.equals("possessionTime")?"控球时间":label(s.optString("label",key));if(!v.isEmpty()||!av.isEmpty())d.stats.add(new MatchDetail.Stat(title,show(v),show(av)));}
    }
    private static void soccerRoster(MatchDetail d,JSONArray rosters,JSONArray events){
        for(int i=0;i<rosters.length();i++){JSONObject r=objAt(rosters,i);String team=text(obj(r,"team"),"displayName");String formation=text(r,"formation");d.fact(team+" 阵型",formation);
            for(boolean starter:new boolean[]{true,false}){MatchDetail.Table t=new MatchDetail.Table("lineup",team+" · "+(starter?"首发":"替补"),"球员","位置","状态","站位","进球","黄牌","红牌","换人","评分","射门","射正","传球","成功传球","成功盘带","抢断","犯规","助攻","乌龙球","国籍","年龄");t.teamId=text(obj(r,"team"),"id");t.category=starter?"首发":"替补";JSONArray list=arr(r,"roster");for(int j=0;j<list.length();j++){JSONObject p=objAt(list,j);if(p.optBoolean("starter")!=starter)continue;JSONObject athlete=obj(p,"athlete");String name=text(athlete,"displayName");if(name.isBlank())continue;t.row((text(p,"jersey").isBlank()?"":text(p,"jersey")+"  ")+name,label(text(obj(p,"position"),"displayName")),p.optBoolean("subbedOut")?"已换下":p.optBoolean("subbedIn")?"替补登场":starter?"首发":"替补",text(p,"formationPlace"),rosterStat(p,"totalGoals"),rosterStat(p,"yellowCards"),rosterStat(p,"redCards"),substitution(events,text(athlete,"id")),rosterStat(p,"rating"),rosterStat(p,"totalShots"),rosterStat(p,"shotsOnTarget"),rosterStat(p,"totalPasses"),rosterStat(p,"accuratePasses"),rosterStat(p,"successfulDribbles"),rosterStat(p,"totalTackles"),rosterStat(p,"foulsCommitted"),rosterStat(p,"goalAssists"),rosterStat(p,"ownGoals"),show(val(athlete,"citizenship")),show(val(athlete,"age")));t.people.add(person(p,obj(r,"team"),d.match));}d.table(t);}
        }
    }
    private static String rosterStat(JSONObject player,String name){JSONArray stats=arr(player,"stats");for(int i=0;i<stats.length();i++){JSONObject stat=objAt(stats,i);if(stat.optString("name").equals(name))return show(val(stat,"displayValue").isBlank()?val(stat,"value"):val(stat,"displayValue"));}return "—";}
    private static String substitution(JSONArray events,String player){
        if(player.isBlank())return "";
        for(int i=0;i<events.length();i++){JSONObject event=objAt(events,i);if(!obj(event,"type").optString("text").equals("Substitution"))continue;JSONArray people=arr(event,"participants");if(people.length()!=2)continue;JSONObject in=obj(objAt(people,0),"athlete"),out=obj(objAt(people,1),"athlete");String clock=obj(event,"clock").optString("displayValue");if(in.optString("id").equals(player))return clock+" 换上 · 换下 "+out.optString("displayName");if(out.optString("id").equals(player))return clock+" 换下 · 换上 "+in.optString("displayName");}return "";
    }
    static String soccerPhoto(String photo,String id){
        if(photo.startsWith("https://")&&!photo.contains("/teamlogos/")&&!photo.contains("/jersey"))return photo;
        return id.matches("[0-9]+")?"https://a.espncdn.com/i/headshots/soccer/players/full/"+id+".png":"";
    }
    private static void players(MatchDetail d,JSONArray teams){
        for(int i=0;i<teams.length();i++){JSONObject r=objAt(teams,i);String team=text(obj(r,"team"),"displayName");JSONArray groups=arr(r,"statistics");for(int j=0;j<groups.length();j++){JSONObject g=objAt(groups,j);JSONArray columns=arr(g,"labels");if(columns.length()==0)continue;MatchDetail.Table t=new MatchDetail.Table("lineup",team+(text(g,"name").isEmpty()?"":" · "+label(text(g,"name"))),"球员");t.teamId=text(obj(r,"team"),"id");t.category=text(g,"name").isBlank()?"球员":label(text(g,"name"));for(int k=0;k<columns.length();k++)t.columns.add(label(plain(columns.opt(k))));JSONArray athletes=arr(g,"athletes");for(int k=0;k<athletes.length();k++){JSONObject p=objAt(athletes,k);String name=text(obj(p,"athlete"),"displayName");if(name.isBlank())continue;List<String> row=new ArrayList<>();row.add(name+(p.optBoolean("starter")?" · 首发":"")+(p.optBoolean("didNotPlay")?" · 未出场":""));JSONArray values=arr(p,"stats");for(int v=0;v<columns.length();v++)row.add(show(plain(values.opt(v))));t.rows.add(row);t.people.add(person(p,obj(r,"team"),d.match));}d.table(t);}
        }
    }
    private static MatchDetail.Person person(JSONObject p,JSONObject team,Match match){JSONObject a=obj(p,"athlete"),position=obj(p,"position");String role=text(position,"displayName",text(obj(a,"position"),"abbreviation"));String photo=text(obj(a,"headshot"),"href");if(match.group.equals("足球"))photo=soccerPhoto(photo,text(a,"id"));String shortName=text(a,"shortName",DetailFormat.shortName(text(a,"displayName")));if((match.group.equals("NBA")||match.group.equals("NFL"))&&!text(a,"firstName").isBlank()&&!text(a,"lastName").isBlank())shortName=text(a,"firstName").substring(0,1)+". "+text(a,"lastName");return new MatchDetail.Person(text(a,"id"),text(a,"displayName"),shortName,photo,text(p,"jersey",text(a,"jersey")),label(role),text(team,"id"),text(team,"displayName"),text(team,"logo",text(team,"id").equals(match.homeId)?match.homeLogo:text(team,"id").equals(match.awayId)?match.awayLogo:""),p.optBoolean("starter"),p.optBoolean("didNotPlay"));}
    public static MatchDetail five(JSONObject root,Match previous,long now)throws Exception {
        return five(root,previous,now,Collections.emptyMap());
    }
    public static MatchDetail five(JSONObject root,Match previous,long now,Map<String,String[]> liveBouts)throws Exception {
        JSONObject match=obj(obj(root,"data"),"match");if(!root.optBoolean("success"))throw new Exception("CS2 详情读取失败");Match actual=DomesticEsports.fiveMatch(match,now,true);if(!actual.id.equals(previous.id))throw new Exception("CS2 比赛身份不匹配");MatchDetail d=new MatchDetail(actual);d.fetched=now;JSONObject mc=obj(match,"mc_info"),tt=obj(match,"tt_info");d.fact("赛事",actual.event);d.fact("级别",DetailParsers.text(tt,"grade_label"));d.fact("赛制",mc.optString("format").isBlank()?"":"BO"+mc.optString("format"));d.fact("阶段",mc.optString("tt_stage_desc"));d.fact("地点",DetailParsers.text(tt,"addr").strip());d.fact("奖金",DetailParsers.text(tt,"bonus").strip());
        JSONObject global=obj(match,"global_state");csPlayers(d,global,"全场",actual.home,actual.away,"t1_player_stats","t2_player_stats");
        MatchDetail.Table maps=new MatchDetail.Table("overview","地图比分","地图",actual.home,actual.away,"状态");JSONArray bouts=arr(match,"bouts_state");
        boolean missingLiveScore=false;
        for(int i=0;i<bouts.length();i++){
            JSONObject b=objAt(bouts,i);String name=b.optString("map_name").trim();if(name.isBlank())continue;
            String boutNum=b.optString("bout_num").trim();if(boutNum.isBlank())boutNum=String.valueOf(i+1);
            String status=b.optString("status");boolean done=status.equals("2"),live=status.equals("1");
            JSONObject hs=obj(b,"t1_stats"),as=obj(b,"t2_stats");
            String hScore=csMapScore(hs),aScore=csMapScore(as);
            if(live&&(hScore.isEmpty()||aScore.isEmpty())&&liveBouts!=null&&!liveBouts.isEmpty()) {
                String[] fallback=liveBouts.get("num:"+boutNum);
                if(fallback==null) fallback=liveBouts.get("map:"+name.toLowerCase(Locale.ROOT));
                if(fallback!=null&&fallback.length>=2) {
                    if(hScore.isEmpty()) hScore=fallback[0];
                    if(aScore.isEmpty()) aScore=fallback[1];
                }
            }
            if(live&&(hScore.isEmpty()||aScore.isEmpty())) missingLiveScore=true;
            maps.row((i+1)+"  "+name,(done||live)?show(hScore):"—",(done||live)?show(aScore):"—",done?"已结束":live?"进行中":"未开始");
            if(live&&actual.live()) {
                String liveLabel=DomesticEsports.liveMapStatus(boutNum,name,hScore,aScore);
                if(!liveLabel.isEmpty()) actual.status=liveLabel;
            }
            if(done||live){
                boolean hasPlayers=arr(b,"t1_pr_stats").length()>0||arr(b,"t2_pr_stats").length()>0;
                if(done||hasPlayers) csPlayers(d,b,name,actual.home,actual.away,"t1_pr_stats","t2_pr_stats");
                boolean sides=hasSides(hs)&&hasSides(as);
                boolean hasHalfData=done||sides||!hScore.isEmpty()||!aScore.isEmpty()||!val(hs,"fh_score").isBlank()||!val(as,"fh_score").isBlank();
                if(hasHalfData){
                    MatchDetail.Table halves=sides?new MatchDetail.Table("events",name+" · T / CT","球队","首开方","T 方","CT 方","加时","总分"):new MatchDetail.Table("events",name+" · 攻守半场","球队","上半场","下半场","加时","总分");
                    if(sides){halves.row(actual.home,firstSide(hs),sideScore(hs,"T"),sideScore(hs,"CT"),show(val(hs,"ot_score")),show(hScore));halves.row(actual.away,firstSide(as),sideScore(as,"T"),sideScore(as,"CT"),show(val(as,"ot_score")),show(aScore));}
                    else{halves.row(actual.home,show(val(hs,"fh_score")),show(val(hs,"sh_score")),show(val(hs,"ot_score")),show(hScore));halves.row(actual.away,show(val(as,"fh_score")),show(val(as,"sh_score")),show(val(as,"ot_score")),show(aScore));}
                    d.table(halves);
                }
            }
        }
        d.table(maps);
        if(missingLiveScore) d.warning="部分进行中地图比分暂未同步；选手统计按来源更新。";
        else if(actual.live()) d.warning="进行中地图比分与选手统计按来源更新。";
        else d.warning="";
        return d;
    }
    private static String csMapScore(JSONObject stats){
        String score=val(stats,"all_score").trim();
        return score.isEmpty()?val(stats,"quick_score").trim():score;
    }
    private static boolean hasSides(JSONObject stats){String first=stats.optString("fh_role"),second=stats.optString("sh_role");return first.equals("T")&&second.equals("CT")||first.equals("CT")&&second.equals("T");}
    private static String firstSide(JSONObject stats){String first=stats.optString("fh_role");return first.equals("T")||first.equals("CT")?first:"";}
    private static String sideScore(JSONObject stats,String side){String other=side.equals("T")?"CT":"T";if(stats.optString("fh_role").equals(side)&&stats.optString("sh_role").equals(other))return show(val(stats,"fh_score"));if(stats.optString("sh_role").equals(side)&&stats.optString("fh_role").equals(other))return show(val(stats,"sh_score"));return "—";}
    private static void csPlayers(MatchDetail d,JSONObject source,String map,String home,String away,String hk,String ak){
        for(int i=0;i<2;i++){MatchDetail.Table t=new MatchDetail.Table("lineup",(i==0?home:away)+" · "+map,"选手","K","D","A","ADR","KAST","Rating");t.teamId=i==0?d.match.homeId:d.match.awayId;t.category=map;JSONArray a=arr(source,i==0?hk:ak);for(int j=0;j<a.length();j++){JSONObject p=objAt(a,j);if(p.optString("name").isBlank())continue;String name=p.optString("name"),team=i==0?home:away;t.row(name,show(val(p,"kill")),show(val(p,"death")),show(val(p,"assist")),DetailFormat.number(show(val(p,"adr")),2),DetailFormat.number(show(val(p,"kast")),1),DetailFormat.number(show(val(p,"rating")),2));t.people.add(new MatchDetail.Person(p.optString("id"),name,name,DetailSources.https(p.optString("avatar")),"","",t.teamId,team,"",false,false));}d.table(t);}
    }
    static JSONObject objAt(JSONArray a,int i){JSONObject o=a.optJSONObject(i);return o==null?new JSONObject():o;}
    public static MatchDetail f1(JSONObject event,JSONObject session,JSONObject core,Map<String,JSONObject> statistics,Match previous,long now)throws Exception {
        List<Match> all=Parsers.espn(new JSONObject().put("events",new JSONArray().put(event)),Competition.find("f1"),now);Match actual=null;for(Match m:all)if(m.id.equals(previous.id))actual=m;if(actual==null||!core.optString("id").equals(session.optString("id")))throw new Exception("F1 场次身份不匹配");
        MatchDetail d=new MatchDetail(actual);d.fetched=now;d.fact("大奖赛",event.optString("name"));d.fact("场次",obj(session,"type").optString("abbreviation"));
        JSONObject circuit=obj(event,"circuit"),coreVenue=obj(core,"venue"),track=text(coreVenue,"fullName").isBlank()?circuit:coreVenue;
        venueFacts(d,"赛道",track);
        if(venueLocation(track).isBlank()&&track!=circuit)d.fact("地点",venueLocation(circuit));
        Map<String,String> names=new HashMap<>();JSONArray boardDrivers=arr(session,"competitors");for(int i=0;i<boardDrivers.length();i++){JSONObject p=objAt(boardDrivers,i);names.put(p.optString("id"),obj(p,"athlete").optString("displayName"));}
        List<JSONObject> drivers=new ArrayList<>();JSONArray cs=arr(core,"competitors");for(int i=0;i<cs.length();i++)drivers.add(objAt(cs,i));drivers.sort(Comparator.comparingInt(p->p.optInt("order",999)));
        MatchDetail.Table lineup=new MatchDetail.Table("lineup","本场车手与车队","车手","车队","车号");MatchDetail.Table results=new MatchDetail.Table("stats","场次成绩","车手","名次","车队","圈数","成绩 / 用时","积分","Q1","Q2","Q3");
        for(JSONObject p:drivers){String id=p.optString("id"),name=names.getOrDefault(id,"");if(name.isBlank())continue;JSONObject car=obj(p,"vehicle");Map<String,String> values=new HashMap<>();JSONObject stats=statistics.get(id);if(stats!=null){JSONArray cats=arr(obj(stats,"splits"),"categories");for(int j=0;j<cats.length();j++){JSONArray ss=arr(objAt(cats,j),"stats");for(int k=0;k<ss.length();k++){JSONObject s=objAt(ss,k);values.put(s.optString("name"),val(s,"displayValue"));}}}
            String place=show(values.getOrDefault("place",p.has("order")?p.optString("order"):""));
            lineup.row(name,show(car.optString("manufacturer")),show(val(car,"number")));
            if(!actual.scheduled())results.row(name,place,show(car.optString("manufacturer")),show(values.getOrDefault("lapsCompleted","")),show(values.getOrDefault("totalTime","")),show(values.getOrDefault("championshipPts","")),show(values.getOrDefault("qual1TimeMS","")),show(values.getOrDefault("qual2TimeMS","")),show(values.getOrDefault("qual3TimeMS","")));
        }
        // Qualifying splits and points are meaningful only when this session publishes them.
        for(int i=results.columns.size()-1;i>=1;i--){String column=results.columns.get(i);final int index=i;if((column.matches("Q[1-3]")||column.equals("积分"))&&results.rows.stream().allMatch(row->DetailRows.cell(row,index).equals("—"))){results.columns.remove(i);for(int j=0;j<results.rows.size();j++){List<String> row=new ArrayList<>(results.rows.get(j));row.remove(i);results.rows.set(j,row);}}}
        d.table(lineup);d.table(results);
        MatchDetail.Table weekend=new MatchDetail.Table("overview","比赛周末 · 北京时间","场次","开始时间","状态");JSONArray sessions=arr(event,"competitions");for(int i=0;i<sessions.length();i++){JSONObject co=objAt(sessions,i);long time=Match.parseTime(co.optString("date"));String date=time>0?Formats.zoned("M/d HH:mm").format(java.time.Instant.ofEpochMilli(time)):"待定";JSONObject ty=obj(obj(co,"status"),"type");weekend.row(obj(co,"type").optString("abbreviation"),date,Rules.stateLabel(Rules.state(ty.optString("name"),ty.optString("state"))));}d.table(weekend);return d;
    }
    private static final Map<String,String> LABELS=new HashMap<>();
    static {
        String[][] pairs={{"Possession","控球率 %"},{"SHOTS","射门"},{"ON GOAL","射正"},{"Fouls","犯规"},{"Yellow Cards","黄牌"},{"Red Cards","红牌"},{"Offsides","越位"},{"Corner Kicks","角球"},{"Saves","扑救"},{"Accurate Passes","成功传球"},{"Passes","传球"},{"Crosses","传中"},{"Accurate Crosses","成功传中"},{"Long Balls","长传"},{"Accurate Long Balls","成功长传"},{"Blocked Shots","封堵射门"},{"Effective Tackles","成功抢断"},{"Tackles","抢断"},{"Interceptions","拦截"},{"Clearances","解围"},{"Effective Clearances","成功解围"},{"Rebounds","篮板"},{"Assists","助攻"},{"Steals","抢断"},{"Blocks","盖帽"},{"Turnovers","失误"},{"Total Turnovers","总失误"},{"Field Goal %","投篮命中率 %"},{"Three Point %","三分命中率 %"},{"Free Throw %","罚球命中率 %"},{"Points in Paint","内线得分"},{"Fast Break Points","快攻得分"},{"Largest Lead","最大领先"},{"Lead Changes","领先交替"},{"Total Yards","总推进码数"},{"Net Passing Yards","净传球码数"},{"Rushing Yards","冲球码数"},{"Possession","控球率 / 时间"},{"1st Downs","首攻"},{"3rd down efficiency","三档成功率"},{"4th down efficiency","四档成功率"},{"Goal","进球"},{"Yellow Card","黄牌"},{"Red Card","红牌"},{"Substitution","换人"},{"Kickoff","开球"},{"Halftime","中场"},{"End Regular Time","常规时间结束"},{"Goalkeeper","门将"},{"Center Back","中卫"},{"Center Left Defender","左中卫"},{"Center Right Defender","右中卫"},{"Left Back","左后卫"},{"Right Back","右后卫"},{"Central Midfielder","中场"},{"Left Midfielder","左前卫"},{"Right Midfielder","右前卫"},{"Striker","前锋"},{"passing","传球"},{"rushing","冲球"},{"receiving","接球"},{"defensive","防守"},{"kicking","踢球"},{"punting","弃踢"},{"fumbles","掉球"},{"kickReturns","开球回攻"},{"puntReturns","弃踢回攻"},{"MIN","时间"},{"PTS","得分"},{"REB","篮板"},{"AST","助攻"},{"TO","失误"},{"STL","抢断"},{"BLK","盖帽"},{"PF","犯规"}};
        for(String[] p:pairs)LABELS.put(p[0],p[1]);
        LABELS.put("Attacking Midfielder","前腰");LABELS.put("Defensive Midfielder","后腰");LABELS.put("Center Forward","中锋");LABELS.put("Left Forward","左边锋");LABELS.put("Right Forward","右边锋");LABELS.put("Center Midfielder","中前卫");
        LABELS.put("Forward","前锋");LABELS.put("Midfielder","中场");LABELS.put("Defender","后卫");LABELS.put("Winger","边锋");LABELS.put("Left Wing","左边锋");LABELS.put("Right Wing","右边锋");LABELS.put("Left Winger","左边锋");LABELS.put("Right Winger","右边锋");LABELS.put("Second Striker","影锋");LABELS.put("Sweeper","清道夫");LABELS.put("Left Wing Back","左翼卫");LABELS.put("Right Wing Back","右翼卫");
        LABELS.put("Referee","裁判");LABELS.put("Head Referee","主裁判");LABELS.put("Assistant Referee","助理裁判");LABELS.put("Official","裁判");LABELS.put("FG","投篮");LABELS.put("3PT","三分");LABELS.put("FT","罚球");LABELS.put("OREB","前场板");LABELS.put("DREB","后场板");LABELS.put("+/-","正负值");
        LABELS.put("Offensive Rebounds","进攻篮板");LABELS.put("Defensive Rebounds","防守篮板");LABELS.put("interceptions","抄截");
        LABELS.put("Attacking Midfielder Left","左前腰");LABELS.put("Attacking Midfielder Right","右前腰");LABELS.put("Attacking Midfielder Center","前腰");LABELS.put("Left Attacking Midfielder","左前腰");LABELS.put("Right Attacking Midfielder","右前腰");
        LABELS.put("Defensive Midfielder Left","左后腰");LABELS.put("Defensive Midfielder Right","右后腰");LABELS.put("Left Defensive Midfielder","左后腰");LABELS.put("Right Defensive Midfielder","右后腰");LABELS.put("Left Center Back","左中卫");LABELS.put("Right Center Back","右中卫");
    }
    public static String label(String value){
        if(LABELS.containsKey(value))return LABELS.get(value);
        return switch(value){
            case "Substitute"->"替补";case "Center Defender"->"中卫";case "Center Left Midfielder"->"左中前卫";case "Center Right Midfielder"->"右中前卫";
            case "Center Defensive Midfielder","Defensive Midfielder Center"->"后腰";
            case "Left Defender"->"左后卫";case "Right Defender"->"右后卫";
            case "Center Left Forward"->"左中锋";case "Center Right Forward"->"右中锋";
            case "Left Center Midfielder"->"左中前卫";case "Right Center Midfielder"->"右中前卫";
            case "Left Centre Back"->"左中卫";case "Right Centre Back"->"右中卫";case "Centre Back"->"中卫";
            case "Out"->"缺阵";case "Doubtful"->"出战存疑";case "Questionable"->"待定";case "Injured"->"受伤";case "Suspended"->"停赛";case "Day-To-Day","Day To Day"->"每日观察";
            default->value;
        };
    }
}
