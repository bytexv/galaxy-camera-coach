package dev.stillpoint.camera;

import android.app.ActivityManager;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.provider.Settings;

/** Stationary translucent surfaces. The preview or editor image naturally shows through the face. */
final class GlassMaterial {
    enum Surface { FLOATING, PANEL, GROUP, SELECTED }

    static boolean reduceTransparency(Context context){
        return reduceTransparency(context,MainActivity.highContrast(context));
    }
    private static boolean reduceTransparency(Context context,boolean highContrast){
        if (highContrast || Build.VERSION.SDK_INT<31) return true;
        ActivityManager memory=context.getSystemService(ActivityManager.class);
        if(memory!=null && memory.isLowRamDevice()) return true;
        String preference=context.getSharedPreferences("viewfinder",Context.MODE_PRIVATE)
                .getString("reduceTransparency","System");
        if(!"System".equals(preference)) return "On".equals(preference);
        return Settings.Global.getInt(context.getContentResolver(),"disable_window_blurs",0)!=0;
    }

    /** Resolve system preferences once for a screen, then reuse them across its controls. */
    static final class Palette {
        final boolean solid, contrast;
        private final float density;
        private Palette(Context context){
            density=context.getResources().getDisplayMetrics().density;
            contrast=MainActivity.highContrast(context);
            solid=reduceTransparency(context,contrast);
        }
        Drawable surface(Surface kind,int radiusDp){
            return new Finish(kind,density,radiusDp,solid,contrast);
        }
    }
    static Palette resolve(Context context){ return new Palette(context); }
    static Drawable surface(Context context,Surface kind,int radiusDp){
        return resolve(context).surface(kind,radiusDp);
    }

    private static final class Finish extends Drawable {
        private final Surface kind;
        private final float density, radius;
        private final boolean solid, contrast;
        private final RectF area=new RectF();
        private final Paint face=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rim=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glint=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path bevel=new Path();
        private int alpha=255;
        Finish(Surface kind,float density,int radiusDp,boolean solid,boolean contrast){
            this.kind=kind; this.density=density; this.radius=radiusDp*density;
            this.solid=solid; this.contrast=contrast;
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth((contrast?1.35f:.85f)*density);
            glint.setStyle(Paint.Style.STROKE);
            glint.setStrokeWidth(.8f*density); glint.setStrokeCap(Paint.Cap.ROUND);
        }
        @Override protected void onBoundsChange(Rect bounds){
            float inset=rim.getStrokeWidth()*.5f;
            area.set(bounds); area.inset(inset,inset);
            if(area.isEmpty()) return;
            int top, bottom;
            switch(kind){
                case SELECTED: top=0xd761594b; bottom=0xe3363431; break;
                case PANEL: top=0xc62f353d; bottom=0xe015191e; break;
                case GROUP: top=0x65585f65; bottom=0x7022262c; break;
                default: top=0xc3333b45; bottom=0xd314171d;
            }
            if(solid){
                face.setColor(contrast?(kind==Surface.SELECTED?0xff393530:Color.BLACK)
                        :kind==Surface.SELECTED?0xff46423d:kind==Surface.GROUP?0xff303236:0xff202225);
                rim.setColor(contrast?0xffeeeae2:0xff777a7d);
            } else {
                face.setShader(new LinearGradient(area.left,area.top,area.right,area.bottom,top,bottom,Shader.TileMode.CLAMP));
                rim.setShader(new LinearGradient(area.left,area.top,area.right,area.bottom,
                        new int[]{0xb9e4eaff,0x4dced4dd,0x31777a80,0x9bd7ccbb},
                        new float[]{0,.32f,.74f,1},Shader.TileMode.CLAMP));
                float r=Math.min(radius,Math.min(area.width()*.5f,area.height()*.5f));
                float step=2*density;
                float x=area.left+step,y=area.top+step;
                float end=Math.min(area.right-r, x+r+Math.min(42*density,area.width()*.28f));
                bevel.reset();
                bevel.moveTo(x,y+r);
                bevel.quadTo(x,y,x+r,y);
                bevel.lineTo(Math.max(x+r,end),y);
                glint.setShader(new LinearGradient(x,y,Math.max(x+density,end),y,
                        kind==Surface.SELECTED?0xb6fff0ca:0x90f5faff,0x00ffffff,Shader.TileMode.CLAMP));
            }
            applyAlpha();
        }
        private void applyAlpha(){
            face.setAlpha(alpha); rim.setAlpha(alpha); glint.setAlpha(alpha);
        }
        @Override public void draw(Canvas canvas){
            if(area.isEmpty()) return;
            canvas.drawRoundRect(area,radius,radius,face);
            canvas.drawRoundRect(area,radius,radius,rim);
            if(!solid) canvas.drawPath(bevel,glint);
        }
        @Override public void setAlpha(int value){ alpha=value; applyAlpha(); invalidateSelf(); }
        @Override public void setColorFilter(ColorFilter filter){
            face.setColorFilter(filter); rim.setColorFilter(filter); glint.setColorFilter(filter); invalidateSelf();
        }
        @Override public int getOpacity(){ return PixelFormat.TRANSLUCENT; }
    }
    private GlassMaterial() {}
}
