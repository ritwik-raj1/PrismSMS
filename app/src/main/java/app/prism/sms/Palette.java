package app.prism.sms;

import android.content.Context;
import android.graphics.Color;
import android.os.Build;

/** Shared palette for the inbox, settings and notification activities. */
final class Palette {
    private Palette() {}
    // Accent, gradient stops, raised surface and (for night palettes) canvas.
    static final int[][] LIGHT_COLORS = {
        {0xff434aa0,0xffe4e5ff,0xfff7e5ff,0xfff0eff8},
        {0xff6537ab,0xffeadfff,0xffffe8f5,0xfff2ebfc},
        {0xff006952,0xffccf5e6,0xffdef2ff,0xffe8f4ef},
        {0xff9c4423,0xffffdfc8,0xffffefc6,0xfffbefe7}
    };
    static final int[][] DARK_COLORS = {
        {0xffb1c4ec,0xff37445c,0xff433f56,0xff2a303d,0xff191d25},
        {0xffc7b8e7,0xff483e59,0xff483b4a,0xff312e3b,0xff1e1c25},
        {0xff99d6bd,0xff2e4b44,0xff304549,0xff263634,0xff171f1f},
        {0xffecb89e,0xff554038,0xff503a41,0xff39302e,0xff231d1c},
        {0xfff2f2f2,0xff222222,0xff343434,0xff181818,Color.BLACK}
    };

    static int mix(int from,int to,float amount) {
        return Color.rgb(Math.round(Color.red(from)*(1-amount)+Color.red(to)*amount),
            Math.round(Color.green(from)*(1-amount)+Color.green(to)*amount),
            Math.round(Color.blue(from)*(1-amount)+Color.blue(to)*amount));
    }
    static int[] colors(Context context,boolean dark,int choice,int wallpaperSeed) {
        if (choice<0 || choice>=(dark ? DARK_COLORS : LIGHT_COLORS).length) choice=0;
        if (choice!=0) return (dark ? DARK_COLORS : LIGHT_COLORS)[choice];
        int primary,secondary,third,neutral;
        if (Build.VERSION.SDK_INT>=31) {
            // Use the user's selected system palette, including non-wallpaper color choices.
            primary=context.getColor(dark ? android.R.color.system_accent1_200 : android.R.color.system_accent1_600);
            secondary=context.getColor(dark ? android.R.color.system_accent2_200 : android.R.color.system_accent2_600);
            third=context.getColor(dark ? android.R.color.system_accent3_200 : android.R.color.system_accent3_600);
            neutral=context.getColor(dark ? android.R.color.system_neutral1_900 : android.R.color.system_neutral1_50);
        } else if (wallpaperSeed!=0) {
            float[] hsv=new float[3]; Color.colorToHSV(wallpaperSeed,hsv);
            hsv[1]=Math.min(hsv[1],dark ? 0.32f : 0.76f); hsv[2]=dark ? .91f : .44f;
            primary=Color.HSVToColor(hsv); secondary=primary;
            hsv[0]=(hsv[0]+45)%360; third=Color.HSVToColor(hsv);
            neutral=dark ? 0xff1a1c20 : 0xfff2f3f6;
        } else return (dark ? DARK_COLORS : LIGHT_COLORS)[0];
        if (dark) {
            int canvas=mix(neutral,secondary,.035f);
            return new int[]{primary,mix(canvas,primary,.23f),mix(canvas,third,.21f),
                mix(canvas,secondary,.115f),canvas};
        }
        return new int[]{primary,mix(Color.WHITE,primary,.16f),mix(Color.WHITE,third,.14f),
            mix(neutral,secondary,.035f)};
    }

}
