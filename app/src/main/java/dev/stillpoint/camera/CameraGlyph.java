package dev.stillpoint.camera;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;

/** Small camera-control symbols drawn at a common 24-unit scale. */
final class CameraGlyph extends Drawable {
    enum Shape { MARK, GUIDES, STUDIO, FLIP, SOUND, MUTE, LOOK, SETTINGS, UPDATE_SETTINGS }
    private final Shape shape;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    CameraGlyph(Shape shape, int size, int color) {
        this.shape=shape;
        setBounds(0,0,size,size);
        p.setColor(color);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.7f);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeCap(Paint.Cap.ROUND);
    }
    @Override public void draw(Canvas c) {
        int save=c.save();
        c.translate(getBounds().left,getBounds().top);
        c.scale(getBounds().width()/24f,getBounds().height()/24f);
        switch(shape) {
            case MARK:
                path(c,3,10,3,4,9,4);
                path(c,15,20,21,20,21,14);
                c.drawCircle(12,12,2.6f,p);
                break;
            case GUIDES:
                c.drawRoundRect(3,3,21,21,3,3,p);
                c.drawLine(9,4,9,20,p); c.drawLine(15,4,15,20,p);
                c.drawLine(4,9,20,9,p); c.drawLine(4,15,20,15,p);
                break;
            case STUDIO:
                c.drawRoundRect(3,3,21,21,3,3,p);
                c.drawCircle(8.5f,8,1.6f,p);
                path(c,4,18,10,12,14,16,17,12.5f,21,16);
                break;
            case FLIP:
                c.drawArc(3,5,21,19,208,132,false,p);
                path(c,20.7f,5,20.7f,10,15.8f,10);
                c.drawArc(3,5,21,19,28,132,false,p);
                path(c,3.3f,19,3.3f,14,8.2f,14);
                break;
            case SOUND:
            case MUTE:
                path(c,3,10,7,10,12,5,12,19,7,14,3,14,3,10);
                if(shape==Shape.SOUND) {
                    c.drawArc(10,7,18,17,-56,112,false,p);
                    c.drawArc(8,3,22,21,-54,108,false,p);
                } else { path(c,16,9,22,15); path(c,22,9,16,15); }
                break;
            case UPDATE_SETTINGS:
            case SETTINGS:
                c.drawLine(3,7,11,7,p); c.drawLine(15,7,21,7,p); c.drawCircle(13,7,2,p);
                c.drawLine(3,16,7,16,p); c.drawLine(11,16,21,16,p); c.drawCircle(9,16,2,p);
                if(shape==Shape.UPDATE_SETTINGS){
                    int previous=p.getColor();
                    p.setStyle(Paint.Style.FILL); p.setColor(FramingOverlay.ACCENT); c.drawCircle(21,2,2.3f,p);
                    p.setColor(previous); p.setStyle(Paint.Style.STROKE);
                }
                break;
            case LOOK:
                c.drawCircle(9,11,5,p);
                c.drawCircle(15,13,5,p);
                break;
        }
        c.restoreToCount(save);
    }
    private void path(Canvas c,float... coords) {
        Path path=new Path();
        path.moveTo(coords[0],coords[1]);
        for(int i=2;i<coords.length;i+=2) path.lineTo(coords[i],coords[i+1]);
        c.drawPath(path,p);
    }
    @Override public void setAlpha(int alpha) {p.setAlpha(alpha);}
    @Override public void setColorFilter(ColorFilter filter) {p.setColorFilter(filter);}
    @Override public int getOpacity(){return PixelFormat.TRANSLUCENT;}
}
