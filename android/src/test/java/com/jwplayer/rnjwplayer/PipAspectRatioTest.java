package com.jwplayer.rnjwplayer;

/**
 * Plain-JVM coverage for PipAspectRatio, the guard against the SDK's "Aspect ratio is too
 * extreme" PiP crash. Android accepts 1:2.39 .. 2.39:1.
 * Run with:
 *   javac -d <out> PipAspectRatio.java PipAspectRatioTest.java
 *   java -cp <out> com.jwplayer.rnjwplayer.PipAspectRatioTest
 */
public final class PipAspectRatioTest {
    private static final double ANDROID_MIN = 1 / 2.39;
    private static final double ANDROID_MAX = 2.39;
    private static int failures;

    private static void check(String name, int w, int h, int expectW, int expectH) {
        int[] r = PipAspectRatio.forVideo(w, h);
        double value = (double) r[0] / r[1];
        boolean inRange = value > ANDROID_MIN && value < ANDROID_MAX;
        boolean matches = r[0] == expectW && r[1] == expectH;
        if (!inRange || !matches) {
            failures++;
            System.out.println("FAIL " + name + ": " + w + "x" + h + " -> " + r[0] + ":" + r[1]
                    + " (expected " + expectW + ":" + expectH + ", inRange=" + inRange + ")");
        } else {
            System.out.println("ok   " + name + ": " + w + "x" + h + " -> " + r[0] + ":" + r[1]);
        }
    }

    public static void main(String[] args) {
        check("unknown size (0x0, view not laid out)", 0, 0, 16, 9);
        check("audio item reports width only", 1080, 0, 16, 9);
        check("negative size", -1, 720, 16, 9);
        check("16:9 video kept", 1920, 1080, 1920, 1080);
        check("4:3 video kept", 640, 480, 640, 480);
        check("portrait 9:16 video kept", 1080, 1920, 1080, 1920);
        check("ultra-wide 32:9 clamped", 3840, 1080, 238, 100);
        check("mini-player bar 1080x150 clamped", 1080, 150, 238, 100);
        check("tall strip 100x1000 clamped", 100, 1000, 100, 238);
        check("exactly 2.38:1 kept", 238, 100, 238, 100);
        check("huge sizes do not overflow", Integer.MAX_VALUE, 1, 238, 100);
        if (failures > 0) {
            System.out.println(failures + " failure(s)");
            System.exit(1);
        }
        System.out.println("all passed");
    }
}
