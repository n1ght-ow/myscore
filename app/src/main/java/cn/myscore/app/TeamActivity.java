package cn.myscore.app;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.json.JSONObject;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * A team's own schedule, reached from its crest. The page shows only source-backed fixtures and
 * results; a failed refresh keeps the last real schedule and states its timestamp.
 */
public final class TeamActivity extends Activity {
    private static final DateTimeFormatter FETCHED=DateTimeFormatter.ofPattern("MMM d, HH:mm",Locale.ENGLISH).withZone(Match.ZONE);
    private Ui ui;
    private Team team;
    private TeamRepository repository;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private LinearLayout root;
    private ScoreList list;
    private PullRefreshLayout pullRefresh;
    private TeamScheduleAdapter adapter;
    private TextView status;
    private LinearLayout errorBar;
    private TextView errorText;
    private static final String[] FILTER_KEYS = {"upcoming", "finished", "all"};
    private static final String[] FILTER_LABELS = {"Upcoming", "Results", "All"};
    private LiquidGlass.LensBar filterTrack;
    private View filterStrip;
    private LinearLayout formStrip;
    private String filter="upcoming";
    private FrameLayout followWrap;
    private LinearLayout followPill;
    private Ui.Icon followIcon;
    private TextView followLabel;
    private final android.content.SharedPreferences.OnSharedPreferenceChangeListener cloudListener=(preferences,key)->{
        handler.removeCallbacks(this.renderSoon);handler.postDelayed(this.renderSoon,32);
    };
    private Logos.Crest headerCrest;
    private String headerLogo="";
    private TeamRepository.Result result;
    private TeamRepository.Result renderedForm;
    private boolean busy,active;
    private boolean pendingForce;
    private final Runnable renderSoon=()->{if(!isDestroyed()&&!isFinishing()){render();refreshSubscriptionViews();updateFollowPill();}};
    private int pendingPosition=-1;
    private final Runnable tick=()->load(false);
    private AutoCloseable networkWatch=()->{};

    @Override public void onCreate(Bundle saved) {
        boolean dark=Ui.isDark(this);
        setTheme(dark?R.style.AppThemeDark:R.style.AppTheme);
        super.onCreate(saved);ui=new Ui(this,dark);
        try {
            String raw=getIntent().getStringExtra("team");
            team=Team.fromJson(new JSONObject(raw==null?"{}":raw));
        } catch(Exception e) {
            team=null;
        }
        if(team==null||!team.usable()){finish();return;}
        if(saved!=null){
            pendingPosition=saved.getInt("position",-1);
            if(!saved.getBoolean("position_includes_header")){
                if(pendingPosition>0)pendingPosition++;
            }
            filter=saved.getString("filter","all");
        }
        repository=new TeamRepository(this);
        getSharedPreferences(CloudPushSync.STORE,0).registerOnSharedPreferenceChangeListener(cloudListener);
        ui.applyWindow(this);
        root=ui.column();setContentView(root);
        root.setOnApplyWindowInsetsListener((v,insets)-> {
            int inset=ui.pageInset();
            if(Build.VERSION.SDK_INT>=30){android.graphics.Insets i=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());v.setPadding(i.left+inset,i.top,i.right+inset,i.bottom);}
            else v.setPadding(insets.getSystemWindowInsetLeft()+inset,insets.getSystemWindowInsetTop(),insets.getSystemWindowInsetRight()+inset,insets.getSystemWindowInsetBottom());
            return insets;
        });
        root.requestApplyInsets();
        build();
    }
    @Override public void onResume(){
        super.onResume();active=true;if(repository==null||isFinishing())return;
        closeNetworkWatch();
        networkWatch=Http.onNetworkChanged(()->handler.post(()->{
            if(!active||isDestroyed())return;
            if(result!=null&&!result.error.isEmpty())load(true);
        }));
        render();
        if(pendingForce||!TeamRepository.fresh(result,System.currentTimeMillis()))load(false);else schedule();
    }
    @Override public void onPause(){active=false;closeNetworkWatch();handler.removeCallbacks(tick);handler.removeCallbacks(renderSoon);super.onPause();}
    private void closeNetworkWatch(){try{networkWatch.close();}catch(Exception ignored){}networkWatch=()->{};}
    @Override public void onDestroy(){active=false;getSharedPreferences(CloudPushSync.STORE,0).unregisterOnSharedPreferenceChangeListener(cloudListener);Sheet.dismissAll(this);handler.removeCallbacksAndMessages(null);worker.shutdownNow();super.onDestroy();}
    @Override public void onWindowFocusChanged(boolean focus){super.onWindowFocusChanged(focus);if(focus)Ui.highRefresh(getWindow());}
    @Override protected void onSaveInstanceState(Bundle state){super.onSaveInstanceState(state);state.putInt("position",list==null?pendingPosition:list.getFirstVisiblePosition());state.putBoolean("position_includes_header",true);state.putString("filter",filter);}

    private void build() {
        int accent=ui.sportAccent(team.league,"");
        LinearLayout scheduleContext=ui.column();

        // Sport-tinted Team Hero Banner
        LinearLayout hero=ui.column();
        hero.setBackground(ui.heroPanel(accent));
        hero.setPadding(ui.dp(16),ui.dp(14),ui.dp(16),ui.dp(14));

        LinearLayout topRow=ui.row();
        FrameLayout crest=new FrameLayout(this);
        crest.setBackground(ui.glassField(16));
        headerCrest=Logos.crest(ui,40,false);headerLogo=team.logo;Logos.bind(headerCrest,headerLogo,team.name);
        crest.addView(headerCrest.box,new FrameLayout.LayoutParams(ui.dp(40),ui.dp(40),Gravity.CENTER));
        topRow.addView(crest,new LinearLayout.LayoutParams(ui.dp(54),ui.dp(54)));

        LinearLayout names=ui.column();
        names.addView(ui.eyebrow(competitionLabel(),accent));
        ui.gap(names,2);
        TextView name=ui.display(team.name,20,ui.text);
        name.setAccessibilityHeading(true);
        names.addView(name);
        LinearLayout.LayoutParams namesParams=new LinearLayout.LayoutParams(0,-2,1);
        namesParams.setMarginStart(ui.dp(14));
        topRow.addView(names,namesParams);

        FrameLayout standingsPill=buildStandingsPill(accent);
        if(standingsPill!=null){
            LinearLayout.LayoutParams sp=new LinearLayout.LayoutParams(-2,-2);
            sp.setMarginStart(ui.dp(8));
            topRow.addView(standingsPill,sp);
        }
        hero.addView(topRow);

        followWrap=buildFollowPill();
        if(followWrap!=null){
            LinearLayout.LayoutParams fwLp=new LinearLayout.LayoutParams(-2,-2);
            fwLp.topMargin=ui.dp(10);
            hero.addView(followWrap,fwLp);
            updateFollowPill();
        }

        // Real W/D/L Form & Record Snapshot strip (populated once schedule loads)
        formStrip=ui.column();
        formStrip.setVisibility(View.GONE);
        hero.addView(formStrip,new LinearLayout.LayoutParams(-1,-2));

        LinearLayout.LayoutParams cardParams=new LinearLayout.LayoutParams(-1,-2);
        cardParams.setMargins(0,ui.dp(4),0,ui.dp(8));
        scheduleContext.addView(hero,cardParams);

        status=Ui.singleLine(ui.text("",11,ui.dim,false));status.setPadding(ui.dp(4),ui.dp(12),ui.dp(4),ui.dp(4));status.setVisibility(View.GONE);
        errorBar=ui.row();
        errorBar.setGravity(Gravity.CENTER_VERTICAL);
        errorBar.setMinimumHeight(ui.dp(48));
        errorBar.setPadding(ui.dp(14),ui.dp(10),ui.dp(14),ui.dp(10));
        ui.clickableDrawable(errorBar,ui.outlined(ui.errorSoft,Ui.alpha(ui.error,80),Ui.CONTROL_RADIUS),Ui.CONTROL_RADIUS);
        errorBar.setFocusable(true);
        errorBar.setOnClickListener(v->load(true));
        errorText=ui.text("",13,ui.error,false);
        errorText.setLineSpacing(ui.dp(3),1);
        LinearLayout.LayoutParams etp=new LinearLayout.LayoutParams(0,-2,1f);
        etp.setMarginEnd(ui.dp(10));
        errorBar.addView(errorText,etp);
        errorBar.addView(Ui.singleLine(ui.text("Retry",12,ui.error,true)));
        LinearLayout.LayoutParams errorParams=new LinearLayout.LayoutParams(-1,-2);errorParams.bottomMargin=ui.dp(8);
        errorBar.setVisibility(View.GONE);scheduleContext.addView(errorBar,errorParams);

        filterTrack=ui.segmentedTrack();
        for (int index = 0; index < FILTER_KEYS.length; index++) {
            String key = FILTER_KEYS[index];
            TextView chip = ui.tab(FILTER_LABELS[index], filter.equals(key), () -> selectFilter(key));
            chip.setMinWidth(0);
            chip.setPadding(ui.dp(6), ui.dp(8), ui.dp(6), ui.dp(8));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2, 1);
            if (index > 0) params.setMarginStart(ui.dp(4));
            filterTrack.addView(chip, params);
        }
        filterStrip=ui.scrollableSegments(filterTrack);
        filterStrip.setVisibility(View.GONE);
        LinearLayout.LayoutParams fp=new LinearLayout.LayoutParams(-1,-2);
        fp.bottomMargin=ui.dp(8);
        scheduleContext.addView(filterStrip,fp);

        list=new ScoreList(this);
        list.setDivider(null);list.setDividerHeight(0);list.setClipToPadding(false);list.setVerticalScrollBarEnabled(false);
        list.setPadding(ui.dp(16),ui.dp(4),ui.dp(16),ui.dp(24));
        list.setSelector(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
        list.setCacheColorHint(android.graphics.Color.TRANSPARENT);
        adapter=new TeamScheduleAdapter(ui,new TeamScheduleAdapter.Host() {
            public void openMatch(Match match){startActivity(new Intent(TeamActivity.this,DetailActivity.class).putExtra("match",match.json().toString()));}
            public boolean isSubscribed(String id){return CloudPushSync.isSubscribed(TeamActivity.this,id);}
            public boolean isBusy(){return false;}
            public void toggleSubscription(Match match){toggleSubscriptionImpl(match);}
        });
        list.addHeaderView(scheduleContext,null,false);
        list.addFooterView(status);
        adapter.attach(list);list.setAdapter(adapter);
        list.setOnItemClickListener((parent,view,position,id)->{
            int index=position-list.getHeaderViewsCount();
            if(index>=0&&index<adapter.getCount()){
                TeamScheduleRow row=adapter.getItem(index);
                if(row.type==TeamScheduleRow.NOTE&&result!=null&&!result.error.isEmpty())load(true);
            }
        });
        pullRefresh=new PullRefreshLayout(ui,list,"Refresh schedule",()->load(true));
        root.addView(pullRefresh,new LinearLayout.LayoutParams(-1,0,1));
    }

    private FrameLayout buildFollowPill() {
        if (team == null || !team.usable()) return null;
        followPill = ui.row();
        followPill.setGravity(Gravity.CENTER);
        followPill.setMinimumHeight(ui.dp(34));
        followPill.setPadding(ui.dp(12), ui.dp(6), ui.dp(13), ui.dp(6));
        followIcon = new Ui.Icon(this, "heart", ui.text);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(ui.dp(14), ui.dp(14));
        ip.setMarginEnd(ui.dp(6));
        followPill.addView(followIcon, ip);
        followLabel = Ui.singleLine(ui.text("Follow", 12, ui.text, true));
        followPill.addView(followLabel);
        FrameLayout wrap = new FrameLayout(this);
        wrap.setMinimumHeight(ui.dp(48));
        wrap.addView(followPill, new FrameLayout.LayoutParams(-2, -2, Gravity.START | Gravity.CENTER_VERTICAL));
        ui.clickable(wrap, android.graphics.Color.TRANSPARENT, Ui.PILL_RADIUS);
        wrap.setFocusable(true);
        wrap.setOnClickListener(v -> toggleFollowTeam());
        return wrap;
    }

    private void updateFollowPill() {
        if (followPill == null || followIcon == null || followLabel == null) return;
        boolean followed = CloudPushSync.isEnabled(this) && CloudPushSync.isTeamFollowed(this, team);
        int ink = followed ? ui.onAction : ui.text;
        followIcon.set("heart", ink);
        followLabel.setText(followed ? "Following · Auto-track" : "Follow team");
        followLabel.setTextColor(ink);
        followPill.setBackground(followed ? ui.glassTinted(ui.primary, Ui.PILL_RADIUS) : ui.glassField(Ui.PILL_RADIUS));
        if (followWrap != null) {
            followWrap.setContentDescription(followed ? "Unfollow " + team.name : "Follow " + team.name + " to auto-track upcoming matches");
        }
    }

    private void toggleFollowTeam() {
        if (team == null || !team.usable()) return;
        if (!CloudPushSync.isEnabled(this)) {
            Sheet.cloudPushConfig(
                this,
                CloudPushSync.endpoint(this),
                CloudPushSync.token(this),
                (endpoint, token) -> {
                    CloudPushSync.configure(this, endpoint, token);
                    CloudPushSync.followTeamAsync(this, team, msg -> {
                        if (isDestroyed() || isFinishing()) return;
                        updateFollowPill();
                        if (adapter != null) adapter.notifyDataSetChanged();
                        android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show();
                    });
                }
            );
            return;
        }
        if (CloudPushSync.isTeamFollowed(this, team)) {
            String key = team.league + ":" + team.id;
            Sheet.confirm(this, "Unfollow team", "Stop auto-tracking upcoming matches for \"" + team.name + "\"?", "Unfollow", () -> {
                CloudPushSync.unfollowTeamAsync(this, key, ok -> {
                    if (isDestroyed() || isFinishing()) return;
                    updateFollowPill();
                    android.widget.Toast.makeText(this, ok ? "Unfollowed " + team.name : "Unfollow failed", android.widget.Toast.LENGTH_SHORT).show();
                });
            });
            return;
        }
        CloudPushSync.followTeamAsync(this, team, msg -> {
            if (isDestroyed() || isFinishing()) return;
            updateFollowPill();
            if (adapter != null) adapter.notifyDataSetChanged();
            android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show();
        });
    }

    private FrameLayout buildStandingsPill(int accent) {
        String linkLabel=StandingsActivity.competitionLinkLabel(team.league);
        if(linkLabel.isBlank())return null;
        String shortLabel=("fa".equals(team.league)||"efl".equals(team.league))?"Rounds":"cs2".equals(team.league)?"Rankings":"Standings";
        LinearLayout pill=ui.row();
        pill.setGravity(Gravity.CENTER);
        pill.setMinimumHeight(ui.dp(34));
        pill.setPadding(ui.dp(11),ui.dp(6),ui.dp(9),ui.dp(6));
        Ui.Icon ic=new Ui.Icon(this,"trophy",accent);
        LinearLayout.LayoutParams ip=new LinearLayout.LayoutParams(ui.dp(14),ui.dp(14));
        ip.setMarginEnd(ui.dp(5));
        pill.addView(ic,ip);
        pill.addView(Ui.singleLine(ui.text(shortLabel,12,ui.text,true)));
        Ui.Icon chev=new Ui.Icon(this,"chevron",ui.muted);
        LinearLayout.LayoutParams cp=new LinearLayout.LayoutParams(ui.dp(12),ui.dp(12));
        cp.setMarginStart(ui.dp(3));
        pill.addView(chev,cp);
        pill.setBackground(ui.glassField(Ui.PILL_RADIUS));
        FrameLayout wrap=new FrameLayout(this);
        wrap.setMinimumHeight(ui.dp(48));
        wrap.addView(pill,new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
        ui.clickable(wrap,android.graphics.Color.TRANSPARENT,Ui.PILL_RADIUS);
        wrap.setFocusable(true);
        wrap.setContentDescription("Open "+competitionLabel()+" standings");
        wrap.setOnClickListener(v->startActivity(StandingsActivity.forCompetition(this,team.league)));
        return wrap;
    }

    private void renderFormStrip(LinearLayout host) {
        if(host==null)return;
        host.removeAllViews();
        if(result==null||result.matches.isEmpty()){host.setVisibility(View.GONE);return;}
        ScoreFeedOrganizer.TeamSnapshot snap=ScoreFeedOrganizer.summarizeTeam(team,result.matches);
        if(snap.recentForm().isEmpty()&&snap.upcoming()==0&&snap.live()==0){host.setVisibility(View.GONE);return;}
        host.setVisibility(View.VISIBLE);
        ui.gap(host,12);
        host.addView(ui.divider());
        ui.gap(host,10);

        LinearLayout bar=ui.row();
        LinearLayout left=ui.column();
        boolean hasDraws=snap.draws()>0||"epl".equals(team.league)||"ucl".equals(team.league)||"fa".equals(team.league)||"efl".equals(team.league)||NationalTeams.LEAGUE.equals(team.league);
        String record=hasDraws?(snap.wins()+"W · "+snap.draws()+"D · "+snap.losses()+"L"):(snap.wins()+"W · "+snap.losses()+"L");
        left.addView(ui.eyebrow("Season Record",ui.dim));
        ui.gap(left,2);
        left.addView(Ui.singleLine(ui.text(snap.completed()>0?record:(snap.upcoming()+" upcoming"),13,ui.text,true)));
        LinearLayout.LayoutParams leftLp=new LinearLayout.LayoutParams(0,-2,1);
        leftLp.setMarginEnd(ui.dp(10));
        bar.addView(left,leftLp);

        if(!snap.recentForm().isEmpty()){
            LinearLayout right=ui.column();
            right.setGravity(Gravity.END);
            TextView lbl=ui.eyebrow("Recent Form",ui.dim);
            lbl.setGravity(Gravity.END);
            right.addView(lbl);
            ui.gap(right,4);
            LinearLayout pills=ui.row();
            for(int i=0;i<snap.recentForm().size();i++){
                ScoreFeedOrganizer.FormEntry entry=snap.recentForm().get(i);
                TextView pill=ui.formPill(entry.result());
                LinearLayout.LayoutParams pp=(LinearLayout.LayoutParams)pill.getLayoutParams();
                if(i>0)pp.setMarginStart(ui.dp(4));
                pill.setTooltipText(entry.result()+" vs "+entry.opponent()+" ("+entry.score()+")");
                pill.setContentDescription(entry.result()+" vs "+entry.opponent()+" "+entry.score());
                pill.setOnClickListener(v->startActivity(new Intent(TeamActivity.this,DetailActivity.class).putExtra("match",entry.match().json().toString())));
                pills.addView(pill,pp);
            }
            right.addView(pills);
            bar.addView(right,new LinearLayout.LayoutParams(-2,-2));
        }
        host.addView(bar);
    }

    private void toggleSubscriptionImpl(Match match) {
        if(match==null)return;
        if(CloudPushSync.isSubscribed(this,match.id)) {
            Sheet.confirm(this,"Unsubscribe","Stop cloud alerts for “"+match.displayTitle()+"”?","Unsubscribe",()->{
                CloudPushSync.unsubscribe(this,match.id);
                render();refreshSubscriptionViews();
                android.widget.Toast.makeText(this,"Unsubscribed · syncing…",android.widget.Toast.LENGTH_SHORT).show();
            });
            return;
        }
        if(!CloudPushSync.canSubscribe(match)) {
            Sheet.message(this,"Can't subscribe","This match has already finished or been cancelled.");
            return;
        }
        if(!CloudPushSync.isEnabled(this)) {
            Sheet.cloudPushConfig(
                this,
                CloudPushSync.endpoint(this),
                CloudPushSync.token(this),
                (endpoint,token)->{
                    CloudPushSync.configure(this,endpoint,token);
                    CloudPushSync.subscribe(this,match);
                    render();refreshSubscriptionViews();
                    android.widget.Toast.makeText(this,"Connected · subscribed to match",android.widget.Toast.LENGTH_SHORT).show();
                }
            );
            return;
        }
        CloudPushSync.subscribe(this,match);
        render();refreshSubscriptionViews();
        android.widget.Toast.makeText(this,"Subscribed · syncing to cloud…",android.widget.Toast.LENGTH_SHORT).show();
    }

    private void load(boolean force) {
        if(!active||isFinishing()||isDestroyed())return;
        if(busy){pendingForce|=force;return;}
        handler.removeCallbacks(tick);
        boolean forced=force||pendingForce||(result!=null&&!result.error.isEmpty());pendingForce=false;
        if(forced)Logos.retryFailures();
        busy=true;render();
        Team requested=team;boolean readCache=result==null;
        worker.submit(()-> {
            if(readCache) {
                TeamRepository.Result cached=repository.cached(requested);
                if(cached.fetched>0){handler.post(()->{if(isDestroyed())return;result=cached;render();});}
            }
            TeamRepository.Result next=repository.fetch(requested,forced);
            handler.post(()-> {
                if(isDestroyed())return;
                busy=false;result=next;
                if(!pendingForce){
                    if(pullRefresh!=null)pullRefresh.finishRefresh();
                }
                if(active){render();if(pendingForce)load(false);else schedule();}
            });
        });
    }

    /** Live and approaching fixtures keep updating; completed schedules stop polling. */
    private void schedule() {
        handler.removeCallbacks(tick);
        if(!active||result==null)return;
        long delay=result.error.isEmpty()?RefreshPolicy.teamPollDelay(result.matches,System.currentTimeMillis()):RefreshPolicy.SLOW_POLL;
        if(delay>0)handler.postDelayed(tick,delay);
    }

    private void render() {
        if(!active||isFinishing()||isDestroyed())return;
        if(list!=null&&list.isInteracting()){handler.removeCallbacks(renderSoon);handler.postDelayed(renderSoon,200);return;}
        handler.removeCallbacks(renderSoon);
        if(headerLogo.isBlank()&&result!=null) {
            for(Match m:result.matches) {
                String logo=team.id.equals(m.homeId)?m.homeLogo:team.id.equals(m.awayId)?m.awayLogo:"";
                if(!logo.isBlank()){headerLogo=logo;Logos.bind(headerCrest,logo,team.name);break;}
            }
        }
        if (result != renderedForm) {
            renderFormStrip(formStrip);
            renderedForm = result;
        }
        updateStatus();
        updateFilters();
        List<TeamScheduleRow> rows=buildRows();
        adapter.updateRows(rows);
        if (result != null && pendingPosition >= 0) {
            list.setSelection(Math.min(pendingPosition, list.getCount() - 1));
            pendingPosition = -1;
        }
    }

    private void refreshSubscriptionViews() {
        if(adapter!=null)adapter.refreshSubscriptions();
    }

    private void updateStatus() {
        if(status==null||errorBar==null||errorText==null)return;
        if(result==null) {
            status.setVisibility(View.GONE);
            errorBar.setVisibility(View.GONE);
            return;
        }
        status.setVisibility(View.VISIBLE);
        boolean saved=result.fetched>0;
        String updated=saved?"Updated "+formatFetched(result.fetched):"Not updated yet";
        String summary=result.source.isBlank()?fixtureCount(result.matches.size()):result.source+" · "+fixtureCount(result.matches.size());
        if(result.error.isEmpty())status.setText(summary+" · "+updated+(busy?" · Refreshing":""));
        else if(saved)status.setText("Saved schedule · "+formatFetched(result.fetched));
        else status.setText("Schedule unavailable");
        boolean showError=!result.error.isEmpty()&&!result.matches.isEmpty();
        errorBar.setVisibility(showError?View.VISIBLE:View.GONE);
        if(showError)errorText.setText(Http.friendlyError(result.error)+(saved?"\nShowing the last saved schedule.":""));
    }

    private List<TeamScheduleRow> buildRows() {
        List<TeamScheduleRow> rows=new ArrayList<>();
        if(result==null) {
            rows.add(TeamScheduleRow.note(busy?"Loading schedule":"Schedule not loaded",busy?"Connecting to the schedule source.":"Pull down from the top to try again."));
            return rows;
        }
        if(result.matches.isEmpty()) {
            if(!result.error.isEmpty())rows.add(TeamScheduleRow.note("Couldn't load schedule",Http.friendlyError(result.error)+"\n\nTap here or pull down to retry."));
            else rows.add(TeamScheduleRow.note("No schedule available",emptyMessage()));
            return rows;
        }
        List<Match> live=new ArrayList<>(),upcoming=new ArrayList<>(),finished=new ArrayList<>(),other=new ArrayList<>();
        for(Match m:result.matches) {
            if(m.live())live.add(m);
            else if(m.scheduled()||m.state.equals("delayed"))upcoming.add(m);
            else if(m.finalised())finished.add(m);
            else other.add(m);
        }
        Comparator<Match> byStart=Comparator.comparingLong((Match m)->m.start==0?Long.MAX_VALUE:m.start).thenComparing(m->m.id);
        live.sort(byStart);upcoming.sort(byStart);finished.sort(byStart.reversed());other.sort(byStart);
        if(filter.equals("upcoming")) {
            if(live.isEmpty()) {
                for(Match m:upcoming)rows.add(TeamScheduleRow.match(m,team));
            } else {
                append(rows,"Live",live);
                append(rows,"Upcoming",upcoming);
            }
        } else if(filter.equals("finished")) {
            for(Match m:finished)rows.add(TeamScheduleRow.match(m,team));
        } else {
            append(rows,"Live",live);
            append(rows,"Upcoming",upcoming);
            append(rows,"Results",finished);
            append(rows,"Other",other);
        }
        rows.add(TeamScheduleRow.note("Schedule notes",footnote()));
        return rows;
    }
    /** Segmented switcher appears when both upcoming fixtures and results exist. */
    private void updateFilters() {
        if(result==null){filterStrip.setVisibility(View.GONE);return;}
        int upcoming=0,finished=0;
        for(Match m:result.matches) {
            if(m.finalised())finished++;
            else if(m.live()||m.scheduled()||m.state.equals("delayed"))upcoming++;
        }
        if(upcoming==0||finished==0) {
            filterStrip.setVisibility(View.GONE);
            if(!filter.equals("all"))filter="all";
            return;
        }
        filterStrip.setVisibility(View.VISIBLE);
        int[] counts = {upcoming, finished, result.matches.size()};
        for (int index = 0; index < counts.length; index++) {
            TextView chip = (TextView) filterTrack.getChildAt(index);
            boolean selected = filter.equals(FILTER_KEYS[index]);
            String label = EnglishDisplay.text(FILTER_LABELS[index] + " " + counts[index]);
            if (!label.contentEquals(chip.getText())) {
                chip.setText(label);
                filterTrack.markSnapshotDirty();
            }
            chip.setContentDescription(label + (counts[index] == 1 ? " fixture" : " fixtures")
                + (selected ? ", selected" : ", filter schedule"));
            if (chip.isSelected() != selected) ui.selectTab(chip, selected);
        }
    }

    private void selectFilter(String value) {
        if (filter.equals(value)) return;
        filter = value;
        pendingPosition = -1;
        list.stopScrollForSelection();
        list.setSelection(0);
        render();
        Ui.revealPage(list);
    }
    private void append(List<TeamScheduleRow> rows,String title,List<Match> matches) {
        if(matches.isEmpty())return;
        rows.add(TeamScheduleRow.section(title+" · "+matches.size()));
        for(Match m:matches)rows.add(TeamScheduleRow.match(m,team));
    }
    private String emptyMessage() {
        return switch(team.league) {
            case "cs2" -> "5EPlay hasn't returned this team's schedule yet.";
            case NationalTeams.LEAGUE -> "ESPN hasn't returned this national team's schedule yet.";
            default -> "The source hasn't returned this team's schedule for the season yet.";
        };
    }
    private String footnote() {
        String coverage=switch(team.league) {
            case "cs2" -> "Up to 30 recent completed matches plus published tier-one fixtures.";
            case NationalTeams.LEAGUE -> "Recent matches and published fixtures.";
            default -> "This season's schedule combines completed matches with published fixtures.";
        };
        return "Scores list this team first. Tap any match for full details. "+coverage;
    }
    private String competitionLabel() {
        return switch(team.league) {
            case "epl" -> "Premier League";
            case "ucl" -> "Champions League";
            case "efl" -> "Carabao Cup";
            case "fa" -> "FA Cup";
            case "national" -> "National team";
            default -> team.competitionName();
        };
    }
    private static String fixtureCount(int count) {
        return count+" "+(count==1?"fixture":"fixtures");
    }
    private static String formatFetched(long value) {
        return value>0?FETCHED.format(Instant.ofEpochMilli(value)):"Not yet";
    }
}
