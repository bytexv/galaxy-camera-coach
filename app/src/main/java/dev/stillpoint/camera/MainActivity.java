package dev.stillpoint.camera;

import android.Manifest;
import android.animation.ValueAnimator;
import android.app.AlertDialog;
import android.app.UiModeManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.ComponentActivity;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.camera.view.PreviewView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

public final class MainActivity extends ComponentActivity implements CameraSession.Listener {
    private static final int INK=0xff111112, PANEL=0xff202021, PAPER=0xfff5f5ed;
    private static final int MUTED=0xffc2c0ba, ACCENT=FramingOverlay.ACCENT, RED=0xffff766c;
    private static final int MATCH=-1, WRAP=-2;
    private final Handler main = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private CameraSession camera;
    private UpdateCheck updates;
    private GlassMaterial.Palette palette;
    private boolean updatesForeground, delayedUpdateCheck, updateIndicator, reducedTransparency;
    private CameraSession.State state;
    private Coach.Result result;
    private PreviewView preview;
    private FramingOverlay overlay;
    private CaptureFrame captureFrame;
    private LinearLayout root, body, footer, modeRow, modes, actions, card, zooms, utilities;
    private FrameLayout finder, shutter, shutterFace, permission;
    private TextView scene,cue,reason,more,options,pro,guidesButton,photoTab,videoTab,lookOrSound,flip,studio;
    private TextView permissionTitle, permissionBody,permissionButton,recordBadge;
    private HorizontalScrollView zoomScroll;
    private boolean started, resumed, guides, grid, expanded, audio, video, rail, proEnabled;
    private boolean cardAtTop, cardExpanded, reducedMotion, contrast;
    private String chosenLook, renderedLook, lookAtCapture;
    private Integer requestedIso;
    private Long requestedNs;
    private Float requestedFocus;
    private long recordingSince;
    private int lastZoomSignature;
    private int lastChromeState=-1;
    private FrameLayout drawer, exitingDrawer;
    private LinearLayout drawerRows, drawerGroup;
    private TextView settingsButton;
    private androidx.activity.OnBackPressedCallback drawerBack;

    private final ActivityResultLauncher<String> cameraPermission=registerForActivityResult(
        new ActivityResultContracts.RequestPermission(), granted -> {
            if (granted) startIfPermitted();
            else showPermission();
        });
    private final ActivityResultLauncher<String> microphonePermission=registerForActivityResult(
        new ActivityResultContracts.RequestPermission(), granted -> {
            audio=granted; prefs.edit().putBoolean("audio",audio).apply();
            if(drawer!=null) fillDrawer();
            if (!granted) message("Microphone unavailable. Video will record without sound.");
            renderState();
        });

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_FULLSCREEN);
        getWindow().setStatusBarColor(INK); getWindow().setNavigationBarColor(INK);
        prefs=getSharedPreferences("viewfinder", MODE_PRIVATE);
        guides=prefs.getBoolean("guides", true);
        grid=prefs.getBoolean("grid",false);
        audio=prefs.getBoolean("audio",false) && granted(Manifest.permission.RECORD_AUDIO);
        chosenLook=prefs.getString("look","Automatic");
        updates=new UpdateCheck(this,this::onUpdateCheckChanged);
        buildView();
        camera=new CameraSession(this,preview,this);
        camera.setCoachEnabled(guides);
        camera.setCoachSensitivity(prefs.getFloat("sensitivity",.5f));
        camera.setVideoQuality(prefs.getString("videoQuality","Best"));
        drawerBack=new androidx.activity.OnBackPressedCallback(false){
            @Override public void handleOnBackPressed(){ closeDrawer(); }
        };
        getOnBackPressedDispatcher().addCallback(this,drawerBack);
        renderState();
        startIfPermitted();
    }

    private void buildView() {
        root=vertical(); root.setBackgroundColor(INK);
        setContentView(root);
        root.setOnApplyWindowInsetsListener((v,insets)->{
            // Android 15 edge-to-edge also places content below cutouts and the gesture bar.
            if (Build.VERSION.SDK_INT>=30) {
                android.graphics.Insets safe=insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                root.setPadding(safe.left,safe.top,safe.right,safe.bottom);
            } else {
                root.setPadding(insets.getSystemWindowInsetLeft(),insets.getSystemWindowInsetTop(),
                                insets.getSystemWindowInsetRight(),insets.getSystemWindowInsetBottom());
            }
            return Build.VERSION.SDK_INT>=30?WindowInsets.CONSUMED:insets.consumeSystemWindowInsets();
        });
        if(Build.VERSION.SDK_INT<30) {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        } else getWindow().setDecorFitsSystemWindows(false);
        utilities=horizontal();
        pro=button("Auto","Camera controls",v->showPro());
        utilities.addView(pro,new LinearLayout.LayoutParams(dp(58),dp(48)));
        guidesButton=button("",guides?"Hide framing guide":"Show framing guide",v->showGuides());
        centerIcon(guidesButton,CameraGlyph.Shape.GUIDES,19,PAPER);
        utilities.addView(guidesButton,new LinearLayout.LayoutParams(dp(48),dp(48)));
        body=new LinearLayout(this); root.addView(body,new LinearLayout.LayoutParams(MATCH,0,1));

        finder=new FrameLayout(this); finder.setBackgroundColor(Color.BLACK);
        preview=new PreviewView(this);
        preview.setImplementationMode(PreviewView.ImplementationMode.COMPATIBLE);
        preview.setScaleType(PreviewView.ScaleType.FILL_CENTER);
        preview.setContentDescription("Camera preview. Tap a point to focus.");
        preview.setOnTouchListener((v,event)->{
            if(event.getAction()==MotionEvent.ACTION_UP && state!=null && state.ready
                    && !state.busy) {
                camera.focus(event.getX(),event.getY());
                overlay.focusRing(event.getX(),event.getY()); v.performClick();
            }
            return true;
        });
        captureFrame=new CaptureFrame();
        finder.addView(captureFrame,new FrameLayout.LayoutParams(MATCH,MATCH,Gravity.CENTER));
        captureFrame.addView(preview,new FrameLayout.LayoutParams(MATCH,MATCH));
        overlay=new FramingOverlay(this); captureFrame.addView(overlay,new FrameLayout.LayoutParams(MATCH,MATCH));
        overlay.guides(guides,grid);

        FrameLayout.LayoutParams utilPos=new FrameLayout.LayoutParams(WRAP,dp(48),Gravity.TOP|Gravity.END);
        utilPos.setMargins(dp(12),dp(8),dp(12),0); captureFrame.addView(utilities,utilPos);
        recordBadge=label("",13,PAPER,true); recordBadge.setBackground(shape(0xdf521813,20,0));
        recordBadge.setPadding(dp(10),dp(5),dp(10),dp(5)); recordBadge.setVisibility(View.GONE);
        FrameLayout.LayoutParams recPos=new FrameLayout.LayoutParams(WRAP,WRAP,Gravity.TOP|Gravity.START);
        recPos.setMargins(dp(12),dp(12),0,0); captureFrame.addView(recordBadge,recPos);

        card=vertical(); card.setGravity(Gravity.CENTER_VERTICAL);
        card.setMinimumHeight(dp(48)); card.setFocusable(true);
        card.setPadding(dp(15),dp(8),dp(15),dp(8));
        LinearLayout cueRow=horizontal();
        cue=label("",16,PAPER,true); cue.setMaxLines(3);
        glyph(cue,CameraGlyph.Shape.MARK,18,ACCENT,false); cue.setCompoundDrawablePadding(dp(9));
        cueRow.addView(cue,new LinearLayout.LayoutParams(WRAP,WRAP,1));
        more=label("⌄",16,MUTED,true);
        more.setPadding(dp(9),0,0,0); cueRow.addView(more);
        card.addView(cueRow);
        scene=label("",11,ACCENT,true); scene.setLetterSpacing(.07f); scene.setPadding(0,dp(9),0,0);
        card.addView(scene);
        reason=label("",14,PAPER,false); reason.setPadding(0,dp(3),0,0); card.addView(reason);
        options=label("",14,MUTED,false); options.setPadding(0,dp(6),0,0);
        card.addView(options); options.setVisibility(View.GONE);
        captureFrame.addView(card);
        card.setOnClickListener(v->{
            if(state!=null && !state.ready && !state.busy) { camera.start(); return; }
            if(result!=null) {
                expanded=!expanded;
                renderCoach();
            }
        });

        zoomScroll=new HorizontalScrollView(this); zoomScroll.setHorizontalScrollBarEnabled(false);
        zooms=horizontal(); zooms.setGravity(Gravity.CENTER);
        zoomScroll.addView(zooms); zoomScroll.setVisibility(View.GONE);
        FrameLayout.LayoutParams zp=new FrameLayout.LayoutParams(WRAP,dp(48),Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
        captureFrame.addView(zoomScroll,zp);

        permission=new FrameLayout(this); permission.setBackgroundColor(0xff1e1e20);
        LinearLayout permissionContent=vertical(); permissionContent.setGravity(Gravity.CENTER);
        permissionContent.setPadding(dp(24),dp(12),dp(24),dp(12));
        permissionTitle=label("",22,PAPER,true);
        permissionBody=label("",15,MUTED,false); permissionBody.setGravity(Gravity.CENTER);
        permissionBody.setPadding(0,dp(6),0,dp(16));
        permissionButton=button("","",v->requestCamera()); permissionButton.setTextColor(INK);
        permissionButton.setPadding(dp(20),0,dp(20),0);
        permissionButton.setBackground(ripple(ACCENT,24));
        permissionContent.addView(permissionTitle); permissionContent.addView(permissionBody);
        permissionContent.addView(permissionButton,new LinearLayout.LayoutParams(WRAP,dp(48)));
        ScrollView permissionScroll=new ScrollView(this);
        permissionScroll.setFillViewport(true); permissionScroll.addView(permissionContent);
        permission.addView(permissionScroll,new FrameLayout.LayoutParams(MATCH,MATCH));
        finder.addView(permission,new FrameLayout.LayoutParams(MATCH,MATCH));

        footer=vertical(); footer.setGravity(Gravity.CENTER);
        modeRow=horizontal(); modeRow.setGravity(Gravity.CENTER);
        modes=horizontal(); modes.setGravity(Gravity.CENTER);
        photoTab=button("Photo","Photo mode",v->setMode(false));
        videoTab=button("Video","Video mode",v->setMode(true));
        lookOrSound=button("Looks","Photo looks",v->{ if(video) toggleAudio(); else showLooks(); });
        settingsButton=button("","Open camera settings",v->toggleDrawer());
        centerIcon(settingsButton,CameraGlyph.Shape.SETTINGS,21,PAPER);
        modes.addView(photoTab,new LinearLayout.LayoutParams(dp(62),dp(48)));
        modes.addView(videoTab,new LinearLayout.LayoutParams(dp(62),dp(48)));

        actions=horizontal();
        studio=button("Studio","Open photo studio",v->openStudio());
        glyph(studio,CameraGlyph.Shape.STUDIO,21,PAPER,true);
        flip=button("Flip","Switch camera",v->{ if(camera!=null) { resetManualUi(); camera.switchLens(); } });
        glyph(flip,CameraGlyph.Shape.FLIP,21,PAPER,true);
        shutter=new FrameLayout(this); shutter.setClickable(true); shutter.setFocusable(true);
        shutter.setOnClickListener(v->capture()); shutter.setBackground(ripple(Color.TRANSPARENT,36));
        shutterFace=new FrameLayout(this); shutter.addView(shutterFace,new FrameLayout.LayoutParams(dp(60),dp(60),Gravity.CENTER));
        footer.addView(modeRow); footer.addView(actions);
        body.addView(finder); body.addView(footer);
        layoutControls();
        applyAccessibility();
        root.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            boolean nextRail=(r-l) > (b-t)*1.15f && (b-t)<dp(600) && (r-l)>=dp(530);
            if(rail!=nextRail) { rail=nextRail; root.post(this::layoutControls); }
        });
        positionCard(false);
        root.requestApplyInsets();
    }
    private void layoutControls() {
        body.setOrientation(rail?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
        finder.setLayoutParams(rail?new LinearLayout.LayoutParams(0,MATCH,1):new LinearLayout.LayoutParams(MATCH,0,1));
        footer.setLayoutParams(rail?new LinearLayout.LayoutParams(dp(154),MATCH):new LinearLayout.LayoutParams(MATCH,WRAP));
        footer.setPadding(dp(6),dp(2),dp(6),dp(6));
        detach(lookOrSound); detach(settingsButton); detach(modes); modeRow.removeAllViews();
        if(secondaryRow!=null) { footer.removeView(secondaryRow); secondaryRow=null; }
        if(rail) {
            modeRow.addView(modes);
            secondaryRow=horizontal(); secondaryRow.setGravity(Gravity.CENTER);
            secondaryRow.addView(lookOrSound,new LinearLayout.LayoutParams(dp(88),dp(48)));
            secondaryRow.addView(settingsButton,new LinearLayout.LayoutParams(dp(48),dp(48)));
            footer.addView(secondaryRow,1,new LinearLayout.LayoutParams(MATCH,dp(48)));
        } else {
            addUtility(modeRow,lookOrSound);
            modeRow.addView(modes);
            addUtility(modeRow,settingsButton);
        }
        modeRow.setLayoutParams(new LinearLayout.LayoutParams(MATCH,dp(48)));
        detach(studio); detach(shutter); detach(flip); actions.removeAllViews();
        actions.setOrientation(LinearLayout.HORIZONTAL); actions.setGravity(Gravity.CENTER);
        if(rail) {
            actions.setOrientation(LinearLayout.VERTICAL);
            actions.setLayoutParams(new LinearLayout.LayoutParams(MATCH,0,1));
            actions.addView(shutter,new LinearLayout.LayoutParams(dp(72),dp(72)));
            LinearLayout tools=horizontal(); tools.setGravity(Gravity.CENTER);
            tools.addView(studio,new LinearLayout.LayoutParams(dp(62),dp(54)));
            tools.addView(flip,new LinearLayout.LayoutParams(dp(62),dp(54)));
            actions.addView(tools);
        } else {
            actions.setLayoutParams(new LinearLayout.LayoutParams(MATCH,dp(76)));
            actions.addView(studio,new LinearLayout.LayoutParams(0,dp(58),1));
            actions.addView(shutter,new LinearLayout.LayoutParams(dp(80),dp(74)));
            actions.addView(flip,new LinearLayout.LayoutParams(0,dp(58),1));
        }
        positionCard(cardAtTop);
    }

    private void addUtility(LinearLayout row,View button){
        FrameLayout slot=new FrameLayout(this);
        slot.addView(button,new FrameLayout.LayoutParams(button==settingsButton?dp(48):dp(78),dp(48),Gravity.CENTER));
        row.addView(slot,new LinearLayout.LayoutParams(0,dp(48),1));
    }
    private LinearLayout secondaryRow;
    private void detach(View v){
        if(v.getParent() instanceof android.view.ViewGroup) ((android.view.ViewGroup)v.getParent()).removeView(v);
    }
    private void positionCard(boolean top) {
        cardAtTop=top; cardExpanded=expanded;
        FrameLayout.LayoutParams pos=new FrameLayout.LayoutParams(expanded?MATCH:WRAP,WRAP,(top?Gravity.TOP:Gravity.BOTTOM)|Gravity.CENTER_HORIZONTAL);
        int margin=dp(12);
        pos.setMargins(margin,top?dp(61):margin,margin,top?margin:(zoomScroll!=null && zoomScroll.getVisibility()==View.VISIBLE?dp(55):margin));
        card.setLayoutParams(pos);
    }
    private boolean granted(String name) { return checkSelfPermission(name)==PackageManager.PERMISSION_GRANTED; }
    private void requestCamera() {
        if (granted(Manifest.permission.CAMERA)) {
            startIfPermitted(); return;
        }
        if(prefs.getBoolean("askedCamera",false) && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)){
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+getPackageName())));
        } else {
            prefs.edit().putBoolean("askedCamera",true).apply();
            cameraPermission.launch(Manifest.permission.CAMERA);
        }
    }
    private void showPermission() {
        permission.setVisibility(View.VISIBLE);
        permissionTitle.setText("Open the viewfinder");
        boolean settings=prefs.getBoolean("askedCamera",false) && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA);
        permissionBody.setText(settings?"Enable camera access in Settings to frame a shot. Studio is available below."
                :"Allow camera access for a live, on-device framing guide. You can also open a photo in Studio.");
        permissionButton.setText(settings?"Open Settings":"Allow camera");
        permissionButton.setContentDescription(permissionButton.getText()); permissionButton.setVisibility(View.VISIBLE);
        renderState();
    }
    private void startIfPermitted() {
        if(!granted(Manifest.permission.CAMERA)) { showPermission(); return; }
        permission.setVisibility(View.GONE);
        if(camera!=null && !started) {
            started=true;
            preview.post(()->{ if(started && !isDestroyed() && granted(Manifest.permission.CAMERA)) camera.start(); });
        }
    }
    @Override protected void onResume(){
        super.onResume(); resumed=true; updatesForeground=true; applyAccessibility();
        checkUpdatesWhileActive.run();
        if(camera!=null) startIfPermitted();
        if(!granted(Manifest.permission.RECORD_AUDIO)) audio=false;
        if(overlay!=null) { renderState(); if(state!=null && state.recording) timer.run(); }
    }
    @Override protected void onPause() {
        updatesForeground=false;
        main.removeCallbacks(checkUpdatesWhileActive);
        refreshUpdateIndicator();
        super.onPause();
    }
    @Override protected void onStop() {
        resumed=false;
        main.removeCallbacks(timer);
        if(camera!=null) camera.stopRecording();
        super.onStop();
    }
    @Override protected void onDestroy() {
        started=false; main.removeCallbacksAndMessages(null);
        if(updates!=null) updates.close();
        if(camera!=null) camera.close();
        super.onDestroy();
    }
    @Override public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        if(drawer!=null) closeDrawer();
        if(camera!=null) preview.post(()->{ if(!isDestroyed()) camera.refreshRotation(); });
    }
    private void setMode(boolean nextVideo) {
        if(camera==null || state==null || state.busy || nextVideo==video) return;
        resetManualUi(); expanded=false;
        camera.setVideoMode(nextVideo);
    }
    private void resetManualUi() {
        proEnabled=false; requestedIso=null; requestedNs=null; requestedFocus=null;
    }
    private void toggleAudio() {
        if(state!=null && state.busy) return;
        if(audio) { audio=false; prefs.edit().putBoolean("audio",false).apply(); renderState(); return; }
        if(granted(Manifest.permission.RECORD_AUDIO)) {
            audio=true; prefs.edit().putBoolean("audio",true).apply(); renderState();
        } else if(prefs.getBoolean("askedMic",false) && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
            new AlertDialog.Builder(this,R.style.Theme_Stillpoint_CameraDialog).setTitle("Add microphone audio")
                .setMessage("Enable the microphone in Settings for video with sound. Silent recording is available now.")
                .setPositiveButton("Settings",(dlg,i)->startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+getPackageName()))))
                .setNegativeButton("Keep silent",null).show();
        } else {
            prefs.edit().putBoolean("askedMic",true).apply();
            microphonePermission.launch(Manifest.permission.RECORD_AUDIO);
        }
    }
    private void capture() {
        if(!granted(Manifest.permission.CAMERA)) { requestCamera(); return; }
        if(state==null || !state.ready || (state.busy && !state.recording)) return;
        closeDrawer();
        if(prefs.getBoolean("haptic",true)) shutter.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
        if(video) camera.toggleRecording(audio && granted(Manifest.permission.RECORD_AUDIO));
        else { lookAtCapture=effectiveLook(); camera.takePhoto(lookAtCapture); }
    }

    @Override public void onState(CameraSession.State next) {
        if(isDestroyed()) return;
        boolean wasRecording=state!=null && state.recording;
        boolean bindingChanged=state!=null && (state.video!=next.video || state.front!=next.front);
        if(bindingChanged) { resetManualUi(); expanded=false; }
        if(!next.analysis || !next.ready || bindingChanged) { result=null; overlay.update(null); }
        state=next; video=next.video;
        captureFrame.setAspect(next.captureAspect);
        requestedIso=next.appliedIso; requestedNs=next.appliedShutterNs; requestedFocus=next.appliedFocusDiopters;
        proEnabled=requestedIso!=null || requestedFocus!=null;
        if(next.recording && !wasRecording) {
            recordingSince=SystemClock.elapsedRealtime(); timer.run();
        } else if(!next.recording && wasRecording) main.removeCallbacks(timer);
        renderState();
    }
    @Override public void onCoach(Coach.Result value) {
        if(isDestroyed() || !resumed || !guides) return;
        result=value;
        if(result==null) expanded=false;
        overlay.update(result); renderCoach(); renderLook();
    }
    @Override public void onSaved(Uri uri,boolean isVideo) {
        if(uri!=null) {
            SharedPreferences.Editor edit=prefs.edit();
            if(isVideo) edit.putString("lastVideo",uri.toString());
            else edit.putString("lastPhoto",uri.toString()).putString("lastLook",lookAtCapture==null?"Original":lookAtCapture);
            edit.apply();
        }
        if(!isDestroyed()) message(isVideo?"Video saved to Movies / Stillpoint":"Original saved to Pictures / Stillpoint");
    }
    @Override public void onMessage(String message) {
        if(!isDestroyed() && message!=null && !message.trim().isEmpty()) message(message);
    }
    private final Runnable timer=new Runnable() {
        @Override public void run() {
            if(isDestroyed() || !resumed || state==null || !state.recording) return;
            long sec=Math.max(0,(SystemClock.elapsedRealtime()-recordingSince)/1000);
            recordBadge.setText(String.format(Locale.getDefault(),"●  REC   %d:%02d",sec/60,sec%60));
            main.removeCallbacks(this);
            main.postDelayed(this,500);
        }
    };
    private void renderState() {
        if(shutter==null) return;
        boolean allowed=granted(Manifest.permission.CAMERA);
        boolean ready=allowed && state!=null && state.ready;
        boolean busy=state!=null && state.busy;
        utilities.setVisibility(allowed?View.VISIBLE:View.GONE);
        boolean recording=state!=null && state.recording;
        int chrome=(allowed?1:0)|(ready?2:0)|(busy?4:0)|(recording?8:0)|(video?16:0)|(audio?32:0)
                |(proEnabled?64:0)|(guides?128:0)|(state!=null && state.canSwitch?256:0)|(contrast?512:0);
        if(chrome!=lastChromeState){
            lastChromeState=chrome;
            renderControls(allowed,ready,busy,recording);
        }
        if(allowed && started) permission.setVisibility(View.GONE);
        updateZoom(ready && !busy); renderCoach(); renderLook();
        refreshUpdateIndicator();
        if(delayedUpdateCheck && !busy && updatesForeground) checkUpdatesWhileActive.run();
    }

    private void renderControls(boolean allowed,boolean ready,boolean busy,boolean recording){
        enable(shutter,ready && (!busy || recording));
        enable(flip,allowed && !busy && state!=null && state.canSwitch);
        enable(pro,ready && !busy); pro.setText(proEnabled?"Pro":"Auto");
        pro.setContentDescription(proEnabled?"Pro camera controls":"Auto camera controls");
        pro.setTextColor(proEnabled?ACCENT:PAPER);
        enable(photoTab,ready && !busy); enable(videoTab,ready && !busy);
        photoTab.setSelected(!video); videoTab.setSelected(video);
        photoTab.setBackground(!video?glassButton(26):ripple(Color.TRANSPARENT,26));
        videoTab.setBackground(video?glassButton(26):ripple(Color.TRANSPARENT,26));
        photoTab.setTextColor(!video?ACCENT:MUTED); videoTab.setTextColor(video?ACCENT:MUTED);
        lookOrSound.setText(video?(audio?"Sound":"Silent"):"Looks");
        lookOrSound.setContentDescription(video?(audio?"Mute video microphone":"Enable video microphone"):"Choose photo look");
        glyph(lookOrSound,video?(audio?CameraGlyph.Shape.SOUND:CameraGlyph.Shape.MUTE):CameraGlyph.Shape.LOOK,18,PAPER,false);
        lookOrSound.setCompoundDrawablePadding(dp(4)); lookOrSound.setPadding(dp(7),0,dp(5),0);
        enable(lookOrSound,!busy && ready); enable(studio,!busy);
        enable(guidesButton,!busy);
        // Give the shutter a mechanically distinct state in addition to a color change.
        shutter.setContentDescription(recording?"Stop recording":video?"Record video":"Take photo");
        shutterFace.setBackground(shape(Color.TRANSPARENT,42,video?RED:PAPER));
        shutterFace.removeAllViews(); View core=new View(this);
        int side=recording?23:46;
        core.setBackground(shape(video?RED:PAPER,recording?5:34,0));
        shutterFace.addView(core,new FrameLayout.LayoutParams(dp(side),dp(side),Gravity.CENTER));
        recordBadge.setVisibility(recording?View.VISIBLE:View.GONE);
        guidesButton.setSelected(guides);
        centerIcon(guidesButton,CameraGlyph.Shape.GUIDES,19,guides?ACCENT:MUTED);
    }

    private void updateZoom(boolean enabled) {
        boolean show=enabled && state.zoomMax-state.zoomMin>.05f && state.zoomMin>0;
        int next=show?Arrays.hashCode(new int[]{Math.round(state.zoomMin*100),Math.round(state.zoomMax*100),Math.round(state.zoomRatio*100)}):0;
        if(next==lastZoomSignature) return;
        lastZoomSignature=next;
        zooms.removeAllViews();
        zoomScroll.setVisibility(show?View.VISIBLE:View.GONE);
        positionCard(cardAtTop);
        if(!show) return;
        List<Float> steps=new ArrayList<>();
        if(state.zoomMin<.99f) steps.add(state.zoomMin);
        for(float ratio:new float[]{1f,2f,3f,5f}) {
            if(ratio>=state.zoomMin && ratio<=state.zoomMax && steps.size()<4) steps.add(ratio);
        }
        if(steps.size()<2 && state.zoomMax>state.zoomMin+.05f) steps.add(state.zoomMax);
        for(float ratio:steps) {
            String name=String.format(Locale.US,"%.1f",ratio).replaceAll("\\.0$","")+"×";
            boolean selected=Math.abs(ratio-state.zoomRatio)<.03f;
            TextView chip=button(name,"Zoom "+name,v->{ if(state!=null && state.ready && !state.busy) camera.setZoom(ratio); });
            chip.setTextSize(13); chip.setTextColor(selected?ACCENT:PAPER);
            chip.setSelected(selected);
            chip.setBackground(selected?glassButton(24):ripple(Color.TRANSPARENT,24));
            zooms.addView(chip,new LinearLayout.LayoutParams(dp(48),dp(48)));
        }
    }
    private void renderCoach() {
        if(card==null) return;
        if(!granted(Manifest.permission.CAMERA)) { card.setVisibility(View.GONE); return; }
        boolean ready=state!=null && state.ready;
        boolean available=ready && state.analysis;
        if(!guides && ready) { card.setVisibility(View.GONE); return; }
        card.setVisibility(View.VISIBLE);
        if(result==null || !available) {
            expanded=false;
            String status=!ready?(state!=null && !TextUtils.isEmpty(state.status)?state.status:"Opening camera…")
                    :available?"Finding a framing cue…":state.status;
            textIfChanged(cue,status);
            scene.setVisibility(View.GONE); reason.setVisibility(View.GONE); options.setVisibility(View.GONE);
            boolean retry=!ready && state!=null && (status.contains("unavailable") || status.contains("could not"));
            card.setClickable(retry); card.setFocusable(retry);
            more.setVisibility(retry?View.VISIBLE:View.GONE);
            if(retry) textIfChanged(more,"Retry");
            descriptionIfChanged(card,"Framing cue. "+status+(retry?". Tap to retry.":""));
            if(cardAtTop || cardExpanded) positionCard(false);
            return;
        }
        textIfChanged(cue,result.cue);
        String readout="Framing cue. "+result.cue;
        if(expanded) {
            String subject=TextUtils.isEmpty(result.scene)?"Viewfinder":result.scene;
            textIfChanged(scene,subject.toUpperCase(Locale.getDefault()));
            textIfChanged(reason,result.reason);
            scene.setVisibility(View.VISIBLE);
            reason.setVisibility(TextUtils.isEmpty(result.reason)?View.GONE:View.VISIBLE);
            StringBuilder alternatives=new StringBuilder();
            for(int i=1;i<result.choices.length;i++) {
                if(alternatives.length()>0) alternatives.append('\n');
                alternatives.append("•  ").append(result.choices[i]);
                if(i<result.reasons.length && !TextUtils.isEmpty(result.reasons[i])) alternatives.append("  ").append(result.reasons[i]);
            }
            textIfChanged(options,alternatives);
            options.setVisibility(alternatives.length()==0?View.GONE:View.VISIBLE);
            readout+=" "+subject+". "+result.reason+" "+alternatives+". Tap to collapse.";
        } else {
            scene.setVisibility(View.GONE); reason.setVisibility(View.GONE); options.setVisibility(View.GONE);
            readout+=" Tap for framing details.";
        }
        textIfChanged(more,expanded?"⌃":"⌄"); more.setVisibility(View.VISIBLE);
        descriptionIfChanged(card,readout);
        card.setClickable(true); card.setFocusable(true);
        float y=result.hasTarget?Math.max(result.anchorY,result.targetY):0;
        boolean moveTop=cardAtTop?y>.58f:y>.73f;
        if(moveTop!=cardAtTop || cardExpanded!=expanded) positionCard(moveTop);
    }

    private void textIfChanged(TextView view,CharSequence text){
        if(!TextUtils.equals(view.getText(),text)) view.setText(text);
    }
    private void descriptionIfChanged(View view,CharSequence text){
        if(!TextUtils.equals(view.getContentDescription(),text)) view.setContentDescription(text);
    }
    private String effectiveLook() {
        if(!"Automatic".equals(chosenLook)) return chosenLook;
        return !guides || result==null || TextUtils.isEmpty(result.look)?"Original":result.look;
    }
    private void renderLook() {
        if(preview==null) return;
        String look=video?"Original":effectiveLook();
        if(TextUtils.equals(look,renderedLook)) return;
        renderedLook=look;
        ColorMatrixColorFilter filter=Looks.filter(look,75);
        if(filter==null) {
            preview.setLayerType(View.LAYER_TYPE_NONE,null);

        } else {
            Paint paint=new Paint(); paint.setColorFilter(filter);
            preview.setLayerType(View.LAYER_TYPE_HARDWARE,paint);

        }
    }
    private void showLooks() {
        List<String> names=new ArrayList<>(); names.add("Automatic");
        names.addAll(Arrays.asList(Looks.NAMES));
        CharSequence[] shown=names.toArray(new CharSequence[0]);
        if(result!=null) shown[0]="Automatic  ·  "+result.look;
        LinearLayout heading=vertical(); heading.setPadding(dp(24),dp(20),dp(24),dp(6));
        heading.addView(label("Photo look preview",21,PAPER,true));
        heading.addView(help("The shutter saves the original. Export this look as a separate photo in Studio."));
        new AlertDialog.Builder(this,R.style.Theme_Stillpoint_CameraDialog).setCustomTitle(heading)
            .setSingleChoiceItems(shown,Math.max(0,names.indexOf(chosenLook)),(dialog,which)->{
                chosenLook=names.get(which); prefs.edit().putString("look",chosenLook).apply();
                renderedLook=null; renderLook(); dialog.dismiss();
            }).setNegativeButton("Close",null).show();
    }
    private void openStudio(){
        closeDrawer();
        Intent intent=new Intent(this,EditorActivity.class);
        String uri=prefs.getString("lastPhoto",null);
        if(uri!=null) intent.setData(Uri.parse(uri));
        intent.putExtra(EditorActivity.EXTRA_LOOK,prefs.getString("lastLook","Original"));
        startActivity(intent);
    }
    private void showGuides() {
        if (state != null && state.busy) {
            message("Finish this capture to change live framing.");
            return;
        }
        guides=!guides;
        if(!guides) { result=null; overlay.update(null); }
        camera.setCoachEnabled(guides);
        prefs.edit().putBoolean("guides",guides).apply();
        overlay.guides(guides,grid);
        guidesButton.setContentDescription(guides?"Hide framing guide":"Show framing guide");
        renderState();
    }
    private void showPro() {
        if(state==null || !state.ready || state.busy) return;
        CameraSession.State caps=state;
        boolean exposureAvailable=caps.manualExposure && caps.isoMin>0 && caps.isoMax>=caps.isoMin
                && caps.shutterMinNs>0 && caps.shutterMaxNs>=caps.shutterMinNs;
        boolean focusAvailable=caps.manualFocus && caps.focusMax>0;
        LinearLayout box=dialogBox(); box.addView(help(exposureAvailable || focusAvailable
                ?"Set exposure and focus for this camera. Each switch leaves the other control independent."
                :"This camera mode provides automatic exposure and focus only."));
        Switch exposure=new Switch(this); exposure.setText("Manual exposure"); exposure.setTextColor(PAPER);
        exposure.setChecked(requestedIso!=null && requestedNs!=null && exposureAvailable);
        exposure.setEnabled(exposureAvailable); box.addView(exposure,row(52));
        TextView isoLab=help(""); SeekBar iso=slider();
        TextView timeLab=help(""); SeekBar time=slider();
        box.addView(isoLab); box.addView(iso,row(44)); box.addView(timeLab); box.addView(time,row(44));
        long isoMin=Math.max(1,caps.isoMin),isoMax=Math.max(isoMin,caps.isoMax);
        long tMin=Math.max(1,caps.shutterMinNs), tMax=Math.max(tMin,caps.shutterMaxNs);
        iso.setProgress(logProgress(isoMin,isoMax,requestedIso!=null?requestedIso:100));
        time.setProgress(logProgress(tMin,tMax,requestedNs!=null?requestedNs:8_333_333L));
        Switch focus=new Switch(this); focus.setText("Manual focus"); focus.setTextColor(PAPER);
        focus.setChecked(requestedFocus!=null && focusAvailable); focus.setEnabled(focusAvailable); box.addView(focus,row(52));
        TextView focusLab=help(""); SeekBar lens=slider();
        if(focusAvailable && requestedFocus!=null) lens.setProgress(Math.round(100*requestedFocus/caps.focusMax));
        box.addView(focusLab); box.addView(lens,row(44));
        Runnable update=()->{
            boolean e=exposure.isChecked() && exposureAvailable,f=focus.isChecked() && focusAvailable;
            iso.setEnabled(e); time.setEnabled(e); lens.setEnabled(f);
            isoLab.setText("ISO   "+(e?Long.toString(logValue(isoMin,isoMax,iso.getProgress())):exposureAvailable?"Auto":"Unavailable"));
            timeLab.setText("Shutter   "+(e?formatTime(logValue(tMin,tMax,time.getProgress())):exposureAvailable?"Auto":"Unavailable"));
            float diopters=lens.getProgress()/100f*caps.focusMax;
            focusLab.setText("Focus   "+(f?(diopters<.01f?"∞":String.format(Locale.getDefault(),"%.2f D",diopters)):focusAvailable?"Auto":"Unavailable"));
        };
        exposure.setOnCheckedChangeListener((b,on)->update.run()); focus.setOnCheckedChangeListener((b,on)->update.run());
        for(SeekBar s:new SeekBar[]{iso,time,lens}) listen(s,update);
        update.run(); ScrollView scroll=new ScrollView(this); scroll.addView(box);
        AlertDialog dlg=new AlertDialog.Builder(this,R.style.Theme_Stillpoint_CameraDialog).setTitle("Camera controls").setView(scroll)
            .setNeutralButton("Use auto",(dialog,index)->camera.resetPro())
            .setNegativeButton("Cancel",null)
            .setPositiveButton("Apply",(dialog,index)->{
                if(state==null || !state.ready || state.busy || state.front!=caps.front || state.video!=caps.video) return;
                Integer isoRequest=exposure.isChecked()?(int)logValue(isoMin,isoMax,iso.getProgress()):null;
                Long timeRequest=exposure.isChecked()?logValue(tMin,tMax,time.getProgress()):null;
                Float focusRequest=focus.isChecked()?lens.getProgress()/100f*caps.focusMax:null;
                camera.setPro(isoRequest,timeRequest,focusRequest);
            }).create();
        dlg.show(); dlg.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(exposureAvailable || focusAvailable);
    }
    private static long logValue(long min,long max,int pct) {
        return Math.min(max,Math.max(min,Math.round(min*Math.pow((double)max/min,pct/100.))));
    }
    private static int logProgress(long min,long max,long value){
        return max<=min?0:Math.max(0,Math.min(100,(int)Math.round(100*Math.log(Math.max(min,value)/(double)min)/Math.log(max/(double)min))));
    }
    private static String formatTime(long ns){
        if(ns<500_000_000) return "1/"+Math.round(1_000_000_000d/ns)+" s";
        return String.format(Locale.getDefault(),"%.2f s",ns/1_000_000_000d);
    }
    private SeekBar slider(){ SeekBar s=new SeekBar(this); s.setMax(100); s.setProgressTintList(ColorStateList.valueOf(ACCENT)); s.setThumbTintList(ColorStateList.valueOf(ACCENT)); return s; }
    private void listen(SeekBar bar,Runnable changed){ bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
        public void onStartTrackingTouch(SeekBar bar){}
        public void onStopTrackingTouch(SeekBar bar){}
        public void onProgressChanged(SeekBar bar,int value,boolean user){ changed.run(); }
    }); }

    private void toggleDrawer() { if(drawer!=null) closeDrawer(); else openDrawer(); }
    private void closeDrawer() {
        if(drawer==null) return;
        final FrameLayout leaving=drawer;
        drawer=null; drawerBack.setEnabled(false);
        finishDrawerExit();
        if(reducedMotion || !resumed) {
            finder.removeView(leaving);
        } else {
            exitingDrawer=leaving;
            leaving.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            View panel=leaving.getChildAt(0);
            panel.animate().cancel();
            panel.animate().translationY(dp(10)).alpha(0f).setDuration(100)
                    .withEndAction(()->{ if(exitingDrawer==leaving) finishDrawerExit(); }).start();
        }
    }
    private void finishDrawerExit(){
        if(exitingDrawer==null) return;
        FrameLayout outgoing=exitingDrawer;
        exitingDrawer=null;
        outgoing.getChildAt(0).animate().cancel();
        finder.removeView(outgoing);
    }
    private void openDrawer() {
        finishDrawerExit();
        drawer=new FrameLayout(this);
        drawer.setBackgroundColor(0x38000000);
        drawer.setOnClickListener(v->closeDrawer());
        LinearLayout panel=vertical(); panel.setClickable(true); panel.setPadding(dp(16),0,dp(12),dp(8));
        panel.setBackground(palette.surface(GlassMaterial.Surface.PANEL,22));
        LinearLayout head=horizontal();
        TextView title=label("Camera settings",19,PAPER,true);
        head.addView(title,new LinearLayout.LayoutParams(0,dp(52),1));
        head.addView(button("Close","Close camera settings",v->closeDrawer()),new LinearLayout.LayoutParams(dp(60),dp(48)));
        panel.addView(head);
        ScrollView scroll=new ScrollView(this); scroll.setVerticalScrollBarEnabled(true);
        drawerRows=vertical(); scroll.addView(drawerRows);
        panel.addView(scroll,new LinearLayout.LayoutParams(MATCH,0,1));
        FrameLayout.LayoutParams pos=new FrameLayout.LayoutParams(Math.min(finder.getWidth()-dp(16),dp(412)),
            Math.max(dp(100),Math.min(Math.round(finder.getHeight()*.76f),dp(480))),Gravity.BOTTOM|Gravity.END);
        pos.setMargins(dp(8),dp(8),dp(8),dp(8)); drawer.addView(panel,pos);
        finder.addView(drawer,new FrameLayout.LayoutParams(MATCH,MATCH));
        if(!reducedMotion) {
            panel.setAlpha(.35f); panel.setTranslationY(dp(12));
            panel.animate().alpha(1f).translationY(0).setDuration(145)
                    .setInterpolator(new DecelerateInterpolator()).start();
        }
        drawerBack.setEnabled(true); fillDrawer();
        title.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED);
    }
    private void fillDrawer() {
        if(drawer==null) return;
        drawerRows.removeAllViews(); section("FRAMING");
        settingAction("Live framing coach",guides?"On":"Off",v->{ showGuides(); fillDrawer(); },state==null || !state.busy);
        settingToggle("Thirds grid",grid,v->{ grid=!grid; prefs.edit().putBoolean("grid",grid).apply(); overlay.guides(guides,grid); fillDrawer(); });
        float sensitivity=prefs.getFloat("sensitivity",.5f);
        String[] levels={"Low","Balanced","High"}; int level=Math.round(sensitivity*2);
        settingAction("Coach sensitivity",levels[level],v->choose("Coach sensitivity",levels,level,i->{
            float n=i*.5f; camera.setCoachSensitivity(n); prefs.edit().putFloat("sensitivity",n).apply(); fillDrawer();
        }),true);
        section("CAPTURE");
        String[] qualities=state==null?null:state.videoQualityOptions;
        String quality=state==null?"Best":state.videoQuality;
        settingAction("Video quality",quality,v->{
            if(qualities==null || qualities.length==0) return;
            choose("Preferred video quality",qualities,Math.max(0,Arrays.asList(qualities).indexOf(quality)),i->{
                camera.setVideoQuality(qualities[i]); prefs.edit().putString("videoQuality",qualities[i]).apply(); closeDrawer();
            });
        },state!=null && !state.busy && qualities!=null && qualities.length>1);
        if(state!=null && !TextUtils.isEmpty(state.captureSize)) groupNote("Active stream   "+state.captureSize);
        settingAction("Video sound",audio?"On":"Silent",v->{toggleAudio(); fillDrawer();},state==null || !state.busy);
        settingToggle("Shutter haptics",prefs.getBoolean("haptic",true),v->{
            prefs.edit().putBoolean("haptic",!prefs.getBoolean("haptic",true)).apply(); fillDrawer();
        });
        section("ACCESSIBILITY");
        preferenceRow("Reduce motion","reduceMotion");
        preferenceRow("High contrast","highContrast");
        preferenceRow("Reduce transparency","reduceTransparency");
        section("MEDIA");
        groupNote("Originals stay in Gallery. Studio saves a separate edit.");
        settingAction("Photo Studio","Open",v->openStudio(),state==null || !state.busy);
        String videoUri=prefs.getString("lastVideo",null);
        if(videoUri!=null) settingAction("Last recording","Play",v->{
            closeDrawer();
            try{ startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(videoUri),"video/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)); }
            catch(RuntimeException unavailable){ message("Open Movies / Stillpoint in your gallery to play this recording."); }
        },state==null || !state.busy);
        updateRows();
        section("DEVELOPER MODE");
        settingToggle("Sign capture receipts",Provenance.enabled(this),v->{
            Provenance.setEnabled(this,!Provenance.enabled(this)); fillDrawer();
        });
        groupNote("Signs a local receipt for each new original or Studio export.");
        settingAction("Inspect capture","Open",v->{ closeDrawer(); startActivity(new Intent(this,VerificationActivity.class)); },state==null || !state.busy);
    }
    private final Runnable checkUpdatesWhileActive=new Runnable(){
        @Override public void run(){
            main.removeCallbacks(this);
            delayedUpdateCheck=false;
            if(!updatesForeground || updates==null || !updates.automatic()) return;
            if(state!=null && state.busy) {
                delayedUpdateCheck=true;
                return;
            }
            updates.checkIfDue();
            main.postDelayed(this,24L*60*60*1000);
        }
    };

    private void onUpdateCheckChanged(){
        if(isDestroyed() || !updatesForeground) return;
        refreshUpdateIndicator();
        if(drawer!=null && (state==null || !state.busy)) fillDrawer();
    }
    private void refreshUpdateIndicator(){
        if(settingsButton==null || updates==null) return;
        boolean show=updatesForeground && (state==null || !state.busy)
                && updates.snapshot().status==UpdateCheck.Status.AVAILABLE;
        if(show==updateIndicator) return;
        updateIndicator=show;
        centerIcon(settingsButton,show?CameraGlyph.Shape.UPDATE_SETTINGS:CameraGlyph.Shape.SETTINGS,21,PAPER);
        settingsButton.setContentDescription(show?"Open camera settings, update available":"Open camera settings");
    }
    private void updateRows(){
        section("UPDATES");
        groupNote("Camera and Studio work offline. Update checks contact GitHub for the latest stable release from bytexv/galaxy-camera-coach. GitHub receives your IP address and the app name StillpointUpdates. Camera frames, photos and recordings stay on your device.");
        boolean idle=state==null || !state.busy;
        UpdateCheck.State check=updates.snapshot();
        settingAction("Automatic update checks",updates.automatic()?"On":"Off",v->{
            if(state!=null && state.busy) return;
            updates.setAutomatic(!updates.automatic());
            checkUpdatesWhileActive.run();
            fillDrawer();
        },idle);
        groupNote("When enabled, Stillpoint checks up to once a day while you use the app.");
        boolean checking=check.status==UpdateCheck.Status.CHECKING;
        settingAction("Check for updates",checking?"Checking…":"Check now",v->{
            if(state==null || !state.busy) updates.checkNow();
        },idle && !checking);
        switch(check.status){
            case CURRENT: groupNote("No newer stable release found."); break;
            case UNAVAILABLE: groupNote("Couldn’t verify the release. You can try again later."); break;
            case AVAILABLE:
                groupNote("Version "+check.version+" is available on GitHub.");
                settingAction("Open release in browser",check.version,v->openRelease(),idle);
                break;
            default: break;
        }
    }
    private void openRelease(){
        if(state!=null && state.busy) return;
        UpdateCheck.State check=updates.snapshot();
        if(check.status!=UpdateCheck.Status.AVAILABLE || check.releaseUrl.isEmpty()) return;
        Intent web=new Intent(Intent.ACTION_VIEW,Uri.parse(check.releaseUrl));
        web.addCategory(Intent.CATEGORY_BROWSABLE);
        // Select a general web browser while delivering the verified GitHub URI to it.
        Intent browser=new Intent(Intent.ACTION_VIEW,Uri.parse("https:"));
        browser.addCategory(Intent.CATEGORY_BROWSABLE);
        web.setSelector(browser);
        try { startActivity(web); }
        catch(android.content.ActivityNotFoundException missing){ message("Install or enable a web browser to open the release."); }
    }

    private void section(String name){
        TextView title=label(name,11,contrast?PAPER:MUTED,true);
        title.setLetterSpacing(.075f); title.setPadding(dp(3),dp(12),0,dp(5));
        drawerRows.addView(title);
        drawerGroup=vertical();
        drawerGroup.setPadding(dp(12),0,dp(12),0);
        drawerGroup.setBackground(palette.surface(GlassMaterial.Surface.GROUP,13));
        drawerRows.addView(drawerGroup);
    }
    private void groupNote(String value){
        TextView note=help(value); note.setTextColor(contrast?PAPER:MUTED);
        note.setPadding(0,dp(5),0,dp(9)); drawerGroup.addView(note);
    }
    private void preferenceRow(String title,String key){
        String[] choices={"System","On","Off"};
        String selected=prefs.getString(key,choices[0]);
        settingAction(title,selected,v->choose(title,choices,Math.max(0,Arrays.asList(choices).indexOf(selected)),i->{
            prefs.edit().putString(key,choices[i]).apply();
            applyAccessibility(); fillDrawer();
        }),true);
    }
    static boolean reduceMotion(Context context){
        String selected=context.getSharedPreferences("viewfinder",MODE_PRIVATE).getString("reduceMotion","System");
        return "On".equals(selected) || ("System".equals(selected) && !ValueAnimator.areAnimatorsEnabled());
    }
    static boolean highContrast(Context context){
        String selected=context.getSharedPreferences("viewfinder",MODE_PRIVATE).getString("highContrast","System");
        if(!"System".equals(selected)) return "On".equals(selected);
        if(Build.VERSION.SDK_INT>=34){
            UiModeManager manager=context.getSystemService(UiModeManager.class);
            if(manager!=null && manager.getContrast()>=.5f) return true;
        }
        return Settings.Secure.getInt(context.getContentResolver(),"high_text_contrast_enabled",0)==1;
    }
    @Override public void onWindowFocusChanged(boolean focused){
        super.onWindowFocusChanged(focused);
        if(focused && overlay!=null && prefs!=null) applyAccessibility();
    }
    private boolean appearanceSet;
    private void applyAccessibility(){
        if(overlay==null) return;
        GlassMaterial.Palette next=GlassMaterial.resolve(this);
        boolean motion=reduceMotion(this), high=next.contrast, solid=next.solid;
        if(appearanceSet && motion==reducedMotion && high==contrast && solid==reducedTransparency) return;
        palette=next; appearanceSet=true; reducedMotion=motion; contrast=high; reducedTransparency=solid; lastChromeState=-1;
        overlay.accessibility(reducedMotion,contrast);
        card.setBackground(palette.surface(GlassMaterial.Surface.FLOATING,22));
        cue.setTextColor(high?Color.WHITE:PAPER); more.setTextColor(high?Color.WHITE:MUTED);
        utilities.setBackground(palette.surface(GlassMaterial.Surface.FLOATING,25));
        zooms.setBackground(palette.surface(GlassMaterial.Surface.FLOATING,24));
        modes.setBackground(palette.surface(GlassMaterial.Surface.FLOATING,26));
        lastZoomSignature=-1;
        if(drawer!=null) {
            View panel=drawer.getChildAt(0);
            panel.setBackground(palette.surface(GlassMaterial.Surface.PANEL,22));
            if(reducedMotion) { panel.animate().cancel(); panel.setTranslationY(0); panel.setAlpha(1); }
        }
        if(reducedMotion) finishDrawerExit();
        if(camera!=null) renderState();
    }
    private void settingToggle(String title,boolean value,View.OnClickListener listener) { settingAction(title,value?"On":"Off",listener,true); }
    private void settingAction(String title,String value,View.OnClickListener listener,boolean enabled) {
        LinearLayout line=horizontal(); line.setBackground(ripple(Color.TRANSPARENT,8));
        line.setFocusable(true); line.setOnClickListener(listener); line.setContentDescription(title+", "+value);
        line.addView(label(title,15,PAPER,false),new LinearLayout.LayoutParams(0,dp(48),1));
        line.addView(label(value==null?"":value,14,ACCENT,true)); enable(line,enabled);
        drawerGroup.addView(line,new LinearLayout.LayoutParams(MATCH,WRAP));
    }
    private interface Pick { void selected(int which); }
    private void choose(String title,String[] values,int initial,Pick pick) {
        new AlertDialog.Builder(this,R.style.Theme_Stillpoint_CameraDialog).setTitle(title).setSingleChoiceItems(values,initial,(d,i)->{
            pick.selected(i); d.dismiss();
        }).setNegativeButton("Cancel",null).show();
    }

    /** Preview and analysis use these exact camera-output bounds in every window shape. */
    private final class CaptureFrame extends FrameLayout {
        private float aspect;
        CaptureFrame(){ super(MainActivity.this); }
        void setAspect(float value){
            if(Float.isFinite(value) && value>0 && Math.abs(value-aspect)>.002f){
                aspect=value;
                requestLayout();
            }
        }
        @Override protected void onMeasure(int widthSpec,int heightSpec){
            if(aspect<=0){ super.onMeasure(widthSpec,heightSpec); return; }
            int width=MeasureSpec.getSize(widthSpec), height=MeasureSpec.getSize(heightSpec);
            if(height*aspect>width) height=Math.max(1,Math.round(width/aspect));
            else width=Math.max(1,Math.round(height*aspect));
            super.onMeasure(MeasureSpec.makeMeasureSpec(width,MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(height,MeasureSpec.EXACTLY));
        }
    }

    private void message(String s){ Toast.makeText(this,s,Toast.LENGTH_SHORT).show(); }
    private void enable(View v,boolean enabled){ v.setEnabled(enabled); v.setAlpha(enabled?1f:.44f); }
    private int dp(float value){ return Math.round(value*getResources().getDisplayMetrics().density); }
    private LinearLayout vertical(){ LinearLayout layout=new LinearLayout(this); layout.setOrientation(LinearLayout.VERTICAL); return layout; }
    private LinearLayout horizontal(){ LinearLayout layout=new LinearLayout(this); layout.setOrientation(LinearLayout.HORIZONTAL); layout.setGravity(Gravity.CENTER_VERTICAL); return layout; }
    private LinearLayout.LayoutParams row(int height){ return new LinearLayout.LayoutParams(MATCH,dp(height)); }
    private TextView label(String text,int size,int color,boolean bold){
        TextView t=new TextView(this); t.setText(text); t.setTextColor(color); t.setTextSize(size);
        t.setGravity(Gravity.CENTER_VERTICAL); t.setIncludeFontPadding(true);
        t.setTypeface(Typeface.create(bold?"sans-serif-medium":"sans-serif",Typeface.NORMAL)); return t;
    }
    private TextView button(String text,String description,View.OnClickListener action){
        Button b=new Button(this,null,android.R.attr.borderlessButtonStyle);
        b.setAllCaps(false); b.setPadding(dp(4),0,dp(4),0); b.setMinWidth(0); b.setMinimumWidth(0);
        b.setMinHeight(0); b.setMinimumHeight(0); b.setText(text); b.setGravity(Gravity.CENTER);
        b.setTextSize(14); b.setLetterSpacing(0); b.setTextColor(PAPER);
        b.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL)); b.setSingleLine(true);
        b.setContentDescription(description); b.setOnClickListener(action); b.setBackground(ripple(Color.TRANSPARENT,14));
        return b;
    }
    private void centerIcon(TextView button,CameraGlyph.Shape shape,int size,int color){
        glyph(button,shape,size,color,false);
        button.setPadding(dp((48-size)*.5f),0,0,0);
    }
    private void glyph(TextView t,CameraGlyph.Shape s,int size,int color,boolean stacked){
        CameraGlyph icon=new CameraGlyph(s,dp(size),color);
        t.setCompoundDrawables(stacked?null:icon,stacked?icon:null,null,null);
        if(stacked) { t.setCompoundDrawablePadding(dp(2)); t.setPadding(dp(3),dp(5),dp(3),0); t.setTextSize(12); }
    }
    private GradientDrawable shape(int fill,int rad,int border) {
        GradientDrawable bg=new GradientDrawable(); bg.setColor(fill); bg.setCornerRadius(dp(rad));
        if(border!=0)bg.setStroke(dp(1),border); return bg;
    }
    private RippleDrawable glassButton(int radius){
        return new RippleDrawable(ColorStateList.valueOf(0x558f8d88),
                palette.surface(GlassMaterial.Surface.SELECTED,radius),shape(Color.WHITE,radius,0));
    }
    private RippleDrawable ripple(int fill,int radius){
        return new RippleDrawable(ColorStateList.valueOf(0x447e7e7e),shape(fill,radius,0),shape(Color.WHITE,radius,0));
    }
    private TextView help(String s){ TextView t=label(s,14,MUTED,false); t.setPadding(0,dp(4),0,dp(6)); return t; }
    private LinearLayout dialogBox(){ LinearLayout b=vertical(); b.setBackgroundColor(PANEL); b.setPadding(dp(22),dp(8),dp(22),dp(8)); return b; }

}
