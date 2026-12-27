package com.zohxair.autotapper;

/** Tries out shortcuts in a Ballracer practice race, see {@link BallTest}. */
public class BallTestService extends BallService {
    @Override String tag() { return "balltest"; }
    @Override String title() { return "Ballracer shortcut test"; }
    @Override int id() { return 37; }
    @Override String hint() { return "ONLY IN TRY GAME: open Ballracer, TRY GAME, and press START at \"2 laps. Fastest lap counts.\". It falls off on purpose. Don't touch the screen for about 50 seconds."; }
    @Override void begin(double now) { super.begin(now); synchronized (brain) { brain.testing = true; } }
    @Override double recordEvery() { return 0.1; }
    @Override String result() { String s; synchronized (brain) { s = brain.test == null ? "no jump tried" : brain.test.n + " jumps, " + brain.test.landed + " reached the other road"; } return "Test over: " + s + ". Please send me the newest balltest_debug zip"; }
}
