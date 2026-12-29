package cn.myscore.app;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.View;
import android.view.MotionEvent;
import android.widget.AbsListView;
import android.widget.ListView;

/**
 * Platform list with view recycling and scroll tracking so automatic score updates can wait
 * until scrolling settles.
 */
final class ScoreList extends ListView {
    interface OnScrollPixels { void onScroll(int deltaPixels); }
    interface OnHorizontalSwipe { void onSwipe(int direction); }
    private OnScrollPixels listener;
    private OnHorizontalSwipe swipeListener;
    private float downX, downY;
    private boolean swipeEligible;
    private final float swipeThresholdPx;
    private final java.util.List<Runnable> backdropObservers=new java.util.ArrayList<>();
    private final ScrollTracker scrollTracker=new ScrollTracker();
    private boolean fingerDown;
    private boolean layingOut;
    private int scrollState=AbsListView.OnScrollListener.SCROLL_STATE_IDLE;

    ScoreList(Context context) {
        super(context);
        swipeThresholdPx = 72f * context.getResources().getDisplayMetrics().density;
        setDivider(null);
        setDividerHeight(0);
        setSelector(new ColorDrawable(Color.TRANSPARENT));
        setVerticalScrollBarEnabled(false);
        setHorizontalScrollBarEnabled(false);
        setClipToPadding(false);
        setCacheColorHint(Color.TRANSPARENT);
        setScrollingCacheEnabled(true);
        setItemsCanFocus(true);
        setSoundEffectsEnabled(false);
        setOnScrollListener(new AbsListView.OnScrollListener(){
            @Override public void onScrollStateChanged(AbsListView view,int state){scrollState=state;}
            @Override public void onScroll(AbsListView view,int first,int visible,int total){
                View child=getChildAt(0);
                if(child==null){scrollTracker.reset();notifyBackdropObservers();return;}
                int delta=scrollTracker.update(first,child.getTop(),child.getHeight(),getHeight(),
                        !layingOut&&scrollState!=AbsListView.OnScrollListener.SCROLL_STATE_IDLE);
                if(delta!=0&&listener!=null)listener.onScroll(delta);
                notifyBackdropObservers();
            }
        });
    }

    boolean isInteracting(){return fingerDown||scrollState!=AbsListView.OnScrollListener.SCROLL_STATE_IDLE;}
    @Override public boolean dispatchTouchEvent(MotionEvent event){
        int action=event.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){
            fingerDown=true;
            downX=event.getRawX();
            downY=event.getRawY();
            swipeEligible=swipeListener!=null && pointToPosition(Math.round(event.getX()),Math.round(event.getY()))>=getHeaderViewsCount();
        } else if(action==MotionEvent.ACTION_UP){
            fingerDown=false;
            if(swipeEligible && swipeListener!=null){
                float dx=event.getRawX()-downX;
                float dy=event.getRawY()-downY;
                if(Math.abs(dx)>swipeThresholdPx && Math.abs(dx)>Math.abs(dy)*2.2f){
                    swipeListener.onSwipe(dx<0 ? 1 : -1);
                    swipeEligible=false;
                    return true;
                }
            }
            swipeEligible=false;
        } else if(action==MotionEvent.ACTION_CANCEL){
            fingerDown=false;
            swipeEligible=false;
        }
        return super.dispatchTouchEvent(event);
    }
    @Override protected void onDetachedFromWindow(){fingerDown=false;scrollState=AbsListView.OnScrollListener.SCROLL_STATE_IDLE;super.onDetachedFromWindow();}

    @Override protected void onLayout(boolean changed,int left,int top,int right,int bottom){
        layingOut=true;
        try{super.onLayout(changed,left,top,right,bottom);}finally{layingOut=false;}
        notifyBackdropObservers();
    }

    void stopScrollForSelection(){
        scrollState=AbsListView.OnScrollListener.SCROLL_STATE_IDLE;
        fingerDown=false;
        smoothScrollBy(0,0);
        resetScrollTracking();
    }

    void setOnScrollPixels(OnScrollPixels listener){this.listener=listener;}
    void setOnHorizontalSwipe(OnHorizontalSwipe listener){this.swipeListener=listener;}
    void addBackdropObserver(Runnable observer){
        if(observer!=null&&!backdropObservers.contains(observer))backdropObservers.add(observer);
    }
    void removeBackdropObserver(Runnable observer){backdropObservers.remove(observer);}
    private void notifyBackdropObservers(){
        for(int i=0;i<backdropObservers.size();i++)backdropObservers.get(i).run();
    }
    /** Called before replacing items so the new layout cannot be mistaken for a user scroll. */
    void resetScrollTracking(){scrollTracker.reset();}

    static final class ScrollTracker {
        private int lastFirst=-1,lastTop,lastHeight;

        void reset(){lastFirst=-1;}

        int update(int first,int top,int height,int viewportHeight,boolean userScrolling) {
            int delta=0;
            if(userScrolling&&lastFirst!=-1) {
                if(first==lastFirst)delta=lastTop-top;
                else if(first==lastFirst+1)delta=lastTop+lastHeight-top;
                else if(first==lastFirst-1)delta=lastTop-top-height;
                // A jump without adjacent rows has no exact pixel distance. Use a viewport
                // in its known direction; scrollbar estimates can reverse on unequal rows.
                else delta=first>lastFirst?viewportHeight:-viewportHeight;
            }
            lastFirst=first;lastTop=top;lastHeight=height;
            return delta;
        }
    }
}
