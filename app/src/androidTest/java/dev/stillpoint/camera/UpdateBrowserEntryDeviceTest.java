package dev.stillpoint.camera;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/** Exercises the launcher and actual settings controls without contacting GitHub or opening a browser. */
@RunWith(AndroidJUnit4.class)
public final class UpdateBrowserEntryDeviceTest {
    private final Instrumentation inst=InstrumentationRegistry.getInstrumentation();

    @Test public void onlyExplicitTapOpensTheVerifiedNewerRelease() throws Exception {
        Context app=inst.getTargetContext();
        SharedPreferences prefs=app.getSharedPreferences("release_updates",Context.MODE_PRIVATE);
        boolean hadVersion=prefs.contains("available_version"), hadAuto=prefs.contains("automatic");
        String previousVersion=prefs.getString("available_version","");
        boolean previousAuto=prefs.getBoolean("automatic",false);
        long previousAttempt=prefs.getLong("last_attempt",0L);
        String installed=app.getPackageManager().getPackageInfo(app.getPackageName(),0).versionName;
        String[] parts=installed.split("\\.");
        String newer=parts[0]+"."+(Integer.parseInt(parts[1])+1)+".0";
        assertTrue(UpdateRelease.compare(newer,installed)>0);

        AtomicInteger navigations=new AtomicInteger();
        AtomicReference<Intent> outgoing=new AtomicReference<>();
        Instrumentation.ActivityMonitor monitor=new Instrumentation.ActivityMonitor(){
            @Override public Instrumentation.ActivityResult onStartActivity(Intent intent){
                if(!Intent.ACTION_VIEW.equals(intent.getAction())) return null;
                navigations.incrementAndGet();
                outgoing.set(new Intent(intent));
                return new Instrumentation.ActivityResult(Activity.RESULT_CANCELED,null);
            }
        };
        inst.addMonitor(monitor);
        Activity activity=null;
        try {
            // Launch as the first MainActivity in this instrumentation process.
            assertTrue(prefs.edit().putString("available_version",newer).putBoolean("automatic",false).commit());
            Intent start=new Intent(app,MainActivity.class).setAction(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity=inst.startActivitySync(start);
            View decor=activity.getWindow().getDecorView();
            tapVisible(decor,"Open camera settings, update available");
            assertEquals("Opening camera settings must not open an external page",0,navigations.get());
            tapVisible(decor,"Open release in browser, "+newer);
            inst.waitForIdleSync();
            assertEquals("The external page requires one tap",1,navigations.get());
            Intent view=outgoing.get();
            assertNotNull(view);
            assertEquals(Intent.ACTION_VIEW,view.getAction());
            assertEquals("https://github.com/bytexv/galaxy-camera-coach/releases/tag/v"+newer,view.getDataString());
            assertTrue(view.hasCategory(Intent.CATEGORY_BROWSABLE));
            assertNull(view.getComponent());
            assertFalse(prefs.getBoolean("automatic",true));
            assertEquals("Opening a cached release must not start a metadata request",previousAttempt,prefs.getLong("last_attempt",0L));
        } finally {
            try {
                final Activity opened=activity;
                if(opened!=null) inst.runOnMainSync(opened::finish);
            } finally {
                inst.removeMonitor(monitor);
                SharedPreferences.Editor restore=prefs.edit();
                if(hadVersion) restore.putString("available_version",previousVersion); else restore.remove("available_version");
                if(hadAuto) restore.putBoolean("automatic",previousAuto); else restore.remove("automatic");
                assertTrue("Restore release preferences",restore.commit());
            }
        }
    }

    /** Scroll and activate the actual button's click listener on its owning UI thread. */
    private void tapVisible(View root,String description){
        long deadline=SystemClock.uptimeMillis()+5000;
        String[] diagnostic={""};
        while(SystemClock.uptimeMillis()<deadline){
            boolean[] clicked={false};
            inst.runOnMainSync(()->{
                View view=find(root,description);
                diagnostic[0]="root "+root.getWidth()+"x"+root.getHeight()+" focus="+root.hasWindowFocus();
                if(view==null){
                    StringBuilder labels=new StringBuilder(); describe(root,labels);
                    diagnostic[0]+=" controls="+labels;
                    return;
                }
                int width=view.getWidth(), height=view.getHeight();
                diagnostic[0]+=" control "+width+"x"+height+" attached="+view.isAttachedToWindow()
                        +" shown="+view.isShown()+" enabled="+view.isEnabled()+" clickable="+view.isClickable();
                if(!view.isAttachedToWindow() || !view.isShown() || !view.isEnabled() || !view.isClickable()
                        || width==0 || height==0) return;
                // Text buttons can have a large internal scrollX. Accessibility bounds and
                // the root window share screen coordinates independently of text scrolling.
                AccessibilityNodeInfo node=view.createAccessibilityNodeInfo();
                Rect onScreen=new Rect();
                node.getBoundsInScreen(onScreen);
                boolean visibleToUser=node.isVisibleToUser();
                node.recycle();
                int[] origin=new int[2];
                root.getLocationOnScreen(origin);
                Rect window=new Rect(origin[0],origin[1],origin[0]+root.getWidth(),origin[1]+root.getHeight());
                Rect clipped=new Rect();
                boolean visible=visibleToUser && window.contains(onScreen.centerX(),onScreen.centerY())
                        && view.getGlobalVisibleRect(clipped) && clipped.height()>=height*.75f
                        && clipped.width()>=width*.75f;
                diagnostic[0]+=" screen="+onScreen+" clipped="+clipped+" visibleToUser="+visibleToUser;
                if(!visible){
                    int sx=view.getScrollX(), sy=view.getScrollY();
                    view.requestRectangleOnScreen(new Rect(sx,sy,sx+width,sy+height),true);
                    return;
                }
                clicked[0]=view.performClick();
            });
            if(clicked[0]) {
                inst.waitForIdleSync();
                return;
            }
            SystemClock.sleep(32);
        }
        fail("Visible enabled control not found: "+description+". "+diagnostic[0]);
    }

    private static void describe(View view,StringBuilder labels){
        if(view.getContentDescription()!=null && view.isShown()) labels.append("[").append(view.getContentDescription()).append("] ");
        if(view instanceof ViewGroup){
            ViewGroup g=(ViewGroup)view;
            for(int i=0;i<g.getChildCount();i++) describe(g.getChildAt(i),labels);
        }
    }
    private static View find(View view,String description){
        if(description.contentEquals(view.getContentDescription()==null?"":view.getContentDescription())) return view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                View child=find(group.getChildAt(i),description);
                if(child!=null) return child;
            }
        }
        return null;
    }
}
