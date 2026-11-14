package com.example.pocom5;

import android.content.Context;
import android.content.SharedPreferences;

/** One local learner profile. Changing the range never deletes question progress. */
final class ChildProfile {
    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("child_profile",0); }
    static boolean configured(Context c) { return prefs(c).contains("age"); }
    static int age(Context c) { return prefs(c).getInt("age",8); }
    static int range(Context c) { return prefs(c).getInt("range",100); }
    static void save(Context c,int age,int range) {
        if (age<3 || age>17 || (range!=10 && range!=20 && range!=100)) throw new IllegalArgumentException();
        prefs(c).edit().putInt("age",age).putInt("range",range).apply();
    }
    static int recommendedRange(int age) { return age<=8 ? 10 : age<=10 ? 20 : 100; }
}
