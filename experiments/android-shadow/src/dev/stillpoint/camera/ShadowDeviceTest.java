package dev.stillpoint.camera;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Matrix;
import android.net.Uri;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.Log;
import android.view.View;

import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/** Research-only. No candidate, score or result is sent to the app's camera controls. */
@RunWith(AndroidJUnit4.class)
public final class ShadowDeviceTest {
    private final Instrumentation inst=InstrumentationRegistry.getInstrumentation();
    private final Context context=inst.getTargetContext();
    private static final String TAG="StillpointShadow";
    private MainActivity activity;
    private String trace;
    private void report(String text){Log.i(TAG,trace+" "+text);}

    private static Field field(Class<?> type,String name) throws Exception {
        Field f=type.getDeclaredField(name); f.setAccessible(true); return f;
    }
    private static Object field(Object obj,String name) throws Exception { return field(obj.getClass(),name).get(obj); }
    private interface Read<T>{ T get() throws Exception; }
    private <T> T main(Read<T> read) {
        AtomicReference<T> out=new AtomicReference<>();
        AtomicReference<Exception> error=new AtomicReference<>();
        inst.runOnMainSync(()->{try{out.set(read.get());}catch(Exception e){error.set(e);}});
        if(error.get()!=null) throw new AssertionError(error.get());
        return out.get();
    }
    private static void until(String reason,long maxMs,BooleanSupplier predicate) {
        long end=SystemClock.elapsedRealtime()+maxMs;
        while(SystemClock.elapsedRealtime()<end) {
            if (predicate.getAsBoolean()) return;
            SystemClock.sleep(100);
        }
        fail(reason);
    }
    private static double[] readNumbers(File path) throws Exception {
        String[] words=new String(Files.readAllBytes(path.toPath()),StandardCharsets.US_ASCII).trim().split("\\s+");
        double[] out=new double[words.length];
        for(int i=0;i<out.length;i++) {out[i]=Double.parseDouble(words[i]);assertTrue(Double.isFinite(out[i]));}
        return out;
    }
    private boolean ready() {return main(()->{
        CameraSession.State s=(CameraSession.State)field(activity,"state");
        return s!=null && s.ready && !s.busy;
    });}
    private String cue() {return main(()->{
        Coach.Result r=(Coach.Result)field(activity,"result");
        return r==null?"none":r.feature+"/"+r.cue+"/"+r.hasTarget;
    });}
    private String photo() {
        String before=context.getSharedPreferences("viewfinder",0).getString("lastPhoto","");
        assertTrue(main(()->{
            View shutter=(View)field(activity,"shutter");
            return shutter.isEnabled() && "Take photo".contentEquals(shutter.getContentDescription()) && shutter.performClick();
        }));
        until("Shutter did not finalize a MediaStore original",18000,()->{
            String now=context.getSharedPreferences("viewfinder",0).getString("lastPhoto","");
            return !before.equals(now) && !now.isEmpty();
        });
        Uri uri=Uri.parse(context.getSharedPreferences("viewfinder",0).getString("lastPhoto",""));
        try(Cursor c=context.getContentResolver().query(uri,new String[]{MediaStore.Images.Media.WIDTH,
                MediaStore.Images.Media.HEIGHT,MediaStore.Images.Media.SIZE,MediaStore.Images.Media.IS_PENDING,
                MediaStore.Images.Media.MIME_TYPE},null,null,null)){
            assertNotNull(c); assertTrue(c.moveToFirst()); assertTrue(c.getLong(2)>0);
            assertEquals(0,c.getInt(3));assertEquals("image/jpeg",c.getString(4));
            return c.getInt(0)+"x"+c.getInt(1);
        }
    }

    private static final int W=ObservedFeatures.W,H=ObservedFeatures.H;
    private static final class Phase {
        final String name; final int warmup;
        int attempted,rejected,warmed,signFlips,previousSign,changes,lastSignature;
        double absoluteDeltaChange,previousDelta,maxStep,clippedSum,frameMaeSum,frameMaeMax;
        final int[] previousLuma=new int[W*H];
        long previousAt;
        final List<Double> total=new ArrayList<>(), sample=new ArrayList<>(), score=new ArrayList<>(), gaps=new ArrayList<>();
        Phase(String name,int warmup){this.name=name;this.warmup=warmup;}
        synchronized int count(){return total.size();}
        synchronized void accept(long start,long mid,long end,double delta,int signature,double clipping,int[] luma) {
            if(warmed<warmup){warmed++;return;}
            int sign=Math.abs(delta)<=1e-6?0:delta>0?1:-1;
            if(!total.isEmpty()){
                if(sign!=0 && previousSign!=0 && sign!=previousSign)signFlips++;
                if(signature!=lastSignature)changes++;
                double step=Math.abs(delta-previousDelta);absoluteDeltaChange+=step;maxStep=Math.max(step,maxStep);
                gaps.add((start-previousAt)/1e6);
                long absoluteChange=0;
                for(int i=0;i<luma.length;i++)absoluteChange+=Math.abs(luma[i]-previousLuma[i]);
                double mae=absoluteChange/(255.0*luma.length);
                frameMaeSum+=mae;frameMaeMax=Math.max(frameMaeMax,mae);
            }
            System.arraycopy(luma,0,previousLuma,0,luma.length);
            lastSignature=signature;previousDelta=delta;previousAt=start;previousSign=sign;clippedSum+=clipping;
            total.add((end-start)/1e6);sample.add((mid-start)/1e6);score.add((end-mid)/1e6);
        }
        double pct(List<Double> xs,double p){
            List<Double> sorted=new ArrayList<>(xs);Collections.sort(sorted);
            return sorted.isEmpty()?0:sorted.get(Math.max(0,(int)Math.ceil(p*sorted.size())-1));
        }
        synchronized String summary(){
            return String.format(Locale.ROOT,
                    "phase=%s warmup=%d pairs=%d attempted=%d mapping_reject=%d total_p50_ms=%.3f total_p95_ms=%.3f total_p99_ms=%.3f total_max_ms=%.3f sample_p95_ms=%.3f score_p95_ms=%.3f interval_p50_ms=%.1f sign_flips=%d signature_changes=%d mean_abs_margin_step=%.6f max_abs_margin_step=%.6f mean_clipped_luma_fraction=%.4f mean_frame_mae=%.6f max_frame_mae=%.6f",
                    name,warmed,count(),attempted,rejected,pct(total,.50),pct(total,.95),pct(total,.99),pct(total,1),
                    pct(sample,.95),pct(score,.95),pct(gaps,.50),signFlips,changes,absoluteDeltaChange/Math.max(1,count()-1),
                    maxStep,clippedSum/Math.max(1,count()),frameMaeSum/Math.max(1,count()-1),frameMaeMax);
        }
    }

    private static final class Observer implements ImageAnalysis.Analyzer {
        final CameraSession session;
        final ImageAnalysis.Analyzer original;
        final Field projection,heat;
        final double[] weights;
        final Matrix mapping=new Matrix();
        final float[] m=new float[9];
        final int[] a=new int[W*H],b=new int[W*H];
        volatile Phase phase;
        volatile String failure;
        volatile int received,delegated;
        long last;
        Observer(CameraSession session,ImageAnalysis.Analyzer original,double[] weights) throws Exception {
            this.session=session;this.original=original;this.weights=weights;
            projection=field(CameraSession.class,"projection"); heat=field(CameraSession.class,"heat");
        }
        @Override public void analyze(ImageProxy image) {
            received++;
            try {
                Phase period=phase;
                long now=SystemClock.elapsedRealtime();
                if(period!=null && now-last>=220 && heat.getInt(session)<2) {
                    last=now;period.attempted++;
                    PreviewAnalyzer.Projection p=(PreviewAnalyzer.Projection)projection.get(session);
                    if(p==null)period.rejected++; else observe(image,p,period);
                }
            } catch(Exception e) {failure=e.toString();}
            finally {delegated++; original.analyze(image);}
        }
        private void observe(ImageProxy image,PreviewAnalyzer.Projection p,Phase period){
            long start=SystemClock.elapsedRealtimeNanos();
            mapping.setConcat(image.getImageInfo().getSensorToBufferTransformMatrix(),p.viewToSensor);
            mapping.getValues(m);
            ImageProxy.PlaneProxy plane=image.getPlanes()[0];
            ByteBuffer buf=plane.getBuffer();int initialPosition=buf.position();
            if(!sample(a,.02f,image,p,plane,buf) || !sample(b,.18f,image,p,plane,buf)){
                period.rejected++;return;
            }
            if(initialPosition!=buf.position())throw new IllegalStateException("Modified input buffer position");
            long mid=SystemClock.elapsedRealtimeNanos();
            double[] fa=ObservedFeatures.extract(a),fb=ObservedFeatures.extract(b);
            double delta=ObservedFeatures.score(weights,fa)-ObservedFeatures.score(weights,fb);
            long end=SystemClock.elapsedRealtimeNanos();
            if(!Double.isFinite(delta))throw new IllegalArgumentException("Non-finite learned margin");
            int signature=1;
            for(int i=0;i<a.length;i+=17)signature=31*signature+a[i]; // Aggregate only; never persist frame bytes.
            period.accept(start,mid,end,delta,signature,(fa[2]+fa[3]+fb[2]+fb[3])*.5,a);
        }
        private boolean sample(int[] out,float left,ImageProxy image,PreviewAnalyzer.Projection p,
                               ImageProxy.PlaneProxy plane,ByteBuffer buf){
            float dw=.8f*p.width/W,dh=.8f*p.height/H;
            int offset=buf.position(),limit=buf.limit(),stride=plane.getRowStride(),pixel=plane.getPixelStride();
            for(int y=0;y<H;y++)for(int x=0;x<W;x++){
                int sum=0;
                for(int sy=0;sy<2;sy++)for(int sx=0;sx<2;sx++){
                    float vx=left*p.width+(x+.25f+.5f*sx)*dw,vy=.10f*p.height+(y+.25f+.5f*sy)*dh;
                    float fx=m[0]*vx+m[1]*vy+m[2],fy=m[3]*vx+m[4]*vy+m[5];
                    if(!(fx>=0 && fx<image.getWidth() && fy>=0 && fy<image.getHeight()))return false;
                    int index=offset+(int)fy*stride+(int)fx*pixel;
                    if(index<offset || index>=limit)return false;
                    int luma=buf.get(index)&255;
                    // Same limited-range assumption as the release YUV analysis. Actual encoded JPEG is untouched.
                    sum+=Math.max(0,Math.min(255,((luma-16)*255+109)/219));
                }
                out[y*W+x]=(sum+2)/4;
            }
            return true;
        }
    }
    private void waitPhase(Observer o,Phase phase,int samples){
        o.phase=phase;
        until("No CameraX sample budget for "+phase.name,60000,()->o.failure!=null || phase.count()>=samples);
        o.phase=null; assertNull(o.failure);
        report(phase.summary());
    }

    @Test public void sampledCameraAndShutterRemainLiveWithShadowScorer() throws Exception {
        trace=InstrumentationRegistry.getArguments().getString("shadowRun","");
        assertTrue(trace.matches("shadow-[0-9.-]+"));
        File dir=context.getFilesDir();
        double[] weights=readNumbers(new File(dir,"shadow.weights"));
        double[] golden=readNumbers(new File(dir,"shadow.golden"));
        int[] fixture=new int[W*H];for(int i=0;i<fixture.length;i++)fixture[i]=(i*17+i/7)%256;
        double[] measured=ObservedFeatures.extract(fixture);
        assertEquals(measured.length+1,golden.length);assertEquals(measured.length,weights.length);
        for(int i=0;i<measured.length;i++)assertEquals(golden[i],measured[i],1e-12);
        assertEquals(golden[measured.length],ObservedFeatures.score(weights,measured),1e-12);
        context.getSharedPreferences("viewfinder",0).edit().putBoolean("guides",true).apply();
        Intent launch=context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
        assertNotNull(launch);launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        activity=(MainActivity)inst.startActivitySync(launch);
        try {
            until("Launcher camera not ready",22000,this::ready); SystemClock.sleep(1900);
            String beforeCue=cue(), beforePhoto=photo();until("Baseline capture busy",5000,this::ready);
            CameraSession session=main(()->(CameraSession)field(activity,"camera"));
            ImageAnalysis analysis=main(()->(ImageAnalysis)field(session,"analysis"));assertNotNull(analysis);
            ExecutorService worker=(ExecutorService)field(session,"worker");
            ImageAnalysis.Analyzer original=(ImageAnalysis.Analyzer)field(session,"analyzer");
            Observer obs=new Observer(session,original,weights);
            inst.runOnMainSync(()->analysis.setAnalyzer(worker,obs));
            try {
                waitPhase(obs,new Phase("static",10),40);
                String observedCue=cue();
                Phase capture=new Phase("capture",0);
                obs.phase=capture;
                until("No shadow samples before shutter",3500,()->capture.count()>=2);
                long trigger=SystemClock.elapsedRealtime();
                String withObserverPhoto=photo();assertEquals(beforePhoto,withObserverPhoto);
                long savedAfter=SystemClock.elapsedRealtime()-trigger;
                until("No samples after capture",5000,()->capture.count()>=4);
                obs.phase=null;
                report("CAPTURE finalized_with_observer_ms="+savedAfter+" nearby_scored_pairs="+capture.count());
                until("Shadow capture busy",5000,this::ready);
                report("REQUEST_MOTION");
                waitPhase(obs,new Phase("synthetic_motion",3),50);
                report("OUTPUT baseline="+beforePhoto+" observed="+withObserverPhoto+" baseline_cue="+beforeCue+
                        " shadow_cue="+observedCue+" same_static_cue="+beforeCue.equals(observedCue)+
                        " received="+obs.received+" delegated="+obs.delegated+" parity=pass label_accuracy=unmeasured");
                assertTrue(obs.delegated>0);assertTrue(Math.abs(obs.received-obs.delegated)<=1);
            } finally {
                inst.runOnMainSync(()->analysis.setAnalyzer(worker,original));
            }
        } finally {
            Activity active=activity;inst.runOnMainSync(active::finish);
        }
    }
}
