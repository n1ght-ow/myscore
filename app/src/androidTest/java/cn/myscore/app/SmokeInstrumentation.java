package cn.myscore.app;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import java.time.LocalDate;

/** Emulator-only functional checks. */
public final class SmokeInstrumentation extends Instrumentation {
    private int checks;
    private Activity activity;
    private Context context;
    private java.util.Map<String,?> originalSettings;
    private boolean network,details;
    @Override public void runOnMainSync(Runnable action){
        Throwable[] failure=new Throwable[1];
        super.runOnMainSync(()->{try{action.run();}catch(Throwable e){failure[0]=e;}});
        if(failure[0] instanceof Error)throw (Error)failure[0];
        if(failure[0]!=null)throw new RuntimeException(failure[0]);
    }
    @Override public void onCreate(Bundle arguments){super.onCreate(arguments);network=arguments!=null&&"true".equals(arguments.getString("network"));details=arguments!=null&&"true".equals(arguments.getString("details"));start();}
    private void check(boolean condition,String description){if(!condition)throw new AssertionError(description);checks++;android.util.Log.i("MyScoreTests","PASS "+description);}
    @Override public void onStart() {
        Bundle report=new Bundle();int outcome=Activity.RESULT_OK;
        try {
            context=getTargetContext();
            check(android.os.Build.HARDWARE.equals("ranchu")||android.os.Build.HARDWARE.equals("goldfish"),"test runner is restricted to an emulator");
            originalSettings=new java.util.HashMap<>(context.getSharedPreferences("settings",0).getAll());
            activity=startActivitySync(new Intent(context,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));waitForIdleSync();
            check(findText(activity.getWindow().getDecorView(),"N1ghtScore")!=null,"native match screen opens");
            click("设置");check(findText(activity.getWindow().getDecorView(),"单场订阅")!=null,"settings navigation");
            click("比赛");click("CS2");click("全部");
            check(findText(activity.getWindow().getDecorView(),"N1ghtScore")!=null,"sport filters stay interactive during network loads");
            checks+=StabilityChecks.run(this,activity);
            checks+=DateRefreshChecks.run(this,activity);
            checks+=UiChecks.run(this,activity);
            checks+=LayoutChecks.run(this,context);
            checks+=CrestChecks.run(this,context);
            checks+=UpdateChecks.run(this,context);
            if(details){DetailChecks.run(this,context);checks+=DetailChecks.checks;}
            if(network)checks+=TeamChecks.run(this,context);
            if(network){LocalDate day=Match.today(System.currentTimeMillis());Repository.Snapshot snapshot=new Repository(context).fetch(day,day,"全部",true);StringBuilder sources=new StringBuilder();for(Repository.Batch batch:snapshot.batches){sources.append(batch.competition.id).append(": ").append(batch.error.isEmpty()?"OK "+batch.matches.size():batch.error).append('\n');check(batch.error.isEmpty(),"device source: "+batch.competition.id+" "+batch.error);}report.putString("sources",sources.toString());}
            report.putInt("checks",checks);report.putString("stream","\nPASS: "+checks+" Android runtime checks.\n");
        } catch(Throwable e) {
            outcome=Activity.RESULT_CANCELED;report.putString("stream","\nFAIL after "+checks+" checks: "+e+"\n"+android.util.Log.getStackTraceString(e));
        } finally {
            if(context!=null&&originalSettings!=null){restore(context.getSharedPreferences("settings",0),originalSettings);}
        }
        finish(outcome,report);
    }
    private void restore(SharedPreferences prefs,java.util.Map<String,?> values){SharedPreferences.Editor e=prefs.edit().clear();for(java.util.Map.Entry<String,?> entry:values.entrySet()){Object v=entry.getValue();String k=entry.getKey();if(v instanceof String)e.putString(k,(String)v);else if(v instanceof Boolean)e.putBoolean(k,(Boolean)v);else if(v instanceof Integer)e.putInt(k,(Integer)v);else if(v instanceof Long)e.putLong(k,(Long)v);else if(v instanceof Float)e.putFloat(k,(Float)v);}e.commit();}
    private View findText(View root,String text){if(root instanceof TextView && ((TextView)root).getText().toString().equals(text))return root;if(root instanceof ViewGroup){ViewGroup g=(ViewGroup)root;for(int i=0;i<g.getChildCount();i++){View found=findText(g.getChildAt(i),text);if(found!=null)return found;}}return null;}
    private void click(String label){runOnMainSync(()->{View target=findText(activity.getWindow().getDecorView(),label);check(target!=null,"control exists: "+label);while(target!=null&&!target.isClickable())target=target.getParent() instanceof View?(View)target.getParent():null;check(target!=null&&target.performClick(),"control works: "+label);});waitForIdleSync();}
}
