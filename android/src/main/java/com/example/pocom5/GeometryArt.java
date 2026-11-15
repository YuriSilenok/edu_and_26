package com.example.pocom5;

import android.content.Context;
import android.graphics.*;
import android.view.View;
import android.widget.Button;
import org.json.*;

/** Geometry is drawn with paths and strokes; it never depends on font glyph coverage. */
final class GeometryArt {
    private static void paint(Canvas canvas,JSONObject scene,int width,int height) {
        if(scene==null)return;
        Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        int columns=Math.max(1,scene.optInt("columns",1)),rows=Math.max(1,scene.optInt("rows",1));
        float pad=8*canvas.getDensity()/160f;
        if(pad<=0)pad=8;
        float size=Math.min((width-pad*2)/columns,(height-pad*2)/rows)*.70f;
        float inset=size/2+pad;
        JSONArray items=scene.optJSONArray("items");if(items==null)return;
        for(int i=0;i<items.length();i++){
            JSONObject item=items.optJSONObject(i);String kind=item.optString("kind");
            float x=inset+(width-inset*2)*(float)item.optDouble("x",.5);
            float y=inset+(height-inset*2)*(float)item.optDouble("y",.5);
            float radius=size/2*(float)item.optDouble("scale",1);
            paint.setColor(item.has("color")?Color.parseColor(item.optString("color")):UiStyle.TEXT);
            paint.setStyle(kind.endsWith("outline")?Paint.Style.STROKE:Paint.Style.FILL);paint.setStrokeWidth(Math.max(2,size*.07f));
            if(kind.startsWith("circle"))canvas.drawCircle(x,y,radius,paint);
            else if(kind.startsWith("square"))canvas.drawRect(x-radius,y-radius,x+radius,y+radius,paint);
            else if(kind.equals("rectangle"))canvas.drawRect(x-radius,y-radius*.55f,x+radius,y+radius*.55f,paint);
            else if(kind.equals("marker")){paint.setColor(UiStyle.BORDER);canvas.drawCircle(x,y,Math.max(2,radius*.10f),paint);}
            else if(kind.equals("question")){paint.setTextSize(size);paint.setTextAlign(Paint.Align.CENTER);canvas.drawText("?",x,y-(paint.ascent()+paint.descent())/2,paint);}
            else {
                Path path=new Path();int vertices=kind.equals("triangle")?3:kind.equals("diamond")?4:10;
                for(int point=0;point<vertices;point++){
                    double angle=-Math.PI/2+point*2*Math.PI/vertices;
                    float r=radius*(kind.equals("star")&&point%2==1?.43f:1);
                    float px=x+(float)Math.cos(angle)*r,py=y+(float)Math.sin(angle)*r;
                    if(point==0)path.moveTo(px,py);else path.lineTo(px,py);
                }
                path.close();canvas.drawPath(path,paint);
            }
        }
    }
    static final class Visual extends View {
        private JSONObject scene;
        Visual(Context c){super(c);}
        void bind(JSONObject value){scene=value;requestLayout();invalidate();}
        @Override protected void onMeasure(int w,int h){
            int rows=scene==null?1:Math.max(1,scene.optInt("rows",1));
            setMeasuredDimension(MeasureSpec.getSize(w),resolveSize(UiStyle.dp(getContext(),Math.min(220,Math.max(76,rows*56))),h));
        }
        @Override protected void onDraw(Canvas c){super.onDraw(c);paint(c,scene,getWidth(),getHeight());}
    }
    static final class Option extends Button {
        private final JSONObject scene;
        Option(Context c,JSONObject scene){super(c);this.scene=scene;}
        @Override protected void onDraw(Canvas c){super.onDraw(c);paint(c,scene,getWidth(),getHeight());}
    }
}
