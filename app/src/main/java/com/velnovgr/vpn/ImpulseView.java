package com.velnovgr.vpn;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.View;

/** A projection of tunnel state. Time controls only the motion, never the result. */
final class ImpulseView extends View {
    enum Stage { OFF, OPENING, CHECKING, ONLINE, ERROR, STOPPING }
    private final TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final float scale;
    private static final int GREEN=0xff70ebc2, RED=0xffff97a8, PURPLE=0xffd6b1ff, GRAY=0xffaba6bc;
    private final String device, entry, exit;
    private final boolean motion;
    private Stage stage;
    private long started;

    ImpulseView(Context context, String device, String entry, String exit, boolean motion) {
        super(context);
        this.device=device;
        this.entry=entry;
        this.exit=exit;
        this.motion=motion;
        scale=getResources().getDisplayMetrics().density;
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(2);
        paint.setTextSize(12);
        paint.setTextAlign(Paint.Align.CENTER);
        setContentDescription(device+" → "+entry+(exit==null?"":" → "+exit));
    }

    void update(Stage next, long since) {
        if (stage==next && started==since) return;
        stage=next;
        started=since;
        invalidate();
    }

    private void node(Canvas c,float x,String name,int type,int color,float width) {
        c.save();
        c.translate(x,0);
        paint.setColor(color);
        paint.setStyle(Paint.Style.FILL);
        paint.setAlpha(28);
        c.drawRoundRect(-19,-19,19,19,11,11,paint);
        paint.setColor(color);
        paint.setStyle(Paint.Style.STROKE);
        c.drawRoundRect(-19,-19,19,19,11,11,paint);
        if(type==0){
            c.drawRoundRect(-7,-12,7,12,3,3,paint);
            c.drawLine(-1,9,1,9,paint);
        } else if(type==1){
            for(int y=-9;y<=1;y+=10){
                c.drawRoundRect(-11,y,11,y+7,2,2,paint);
                c.drawPoint(-7,y+3.5f,paint);
            }
        } else {
            c.drawCircle(0,0,11,paint);
            c.drawOval(-5,-11,5,11,paint);
            c.drawLine(-11,0,11,0,paint);
        }
        paint.setStyle(Paint.Style.FILL);
        c.drawText(TextUtils.ellipsize(name,paint,width,TextUtils.TruncateAt.END).toString(),0,40,paint);
        c.restore();
    }

    private void arrow(Canvas c,float a,float b,int color,long ms,boolean head) {
        if(b<=a)return;
        boolean waiting=color==PURPLE;
        float p=waiting && motion ? Math.min(1,ms/210f):1;
        float x=a+(b-a)*p*(2-p);
        paint.setColor(color);
        paint.setStyle(Paint.Style.FILL);
        if(color==GRAY){
            for(float i=a;i<b;i+=7)c.drawLine(i,0,Math.min(i+3,b),0,paint);
            return;
        }
        c.drawLine(a,0,x,0,paint);
        if(!head)return;
        c.drawLine(x-5*p,-4*p,x,0,paint);
        c.drawLine(x-5*p,4*p,x,0,paint);
        if(waiting && p==1){
            for(int j=-1;j<=1;j++){
                if(motion)paint.setAlpha((int)(158+96*Math.cos(ms*.011-j*1.1)));
                c.drawCircle((a+b)/2+j*8,12,2.4f,paint);
            }
        }
        if(color==RED){
            float mid=(a+b)/2;
            c.drawCircle(mid,0,8,paint);
            paint.setColor(0xff211827);
            c.drawLine(mid-3,-3,mid+3,3,paint);
            c.drawLine(mid-3,3,mid+3,-3,paint);
        }
    }

    @Override protected void onDraw(Canvas c) {
        if(stage==null)return;
        float w=Math.max(265,getWidth()/scale), unit=getWidth()/w;
        c.save();
        c.scale(unit,unit);
        c.translate(0,29);
        boolean multi=exit!=null, checking=stage==Stage.CHECKING;
        int color=switch(stage){
            case OFF, STOPPING -> GRAY;
            case ONLINE -> GREEN;
            case ERROR -> RED;
            default -> PURPLE;
        };
        long ms=Math.max(0,SystemClock.elapsedRealtime()-started);
        float a=multi?w*.12f:w*.22f,b=multi?w*.41f:w*.78f,d=w*.88f,h=(b+d)/2;
        // A local adapter starting is not a handshake. Only a verified route is green.
        int first=multi && checking?GRAY:color;
        node(c,a,device,0,color==GRAY?GRAY:PURPLE,w*.23f);
        arrow(c,a+21,b-21,first,ms,true);
        node(c,b,entry,1,first,w*.29f);
        if(multi){
            int last=stage==Stage.OPENING?GRAY:color;
            arrow(c,b+21,h-16,last,ms,false);
            paint.setColor(GRAY);
            for(int i=-1;i<=1;i++)c.drawCircle(h+i*8,0,2.4f,paint);
            arrow(c,h+16,d-21,last,ms,true);
            node(c,d,exit,2,last,w*.23f);
        }
        c.restore();
        if(motion&&color==PURPLE&&isShown())postInvalidateDelayed(32);
    }
}
