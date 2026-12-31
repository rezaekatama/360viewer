package com.hzbhd.midware.jni;

/**
 * Binding to libBodaGpio.so, which is part of the head unit firmware. The class name is fixed by the
 * JNI symbols in that library. Loading fails with UnsatisfiedLinkError on any other device.
 */
public final class BodaGpio {
    public static final int TURN_LEFT = 3;
    public static final int TURN_RIGHT = 4;

    /** 0 while the input is active. */
    public static native int getInput(int index);

    /** 0 while reverse gear is engaged. */
    public static native int getReverse();

    static {
        System.loadLibrary("BodaGpio");
    }

    private BodaGpio() {}
}
