package cn.myscore.app;

import org.json.*;
import org.junit.Test;
import static org.junit.Assert.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

public class DetailParsersTest {
    @Test public void pregameSeasonTotalsNeverBecomeMatchStats()throws Exception {
        for(String league:List.of("epl","nba","nfl")){
            JSONObject root=fixture(league);Match match=espnMatch(league);
            JSONObject status=new JSONObject().put("type",new JSONObject().put("name","STATUS_SCHEDULED").put("state","pre"));
            root.getJSONObject("header").put("status",status).getJSONArray("competitions").getJSONObject(0).put("status",status);
            MatchDetail detail=DetailParsers.espn(root,match,100);
            assertTrue(detail.match.scheduled());assertTrue(detail.stats.isEmpty());assertTrue(detail.events.isEmpty());
            assertTrue(detail.tables.stream().noneMatch(t->t.tab.equals("overview")));
            if(league.equals("epl"))assertTrue(detail.tables.stream().anyMatch(t->t.title.contains("首发")));
            else assertTrue(detail.tables.stream().noneMatch(t->t.tab.equals("lineup")&&!t.category.equals("伤停")));
        }
    }
    @Test public void oldPregameCacheIsSanitizedWithoutDroppingInjuries()throws Exception {
        MatchDetail detail=DetailParsers.espn(fixture("nba"),espnMatch("nba"),100);detail.match.state="scheduled";
        MatchDetail.Table injury=new MatchDetail.Table("lineup","伤停","球员","状态");injury.category="伤停";injury.row("Player","伤停");detail.table(injury);
        DetailParsers.restrictPregame(detail);assertTrue(detail.stats.isEmpty());assertTrue(detail.tables.contains(injury));
    }
    private JSONObject fixture(String name)throws Exception {try(java.io.InputStream in=getClass().getResourceAsStream("/details/"+name+".json")){assertNotNull(in);return new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));}}
    private Match espnMatch(String league)throws Exception {return Parsers.espn(new JSONObject().put("events",new JSONArray().put(fixture(league).getJSONObject("header"))),Competition.find(league),1).get(0);}
    @Test public void footballDetailsContainRealStartersBenchStatsAndEvents()throws Exception {for(String id:new String[]{"epl","ucl"}){Match m=espnMatch(id);MatchDetail d=DetailParsers.espn(fixture(id),m,100);assertTrue(d.tables.stream().anyMatch(t->t.title.contains("首发")&&t.rows.size()==11));assertTrue(d.tables.stream().anyMatch(t->t.title.contains("替补")));assertTrue(d.stats.size()>10);assertFalse(d.events.isEmpty());assertTrue(d.match.homeLogo.startsWith("https://a.espncdn.com/"));}}
    @Test public void statisticsUseTeamIdentityWhenSourceOrderIsAwayFirst()throws Exception {Match m=espnMatch("nba");MatchDetail d=DetailParsers.espn(fixture("nba"),m,100);MatchDetail.Stat rebounds=d.stats.stream().filter(s->s.label().equals("篮板")).findFirst().orElseThrow();assertEquals("44",rebounds.home());assertEquals("44",rebounds.away());MatchDetail.Stat steals=d.stats.stream().filter(s->s.label().equals("抢断")).findFirst().orElseThrow();assertEquals("5",steals.home());assertEquals("10",steals.away());}
    @Test public void nbaContainsPlayerMinutesAndQuarterScores()throws Exception {MatchDetail d=DetailParsers.espn(fixture("nba"),espnMatch("nba"),100);assertTrue(d.tables.stream().anyMatch(t->t.tab.equals("lineup")&&t.columns.contains("得分")));assertTrue(d.tables.stream().anyMatch(t->t.title.equals("分节比分")&&t.rows.size()==2));assertFalse(d.events.isEmpty());}
    @Test public void nflContainsPassingRushingAndScoringPlays()throws Exception {MatchDetail d=DetailParsers.espn(fixture("nfl"),espnMatch("nfl"),100);assertTrue(d.tables.stream().anyMatch(t->t.title.contains("传球")));assertTrue(d.tables.stream().anyMatch(t->t.title.contains("冲球")));assertFalse(d.events.isEmpty());}
    @Test public void nflKeepsRefereeAndUmpireDistinct()throws Exception {
        MatchDetail detail=DetailParsers.espn(fixture("nfl"),espnMatch("nfl"),100);
        assertEquals("Shawn Hochuli",fact(detail,"裁判"));
        assertEquals("Larry Smith",fact(detail,"Umpire"));
    }
    @Test public void venueFactsUseOnlyPublishedAddressAndTruthyFlags()throws Exception {MatchDetail nfl=DetailParsers.espn(fixture("nfl"),espnMatch("nfl"),100);assertEquals("London · England",fact(nfl,"地点"));assertEquals("草地",fact(nfl,"场地类型"));assertEquals("是",fact(nfl,"中立场地"));MatchDetail nba=DetailParsers.espn(fixture("nba"),espnMatch("nba"),100);assertEquals("Milwaukee · WI",fact(nba,"地点"));assertEquals("",fact(nba,"场地类型"));assertEquals("",fact(nba,"中立场地"));}
    @Test public void venueLocationDeduplicatesPartsAndDropsNulls()throws Exception {
        JSONObject root=fixture("nfl"),venue=root.getJSONObject("gameInfo").getJSONObject("venue"),address=venue.getJSONObject("address");
        address.put("region","England").put("state","England").put("country","England");
        assertEquals("London · England",fact(DetailParsers.espn(root,espnMatch("nfl"),100),"地点"));
        address.put("region","Greater London").put("state",JSONObject.NULL);
        assertEquals("London · Greater London · England",fact(DetailParsers.espn(root,espnMatch("nfl"),100),"地点"));
        address.put("city",JSONObject.NULL).put("region",JSONObject.NULL).put("state",JSONObject.NULL).put("country",JSONObject.NULL);
        venue.put("grass",JSONObject.NULL);
        root.getJSONObject("header").getJSONArray("competitions").getJSONObject(0).put("neutralSite",JSONObject.NULL);
        MatchDetail empty=DetailParsers.espn(root,espnMatch("nfl"),100);
        assertEquals("Wembley Stadium",fact(empty,"场地"));assertEquals("",fact(empty,"地点"));assertEquals("",fact(empty,"场地类型"));assertEquals("",fact(empty,"中立场地"));
        address.put("city"," ").put("country","");
        assertEquals("",fact(DetailParsers.espn(root,espnMatch("nfl"),100),"地点"));
        root.getJSONObject("gameInfo").put("venue",JSONObject.NULL);
        MatchDetail missing=DetailParsers.espn(root,espnMatch("nfl"),100);
        assertEquals("",fact(missing,"场地"));assertEquals("",fact(missing,"地点"));
    }
    @Test public void officialRolesPreferDisplayNameThenNameAndFallBackSafely()throws Exception {
        JSONObject root=fixture("nfl");JSONArray officials=root.getJSONObject("gameInfo").getJSONArray("officials");
        JSONObject first=officials.getJSONObject(0).getJSONObject("position");first.put("displayName",JSONObject.NULL).put("name","Side Judge");
        officials.getJSONObject(1).put("position",new JSONObject().put("displayName","Crew Chief").put("name","Referee"));
        JSONObject unnamed=officials.getJSONObject(2);unnamed.remove("position");unnamed.put("displayName"," ").put("fullName","").put("name",JSONObject.NULL);
        MatchDetail d=DetailParsers.espn(root,espnMatch("nfl"),100);
        assertTrue(d.facts.stream().anyMatch(f->f.label().equals("Side Judge")&&f.value().equals("Carl Johnson")));
        assertTrue(d.facts.stream().anyMatch(f->f.label().equals("Crew Chief")&&f.value().equals("Shawn Hochuli")));
        assertTrue(d.facts.stream().anyMatch(f->f.label().equals("裁判")&&f.value().equals("Official")));
        assertTrue(d.facts.stream().noneMatch(f->f.label().contains("{")||f.value().contains("{")||f.label().contains("displayName")||f.value().contains("displayName")));
        MatchDetail nba=DetailParsers.espn(fixture("nba"),espnMatch("nba"),100);
        assertEquals(3,nba.facts.stream().filter(f->f.label().equals("裁判")).count());
        JSONObject noOfficials=fixture("nba");noOfficials.getJSONObject("gameInfo").put("officials",JSONObject.NULL);
        assertTrue(DetailParsers.espn(noOfficials,espnMatch("nba"),100).facts.stream().noneMatch(f->f.label().equals("裁判")));
    }
    @Test(expected=Exception.class) public void mismatchingEventCannotEnterCache()throws Exception {Match m=espnMatch("epl");m.id="espn:epl:999999:999999";DetailParsers.espn(fixture("epl"),m,100);}
    @Test public void cs2HasFinishedMapsAndActualPlayerRatings()throws Exception {Match m=new Match();m.id="five:cs2:csgo_mc_2398756";MatchDetail d=DetailParsers.five(fixture("cs2"),m,100,Map.of());assertEquals("Spirit",d.match.away);assertEquals("csgo_tm_7020",d.match.awayId);assertTrue(d.facts.stream().anyMatch(f->f.label().equals("级别")&&f.value().equals("S+赛事")));assertTrue(d.tables.stream().anyMatch(t->t.title.equals("地图比分")&&t.rows.get(0).get(1).equals("13")&&t.rows.get(0).get(2).equals("9")));assertTrue(d.tables.stream().anyMatch(t->t.columns.contains("ADR")&&!t.rows.isEmpty()));}
    @Test public void cs2MapsExposeTSideAndCtSideScores()throws Exception {Match m=new Match();m.id="five:cs2:csgo_mc_2398756";MatchDetail d=DetailParsers.five(fixture("cs2"),m,100,Map.of());MatchDetail.Table mirage=d.tables.stream().filter(t->t.title.equals("Mirage · T / CT")).findFirst().orElseThrow();assertEquals(List.of("球队","首开方","T 方","CT 方","加时","总分"),mirage.columns);assertEquals(List.of("Aurora","CT","6","7","—","13"),mirage.rows.get(0));assertEquals(List.of("Spirit","T","5","4","—","9"),mirage.rows.get(1));MatchDetail.Table anubis=d.tables.stream().filter(t->t.title.equals("Anubis · T / CT")).findFirst().orElseThrow();assertEquals(List.of("Aurora","CT","4","9","—","13"),anubis.rows.get(0));assertEquals(List.of("Spirit","T","3","3","—","6"),anubis.rows.get(1));}
    @Test public void f1SeparatesQualifyingSessionAndKeepsUnknownStatsBlank()throws Exception {JSONObject board=fixture("f1-board"),e=board.getJSONArray("events").getJSONObject(0);Match m=Parsers.espn(board,Competition.find("f1"),1).get(0);JSONObject core=fixture("f1-core");MatchDetail d=DetailParsers.f1(e,e.getJSONArray("competitions").getJSONObject(0),core,Map.of("5503",fixture("f1-stats")),m,100);MatchDetail.Table result=d.tables.stream().filter(t->t.title.equals("场次成绩")).findFirst().orElseThrow();assertEquals("George Russell",result.rows.get(0).get(0));assertEquals("1:18.518",result.rows.get(0).get(4));assertEquals("—",result.rows.get(1).get(4));assertTrue(d.tables.stream().anyMatch(t->t.title.contains("比赛周末")));assertEquals("Melbourne Grand Prix Circuit",fact(d,"赛道"));assertEquals("Melbourne · Australia",fact(d,"地点"));}
    @Test public void detailCacheRoundTripKeepsLogoStatsAndIdentity()throws Exception {MatchDetail d=DetailParsers.espn(fixture("nba"),espnMatch("nba"),123);MatchDetail restored=MatchDetail.fromJson(d.json());assertEquals(d.match.id,restored.match.id);assertEquals(d.match.homeLogo,restored.match.homeLogo);assertEquals(d.stats,restored.stats);assertEquals(d.tables.get(0).rows,restored.tables.get(0).rows);assertEquals(123,restored.fetched);}
    @Test public void sourceZeroRemainsARealZero()throws Exception {MatchDetail d=DetailParsers.espn(fixture("epl"),espnMatch("epl"),100);assertTrue(d.stats.stream().anyMatch(s->s.home().equals("0")||s.away().equals("0")));}
    @Test public void recordsAndWorldRankingsRoundTripThroughJson()throws Exception {
        Match epl=espnMatch("epl");
        assertEquals("2-2-3",epl.homeRecord);assertEquals("7-0-0",epl.awayRecord);
        Match restored=Match.fromJson(epl.json());
        assertEquals("2-2-3",restored.homeRecord);assertEquals("7-0-0",restored.awayRecord);
        Match nba=espnMatch("nba");assertEquals("0-2",nba.homeRecord);assertEquals("1-1",nba.awayRecord);
        Match nfl=espnMatch("nfl");assertEquals("4-2",nfl.homeRecord);assertEquals("2-4",nfl.awayRecord);
        Match cs=new Match();cs.id="five:cs2:csgo_mc_2398756";
        MatchDetail csDetail=DetailParsers.five(fixture("cs2"),cs,100,Map.of());
        assertEquals("#5",csDetail.match.homeRecord);assertEquals("#1",csDetail.match.awayRecord);
    }
    @Test public void footballGoalsExtractScorersAndRoundTripAndClearOnPregame()throws Exception {
        MatchDetail epl=DetailParsers.espn(fixture("epl"),espnMatch("epl"),100);
        assertFalse(epl.goals.isEmpty());
        assertTrue(epl.goals.stream().anyMatch(g->g.player().contains("Haaland")&&g.clock().equals("52'")));
        MatchDetail restored=MatchDetail.fromJson(epl.json());
        assertEquals(epl.goals,restored.goals);
        epl.match.state="scheduled";
        DetailParsers.restrictPregame(epl);
        assertTrue(epl.goals.isEmpty());
    }
    @Test public void seriesBroadcastAndCs2TournamentMetaExtractedAndTranslated()throws Exception {
        MatchDetail nba=DetailParsers.espn(fixture("nba"),espnMatch("nba"),100);
        assertEquals("CHI leads series 1-0",fact(nba,"系列赛"));
        assertTrue(fact(nba,"转播").contains("NBA League Pass"));
        Match cs=new Match();cs.id="five:cs2:csgo_mc_2398756";
        MatchDetail csDetail=DetailParsers.five(fixture("cs2"),cs,100,Map.of());
        assertEquals("Katowice, Poland",fact(csDetail,"地点"));
        assertEquals("$1,000,000",fact(csDetail,"奖金"));
        assertEquals("Series",EnglishDisplay.text("系列赛"));
        assertEquals("Broadcast",EnglishDisplay.text("转播"));
        assertEquals("Prize pool",EnglishDisplay.text("奖金"));
    }
    @Test public void cs2LiveMapsShowScoresFallbackAndMissingGracefully()throws Exception {
        JSONObject root=fixture("cs2");
        JSONObject match=root.getJSONObject("data").getJSONObject("match");
        match.getJSONObject("global_state").put("status","1").put("t1_score","1").put("t2_score","0");
        JSONArray bouts=match.getJSONArray("bouts_state");
        JSONObject liveMap=bouts.getJSONObject(1);
        liveMap.put("status","1").put("result","");
        liveMap.getJSONObject("t1_stats").put("all_score","").put("quick_score","8").put("fh_score","8").put("sh_score","");
        liveMap.getJSONObject("t2_stats").put("all_score","").put("quick_score","5").put("fh_score","5").put("sh_score","");
        bouts.getJSONObject(2).put("status","0");
        Match previous=new Match();previous.id="five:cs2:csgo_mc_2398756";
        MatchDetail direct=DetailParsers.five(root,previous,100,Map.of());
        MatchDetail.Table maps=direct.tables.stream().filter(t->t.title.equals("地图比分")).findFirst().orElseThrow();
        assertEquals(List.of("2  Anubis","8","5","进行中"),maps.rows.get(1));
        assertEquals("M2 Anubis 8:5",direct.match.status);
        assertEquals("进行中地图比分与选手统计按来源更新。",direct.warning);

        liveMap.getJSONObject("t1_stats").put("quick_score","");
        liveMap.getJSONObject("t2_stats").put("quick_score","");
        MatchDetail fallback=DetailParsers.five(root,previous,100,Map.of("num:2",new String[]{"9","6"}));
        MatchDetail.Table fallbackMaps=fallback.tables.stream().filter(t->t.title.equals("地图比分")).findFirst().orElseThrow();
        assertEquals(List.of("2  Anubis","9","6","进行中"),fallbackMaps.rows.get(1));
        assertEquals("M2 Anubis 9:6",fallback.match.status);

        MatchDetail missing=DetailParsers.five(root,previous,100,Map.of());
        MatchDetail.Table missingMaps=missing.tables.stream().filter(t->t.title.equals("地图比分")).findFirst().orElseThrow();
        assertEquals(List.of("2  Anubis","—","—","进行中"),missingMaps.rows.get(1));
        assertEquals("部分进行中地图比分暂未同步；选手统计按来源更新。",missing.warning);
    }
    private static String fact(MatchDetail detail,String label){return detail.facts.stream().filter(f->f.label().equals(label)).map(MatchDetail.Fact::value).findFirst().orElse("");}
}
