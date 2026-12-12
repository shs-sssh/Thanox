package com.elvishew.xlog;

import android.util.Log;

/**
 * Small Android Log facade for the public Thanox helpers that used XLog.
 * It keeps the upstream helper call signatures without bringing in Thanox's
 * full logging module.
 */
public final class XLog {
    private static final String TAG = "Thanox";

    private XLog() {}

    private static String format(String message, Object... args) {
        if (args == null || args.length == 0) return message;
        try { return String.format(message, args); }
        catch (Throwable ignored) { return message + " " + java.util.Arrays.toString(args); }
    }

    public static void v(String message, Object... args) { Log.v(TAG, format(message, args)); }
    public static void d(String message, Object... args) { Log.d(TAG, format(message, args)); }
    public static void i(String message, Object... args) { Log.i(TAG, format(message, args)); }
    public static void w(String message, Object... args) { Log.w(TAG, format(message, args)); }
    public static void e(String message, Object... args) { Log.e(TAG, format(message, args)); }
    public static void e(String message, Throwable error) { Log.e(TAG, message, error); }
    public static void e(Throwable error, String message) { Log.e(TAG, message, error); }
    public static void d(Throwable error, String message) { Log.d(TAG, message, error); }
    public static void w(Throwable error, String message) { Log.w(TAG, message, error); }
}
