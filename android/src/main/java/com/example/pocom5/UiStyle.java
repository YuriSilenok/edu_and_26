package com.example.pocom5;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Shared light design for the application and the service-owned overlay. */
final class UiStyle {
    static final int BACKGROUND = Color.rgb(242, 247, 255);
    static final int SURFACE = Color.WHITE;
    static final int BLUE = Color.rgb(24, 91, 205);
    static final int PALE_BLUE = Color.rgb(229, 239, 255);
    static final int BORDER = Color.rgb(207, 222, 244);
    static final int TEXT = Color.rgb(22, 43, 73);
    static final int SECONDARY = Color.rgb(78, 100, 129);
    static final int SUCCESS = Color.rgb(21, 117, 85);
    static final int ERROR = Color.rgb(182, 37, 62);
    static final int WARNING = Color.rgb(145, 87, 9);

    static int dp(Context context, float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    static GradientDrawable surface(Context context, int color, int stroke, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(context, radius));
        if (stroke != 0) shape.setStroke(dp(context, 1), stroke);
        return shape;
    }

    static void card(View view) {
        Context context = view.getContext();
        view.setBackground(surface(context, SURFACE, BORDER, 20));
        int padding = dp(context, 18);
        view.setPadding(padding, padding, padding, padding);
    }

    static void button(Button button, boolean secondary) {
        Context context = button.getContext();
        StateListDrawable backgrounds = new StateListDrawable();
        backgrounds.addState(new int[]{-android.R.attr.state_enabled}, surface(context, PALE_BLUE, 0, 16));
        backgrounds.addState(new int[]{}, surface(context, secondary ? SURFACE : BLUE, secondary ? BORDER : 0, 16));
        button.setBackgroundTintList(null);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(secondary ? 0x18185BCD : 0x33FFFFFF),
                backgrounds, surface(context, Color.WHITE, 0, 16)));
        button.setTextColor(new ColorStateList(new int[][]{{-android.R.attr.state_enabled}, {}},
                new int[]{SECONDARY, secondary ? BLUE : Color.WHITE}));
        button.setAllCaps(false);
        button.setTextSize(17);
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        button.setMinHeight(dp(context, 56));
        button.setMinimumHeight(dp(context, 56));
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setPadding(dp(context, 18), dp(context, 14), dp(context, 18), dp(context, 14));
        button.setStateListAnimator(null);
        button.setElevation(0);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.setMargins(0, dp(context, 4), 0, dp(context, 4));
        button.setLayoutParams(params);
    }

    static void input(EditText input) {
        Context context = input.getContext();
        StateListDrawable backgrounds = new StateListDrawable();
        backgrounds.addState(new int[]{android.R.attr.state_focused}, surface(context, SURFACE, BLUE, 16));
        backgrounds.addState(new int[]{}, surface(context, SURFACE, BORDER, 16));
        input.setBackgroundTintList(null);
        input.setBackground(backgrounds);
        input.setTextColor(TEXT);
        input.setHintTextColor(SECONDARY);
        input.setTextSize(17);
        input.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        input.setMinHeight(dp(context, 56));
        input.setPadding(dp(context, 16), dp(context, 14), dp(context, 16), dp(context, 14));
    }

    static void text(TextView text, boolean bold) {
        text.setTypeface(Typeface.create(bold ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        text.setLineSpacing(dp(text.getContext(), 2), 1.08f);
        text.setPadding(0, dp(text.getContext(), 6), 0, dp(text.getContext(), 6));
    }
}
