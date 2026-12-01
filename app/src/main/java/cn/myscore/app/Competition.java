package cn.myscore.app;

public final class Competition {
    public final String id, name, group, path;
    private Competition(String id, String name, String group, String path) {
        this.id=id; this.name=name; this.group=group; this.path=path;
    }
    // Keep older links and subscribed events resolvable after removing this feed from Scores.
    private static final Competition HISTORICAL_NATIONAL = new Competition("national", "国家队", "足球", "soccer/all");

    public static final Competition[] ALL = {
        new Competition("epl", "英超", "足球", "soccer/eng.1"),
        new Competition("ucl", "欧冠", "足球", "soccer/uefa.champions"),
        new Competition("efl", "Carabao Cup", "足球", "soccer/eng.league_cup"),
        new Competition("fa", "FA Cup", "足球", "soccer/eng.fa"),
        new Competition("nba", "NBA", "NBA", "basketball/nba"),
        new Competition("nfl", "NFL", "NFL", "football/nfl"),
        new Competition("f1", "F1", "F1", "racing/f1"),
        new Competition("cs2", "CS2", "CS2", "")
    };
    static boolean matchesFilter(String filter, String id, String group) {
        return !HISTORICAL_NATIONAL.id.equals(id)
            && (filter == null || filter.isEmpty() || filter.equals("全部") || filter.equals(id) || filter.equals(group));
    }

    static String filterLabel(String filter) {
        Competition competition = find(filter);
        return EnglishDisplay.sport(competition == null ? filter : competition.name);
    }

    public boolean esports() { return path.isEmpty(); }
    public static Competition find(String id) {
        if (HISTORICAL_NATIONAL.id.equals(id)) return HISTORICAL_NATIONAL;
        for(Competition c:ALL) if(c.id.equals(id)) return c;
        return null;
    }
}
