package com.zohxair.autotapper;

import android.app.Activity;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {
    private static final int REQ_CAPTURE = 1;
    private Class<?> mode = TapperService.class;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = (int) (20 * getResources().getDisplayMetrics().density);
        root.setPadding(p, p * 2, p, p);

        // buttons first so they are always on screen
        Button bot = new Button(this);
        bot.setText("Start ZigZag Bot");
        bot.setTextSize(18);
        bot.setOnClickListener(v -> { mode = ZigService.class; begin(); });
        root.addView(bot);

        Button piano = new Button(this);
        piano.setText("Start Piano Bot");
        piano.setTextSize(18);
        piano.setOnClickListener(v -> { mode = PianoService.class; begin(); });
        root.addView(piano);

        Button brick = new Button(this);
        brick.setText("Start Brick Bot");
        brick.setTextSize(18);
        brick.setOnClickListener(v -> { mode = BrickService.class; begin(); });
        root.addView(brick);

        Button chick = new Button(this);
        chick.setText("Start Chicken Up Bot");
        chick.setTextSize(18);
        chick.setOnClickListener(v -> { mode = ChickService.class; begin(); });
        root.addView(chick, 0);                                   // newest games on top

        Button ramp = new Button(this);
        ramp.setText("Start Ramp Roll Bot");
        ramp.setTextSize(18);
        ramp.setOnClickListener(v -> { mode = RampService.class; begin(); });
        root.addView(ramp, 1);

        Button anchors = new Button(this);
        anchors.setText("Start Anchors Bot");
        anchors.setTextSize(18);
        anchors.setOnClickListener(v -> { mode = AnchorService.class; begin(); });
        root.addView(anchors);

        Button drift = new Button(this);
        drift.setText("Start Drift Bot");
        drift.setTextSize(18);
        drift.setOnClickListener(v -> { mode = DriftService.class; begin(); });
        root.addView(drift);

        Button swipeFast = new Button(this);
        swipeFast.setText("Start Swipe Fast Bot");
        swipeFast.setTextSize(18);
        swipeFast.setOnClickListener(v -> { mode = SwipeService.class; begin(); });
        root.addView(swipeFast);

        Button sword = new Button(this);
        sword.setText("Start Sword Balance Bot");
        sword.setTextSize(18);
        sword.setOnClickListener(v -> { mode = SwordService.class; begin(); });
        root.addView(sword);

        Button arrow = new Button(this);
        arrow.setText("Start Arrow Wall Bot");
        arrow.setTextSize(18);
        arrow.setOnClickListener(v -> { mode = ArrowService.class; begin(); });
        root.addView(arrow);

        Button toggle = new Button(this);
        toggle.setText("Start Toggle Bot");
        toggle.setTextSize(18);
        toggle.setOnClickListener(v -> { mode = ToggleService.class; begin(); });
        root.addView(toggle);

        Button tramp = new Button(this);
        tramp.setText("Start Trampbox Bot");
        tramp.setTextSize(18);
        tramp.setOnClickListener(v -> { mode = TrampService.class; begin(); });
        root.addView(tramp);

        Button danger = new Button(this);
        danger.setText("Start Dangerwall Bot");
        danger.setTextSize(18);
        danger.setOnClickListener(v -> { mode = DangerService.class; begin(); });
        root.addView(danger, 0);
        Button parcel = new Button(this);
        parcel.setText("Start Parcel Panic Bot");
        parcel.setTextSize(18);
        parcel.setOnClickListener(v -> { mode = ParcelService.class; begin(); });
        root.addView(parcel, 0);
        Button paint = new Button(this);
        paint.setText("Start Paint Rush Bot");
        paint.setTextSize(18);
        paint.setOnClickListener(v -> { mode = PaintService.class; begin(); });
        root.addView(paint, 0);
        Button sprint = new Button(this);
        sprint.setText("Start Apex Sprint Bot");
        sprint.setTextSize(18);
        sprint.setOnClickListener(v -> { mode = SprintService.class; begin(); });
        root.addView(sprint, 0);
        Button bingo = new Button(this);
        bingo.setText("Start Bingo Bot");
        bingo.setTextSize(18);
        bingo.setOnClickListener(v -> { mode = BingoService.class; begin(); });
        root.addView(bingo, 0);
        Button ninja = new Button(this);
        ninja.setText("Start Ninja Chop Bot");
        ninja.setTextSize(18);
        ninja.setOnClickListener(v -> { mode = NinjaService.class; begin(); });
        root.addView(ninja, 0);
        Button tryBall = new Button(this);
        tryBall.setText("Ballracer shortcut TEST (only in TRY GAME)");
        tryBall.setOnClickListener(v -> { mode = BallTestService.class; begin(); });
        root.addView(tryBall, 0);
        Button ball = new Button(this);
        ball.setText("Start Ballracer Bot");
        ball.setTextSize(24);
        ball.setTextColor(android.graphics.Color.WHITE);
        ball.setBackgroundColor(android.graphics.Color.rgb(30, 140, 70));
        ball.setOnClickListener(v -> { mode = BallService.class; begin(); });
        root.addView(ball, 0);
        // today's game: big and green
        android.view.View space = new android.view.View(this);
        root.addView(space, 0, new LinearLayout.LayoutParams(1, 24));
        Button golf = new Button(this);
        golf.setText("Start Speedgolf 2 Bot");
        golf.setTextSize(24);
        golf.setTextColor(android.graphics.Color.WHITE);
        golf.setBackgroundColor(android.graphics.Color.rgb(30, 140, 70));
        golf.setOnClickListener(v -> { mode = GolfService.class; begin(); });
        root.addView(golf, 0);
        // today's game: on top of all
        android.view.View space2 = new android.view.View(this);
        root.addView(space2, 0, new LinearLayout.LayoutParams(1, 24));
        Button signal = new Button(this);
        signal.setText("Start Signal Drop Bot");
        signal.setTextSize(18);
        signal.setOnClickListener(v -> { mode = SignalService.class; begin(); });
        root.addView(signal, 0);
        Button stay = new Button(this);
        stay.setText("Start Stay In Bot");
        stay.setTextSize(18);
        stay.setOnClickListener(v -> { mode = StayService.class; begin(); });
        root.addView(stay, 0);
        Button post = new Button(this);
        post.setText("Start Postmark Pop Bot");
        post.setTextSize(18);
        post.setOnClickListener(v -> { mode = PostService.class; begin(); });
        root.addView(post, 0);
        Button bouncy = new Button(this);
        bouncy.setText("Start Bouncy Bot");
        bouncy.setTextSize(18);
        bouncy.setOnClickListener(v -> { mode = BouncyService.class; begin(); });
        root.addView(bouncy, 0);
        Button magnet = new Button(this);
        magnet.setText("Start Magnet Bot");
        magnet.setTextSize(24);
        magnet.setTextColor(android.graphics.Color.WHITE);
        magnet.setBackgroundColor(android.graphics.Color.rgb(30, 140, 70));
        magnet.setOnClickListener(v -> { mode = MagnetService.class; begin(); });
        root.addView(magnet, 0);

        Button doble = new Button(this);
        doble.setText("Start Doble Bot");
        doble.setTextSize(18);
        doble.setOnClickListener(v -> { mode = DobleService.class; begin(); });
        root.addView(doble);

        Button car = new Button(this);
        car.setText("Start Lane Racer Bot");
        car.setTextSize(18);
        car.setOnClickListener(v -> { mode = CarService.class; begin(); });
        root.addView(car);

        Button swing = new Button(this);
        swing.setText("Start Tongue Swing Bot");
        swing.setTextSize(18);
        swing.setOnClickListener(v -> { mode = SwingService.class; begin(); });
        root.addView(swing);

        Button slide = new Button(this);
        slide.setText("Start Hill Slide Bot");
        slide.setTextSize(18);
        slide.setOnClickListener(v -> { mode = SlideService.class; begin(); });
        root.addView(slide);

        Button rope = new Button(this);
        rope.setText("Start Rope Jump Bot");
        rope.setTextSize(18);
        rope.setOnClickListener(v -> { mode = RopeService.class; begin(); });
        root.addView(rope);

        Button dice = new Button(this);
        dice.setText("Start Dice Roll Bot");
        dice.setTextSize(18);
        dice.setOnClickListener(v -> { mode = DiceService.class; begin(); });
        root.addView(dice);

        Button reflex = new Button(this);
        reflex.setText("Start Color Reflex Bot");
        reflex.setTextSize(18);
        reflex.setOnClickListener(v -> { mode = ReflexService.class; begin(); });
        root.addView(reflex);

        Button orbit = new Button(this);
        orbit.setText("Start Orbit Bot");
        orbit.setTextSize(18);
        orbit.setOnClickListener(v -> { mode = OrbitService.class; begin(); });
        root.addView(orbit);

        Button tower = new Button(this);
        tower.setText("Start Tower Stack Bot");
        tower.setTextSize(18);
        tower.setOnClickListener(v -> { mode = TowerService.class; begin(); });
        root.addView(tower);

        Button phone = new Button(this);
        phone.setText("Start Telephone Bot");
        phone.setTextSize(18);
        phone.setOnClickListener(v -> { mode = PhoneService.class; begin(); });
        root.addView(phone);

        Button center = new Button(this);
        center.setText("Start Center Hit Bot");
        center.setTextSize(18);
        center.setOnClickListener(v -> { mode = CenterService.class; begin(); });
        root.addView(center);

        Button start = new Button(this);
        start.setText("Start Auto Tapper");
        start.setTextSize(18);
        start.setOnClickListener(v -> { mode = TapperService.class; begin(); });
        root.addView(start);
        TextView title = new TextView(this);                       // so it's clear which version is installed
        title.setText("Auto Tapper v" + BuildConfig.VERSION_NAME);
        title.setTextSize(16);
        root.addView(title, 0);


        TextView t = new TextView(this);
        t.setTextSize(15);
        t.setText("\nFirst time: tap a Start button and allow each permission it asks for "
                + "(display over other apps, accessibility, screen capture). For screen capture choose Entire screen.\n\n"
                + "ZigZag Bot\n"
                + "Open ZigZag, tap START on the small panel, then start the round. "
                + "If the ball falls off the outside of a corner, tap EARLIER. "
                + "If it falls off the side just after turning, tap LATER. "
                + "Keep the panel near the top of the screen.\n\n"
                + "Piano Bot\n"
                + "Tap START on the panel first, then start Piano. It only taps on the game screen while tiles "
                + "are scrolling, taps each white tile once, and stops by itself at game over.\n\n"
                + "Color Reflex Bot\n"
                + "Run SPEED TEST once (about 1 minute, don't touch the screen). Then open Color Reflex, tap START "
                + "on the panel and start the round. It taps the instant the background colour changes.\n\n"
                + "Brick Bot\n"
                + "Open Brick, tap START on the panel (top-left). Each turn it waits for the board to stop, reads "
                + "every block's number, simulates the shot at ~170 angles and picks the one that breaks the most "
                + "(always clearing the row about to cross the danger line), then drags to aim, checks the game's "
                + "dotted aim line and nudges until it's spot on, and lets go. Don't touch the screen while it plays. "
                + "Saves Download/brick_debug_….zip when a game ends.\n\n"
                + "Chicken Up Bot\n"
                + "Open Chicken Up, tap START on the panel, then keep your hands off the screen. It starts the round itself, finds the "
                + "chicken and both walls in every frame, and searches the next 1.3 seconds of left and right taps for the safest way up. "
                + "Use the practice round first. When a run ends the panel says why and saves Download/chicken_debug_….zip.\n\n"
                + "Ramp Roll Bot\n"
                + "Open Ramp Roll, tap START on the panel, then start the round and keep your hands off the screen. It touches "
                + "\"Steer the car over the ramps\" by itself, tests how strongly the car follows a drag in the first second, and "
                + "then redraws the road as a map every frame and drags the car along the safest path. It takes a ramp only when "
                + "there is no road left to drive on. Use the practice round first. When a run ends the panel says why and saves "
                + "Download/ramp_debug_….zip.\n\n"
                + "Anchors Bot\n"
                + "Open Anchors, tap START on the panel, then start the game. It holds as soon as the ball rolls into a red "
                + "zone with the anchor still ahead, and lets go the moment the swing points the ball straight down the next "
                + "stretch (a little early, to cover your phone's delay). It checks the direction the ball actually leaves "
                + "in after every corner and fixes that delay by itself. Saves Download/anchors_debug_….zip when a run ends.\n\n"
                + "Drift Bot\n"
                + "Open Drift, tap START on the panel, then Start in the game (it taps \"Tap to drift\" by itself). "
                + "Every frame it measures how much road is left ahead of the car. It holds to drift right when the "
                + "road is about to run out and the right turn is open, and lets go when the drift stretch runs out. "
                + "After every turn it checks where the car ended up across the road and shifts its timing, so it "
                + "tunes itself to your phone over the first few corners. Saves Download/drift_debug_….zip when a run ends.\n\n"
                + "Swipe Fast Bot\n"
                + "Open Swipe Fast, tap START on the panel, then START in the game. It reads all 4 arrows every frame "
                + "and swipes every box the right way, one quick swipe after another (lowest time bar first). Each box "
                + "waits until its bar refills or its arrow changes before it's swiped again, so it never swipes an old "
                + "arrow twice.\n\n"
                + "Sword Balance Bot\n"
                + "Open Sword Balance, tap START on the panel, then don't touch the screen. When the sword stands "
                + "still it puts a finger on the tip and balances it like a broom on a hand: it measures the sword's "
                + "lean every frame, predicts it ahead over the touch delay and slides the tip under it. It works out "
                + "the wind's push as it hits and leans into it, reads the 'Wind in 3' arrows, and keeps the tip away "
                + "from the screen edges. It learns your phone's touch delay as it plays. Saves Download/sword_debug_….zip "
                + "when a game ends.\n\n"
                + "Arrow Wall Bot\n"
                + "Open Arrow Wall, tap START on the panel, then start. It keeps track of every arrow in the wall and "
                + "shoots only into a free spot, packed next to the others so the wall fits as many as possible. The "
                + "shot is timed to the millisecond and it corrects itself from where each arrow lands.\n\n"
                + "Magnet Bot (red magnet, nuts, blue magnets)\n"
                + "Press START on the panel, then open the game (TRY GAME first, it's free) and tap Start. The bot takes the red magnet by itself, so keep "
                + "your fingers off. It fetches nut after nut, keeps the tail away from the blue magnets, and plays it safe when the tail is long and the "
                + "time is nearly up. Saves Download/magnet_debug_….zip.\n\n"
                + "Bouncy Bot\n"
                + "Press START on the panel, then open Bouncy (TRY GAME first, it's free) and tap Start. The bot makes the first touch by itself, then keep "
                + "your fingers off. It follows the ball, works out where it comes down and draws a line there half a second before, with the red middle "
                + "right under the ball. If a line doesn't show up, it draws it again. Saves Download/bouncy_debug_….zip.\n\n"
                + "Postmark Pop Bot\n"
                + "Press START on the panel, then open Postmark Pop (TRY GAME first, it's free) and tap Start. The bot makes the first tap by itself. "
                + "It only stamps what really has the ring of a seal around it, right in the middle (PERFECT, 2 points), and lets bombs pass. After "
                + "every stamp it looks where the print is and corrects its timing. Saves Download/postmark_debug_….zip.\n\n"
                + "Toggle Bot\n"
                + "Open Toggle, tap START on the panel, then start the game. Each time a switch appears it swipes the "
                + "knob straight to the other end (one fast swipe, then on to the next one).\n\n"
                + "Trampbox Bot\n"
                + "Open Trampbox, tap START on the panel (top-left), then start the game. It puts a finger down and "
                + "slides it to steer: it works out where the next platform will be when the ball comes down and moves "
                + "the ball there. In the first half second it wiggles the ball a little to learn how it follows the "
                + "finger. Don't touch the screen. Saves Download/trampbox_debug_….zip when a game ends.\n\n"
                + "Stay In Bot\n"
                + "Press START on the panel, then open Stay In (TRY GAME first, it's free) and tap Start. The bot puts the finger on the circle by "
                + "itself and follows it, so don't touch the screen after that. It learns the path of the circle while it plays and moves the finger "
                + "to where the circle is about to be. To end a round yourself press STOP. Saves Download/stay_debug_….zip.\n\n"
                + "Signal Drop Bot (it was called Gap Drop Bot before)\n"
                + "Press START on the panel first, then open TRY GAME (practice, free). The bot makes the first tap by itself; don't touch the screen after that. "
                + "It knows the rules exactly (the game looks at each pair of ledges only at the moment they cross the middle of the ball), plans the zigzag "
                + "through all gaps in sight, keeps to the middle and takes the gold dots on the way (one point each). In the first seconds it measures how long "
                + "your phone needs for a tap. The panel shows gates + dots. It stops by itself when the round is over; press START again for the next one. "
                + "Saves Download/signal_debug_….zip.\n\n"
                + "Speedgolf 2 Bot\n"
                + "Open Speedgolf 2, TRY GAME (practice) first: it's free, and what the bot learns about your phone there it keeps. "
                + "Press START on the panel when the game says 'Pull away from the ball and release.'. Then don't touch the screen. It knows "
                + "the course by heart, measures the start picture, finds the ball, plans the next half second again and again and hits about "
                + "20 times a second. The game never lets the ball roll faster than a fixed top speed, so it keeps it there and cuts the corners. "
                + "If the ball falls, it goes on from where the game puts it back. It stops by itself in the hole. Saves Download/golf_debug_….zip.\n\n"
                + "Ballracer shortcut TEST\n"
                + "Only for TRY GAME, never for a real race: the bot falls off on purpose. It first rolls back over the line and forward again, then it "
                + "jumps from one part of the road to another, up to eight times, and writes down what the game does. Takes about 50 seconds. "
                + "Send the newest Download/balltest_debug_….zip afterwards.\n\n"
                + "Ballracer Bot\n"
                + "Open Ballracer, TRY FIRST (practice) first: it's free, and what the bot learns about your phone there it keeps. "
                + "Press START on the panel when the game says '2 laps. Fastest lap counts.'. The bot puts a finger on the joystick itself, "
                + "then don't touch the screen any more. It reads the ball's place off the little map, knows the track by heart and bounces "
                + "off the rails in the three tight bends instead of braking. If a rail does not hold, it goes on with gentle bounces and "
                + "remembers that. It stops by itself at the finish. Saves Download/ball_debug_….zip.\n\n"
                + "Ninja Chop Bot\n"
                + "Open Ninja Chop (TRY FIRST first, it's free) and press START on the panel at 'Tap left or right to chop!'. It taps by "
                + "itself, also the first time, so don't touch the screen. It taps once and waits until that chop shows before it taps again, "
                + "so nothing goes wrong when the game hangs for a moment. It starts calmly and gets quicker when the time bar needs it. "
                + "If the game misses a tap, it makes it again at once. It plays on until the game ends; to end the round yourself press STOP "
                + "and let the time run out. Saves Download/ninja_debug_….zip.\n\n"
                + "Bingo Bot\n"
                + "Open Bingo (TRY FIRST first) and press START on the panel at 'Tap your tile when its number appears!'. It starts the round "
                + "itself, reads the numbers on the balls and on the tiles (any number of tiles) and taps a tile as soon as its ball is in "
                + "the row. Don't touch the screen. It goes on until the lives are gone or you press STOP. Saves Download/bingo_debug_….zip.\n\n"
                + "Apex Sprint Bot\n"
                + "Open Apex Sprint, TRY FIRST (practice) first: it's free, and what the bot learns about your phone there it keeps. "
                + "Press START on the panel when the game says 'Hold < or > to steer'. The bot touches the screen itself to start, "
                + "then don't touch it any more. It reads the car's place off the little map, knows the track and how the car behaves, "
                + "plans two seconds ahead and steers with the two arrow buttons. The faster of the two laps counts. It stops by itself "
                + "at the finish. Saves Download/sprint_debug_….zip.\n\n"
                + "Paint Rush Bot\n"
                + "Open Paint Rush and press START on the panel once both colours are on the screen (Practice mode first: "
                + "it's free, and what the bot learns about your phone there it keeps for the real round). It reads the right "
                + "colour, puts both sliders on the right place with a few very short taps, and reads the next colour off the match "
                + "bar before the sliders wake up again. Don't touch the screen. It stops by itself when the time is up. "
                + "Saves Download/paint_debug_….zip.\n\n"
                + "Parcel Panic Bot\n"
                + "Open Parcel Panic. While the pill at the top says 'Counts from 5 Pts', rounds under 5 points are free: press "
                + "TEST first. It sorts exactly 4 parcels per round, measures the delay and how quick swipes can be, ends each "
                + "round itself and tells you if all is well (about 40 seconds). Then press PLAY and don't touch the screen. "
                + "It knows every parcel's place on the belt, confirms every swipe by the white bracket and repeats lost ones. "
                + "Saves Download/parcel_debug_….zip.\n\n"
                + "Dangerwall Bot\n"
                + "Open Dangerwall, tap START on the panel, then start the round with one touch. From then on don't "
                + "touch the screen. It sees the box and every spike, searches the best taps past the next two walls "
                + "and hops low, under the spikes. It learns delay, gravity and jump height while playing. "
                + "It never presses Play itself, so it can't use up a try. Saves Download/dangerwall_debug_….zip.\n\n"
                + "Doble Bot\n"
                + "Open Doble, tap START on the panel (top-left), then press Start in the game. It watches both ships "
                + "and every block and gem, and taps a side to move a ship as soon as a block is coming and the other "
                + "lane is clear. It reads the CONTROLS WILL SWAP countdown and the gold middle line, so it keeps "
                + "steering the right ship after a swap. Don't touch the screen. Saves Download/doble_debug_….zip "
                + "when a game ends.\n\n"
                + "Lane Racer Bot\n"
                + "Open the lanes game, tap START on the panel (top-left), then tap the game once to start driving. "
                + "It finds the lanes from the yellow dashes, sees every car coming and taps left/right to move to "
                + "the clearest lane. Saves Download/car_debug_….zip when a game ends.\n\n"
                + "Tongue Swing Bot\n"
                + "Open Tongue Swing, tap START on the panel (top-left). It starts the game for you, then holds and "
                + "lets go by itself, planning a second ahead to stay clear of every barrier. A debug zip is saved in "
                + "Downloads when a game ends.\n\n"
                + "Hill Slide Bot\n"
                + "Open the hills game (\"Get as far as possible\"), tap START on the panel (top-right). It holds on "
                + "downhills and lets go on uphills so the ball keeps speeding up. A debug zip is saved when it ends.\n\n"
                + "Rope Jump Bot\n"
                + "Open Rope Jump, tap START on the panel (bottom-left). It taps the start screen for you, then "
                + "watches the rope: it turns bright when it comes over the top towards you, and from how long "
                + "the last half-turn took it knows when the rope will sweep under the cube, so it jumps to be at "
                + "the top right then. If it jumps a bit too early or late every time, use EARLIER / LATER "
                + "(15 ms steps, long-press the number to reset). Saves Download/rope_debug_….zip when a game "
                + "ends or you tap STOP.\n\n"
                + "Dice Roll Bot\n"
                + "Open Dice Roll, tap START on the panel (top-left), then start the game. The moment the dice "
                + "land it counts the pips and types the total. If an answer doesn't turn green it deletes it "
                + "and types it again. The first round teaches it where the dice stop (saved), after that it "
                + "answers on the very first frame. The panel shows what it sees (fps, keypad, dice). Long-press "
                + "START to forget what it learned. When a game ends, or you tap STOP, it saves "
                + "Download/dice_debug_….zip (send it if something goes wrong).\n\n"
                + "Orbit Bot\n"
                + "Open Orbita, tap START on the panel, then start the round. It finds the two rings on your screen by itself, "
                + "reads every red arc, and switches rings as soon as the other one is safely clear, so a short freeze of the "
                + "game doesn't kill the run. It learns your phone's tap delay. When a run ends the panel says why, and "
                + "Download/orbit_debug_….zip has the details.\n\n"
                + "Tower Stack Bot\n"
                + "Open Tower Stack, tap START on the panel, then start the round. The panel stays at the "
                + "bottom-left, out of the blocks' way. It drops each block as it slides down over the tower, "
                + "lined up with the tower's middle, and learns your phone's tap delay from where blocks land "
                + "(saved). EARLIER/LATER nudge it by 3 ms. When a round ends it saves Download/tower_debug_….zip "
                + "(send it if something goes wrong).\n\n"
                + "Telephone Bot\n"
                + "Open Telephone, tap START on the panel, then start the round. It reads the orange digits "
                + "and presses them on the keypad in order.\n\n"
                + "Center Hit Bot\n"
                + "Open Center Hit, tap START on the panel (it stays at the very bottom: don't cover the bar), "
                + "then play. It times each tap for the exact centre. After every tap it reads where the hit "
                + "landed and corrects its timing by itself (the first tap of a game gets its own correction), "
                + "so play a practice round or two first. What it learns is saved. Long-press the ms number to "
                + "reset it. Saves Download/center_debug_….zip when a game ends or you tap STOP.\n\n"
                + "Auto Tapper\n"
                + "Tap + to add tap spots and drag them where you want. SET saves the colour under every spot. "
                + "ARM: whenever a spot's colour changes, that spot is tapped once. STOP pauses, X closes.\n");
        root.addView(t);

        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(root);
        setContentView(scroll);
    }

    private void begin() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Allow 'Display over other apps', then come back and tap Start again", Toast.LENGTH_LONG).show();
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
            return;
        }
        if (TapAccessibility.instance == null) {
            Toast.makeText(this, "Turn on Auto Tapper under Installed apps, then come back and tap Start again", Toast.LENGTH_LONG).show();
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            return;
        }
        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE);
    }

    @Override
    protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (req != REQ_CAPTURE) return;
        if (result != RESULT_OK || data == null) {
            Toast.makeText(this, "Screen capture is needed to see colours", Toast.LENGTH_LONG).show();
            return;
        }
        Intent i = new Intent(this, mode);
        i.putExtra("code", result);
        i.putExtra("data", data);
        startForegroundService(i);
        finish();
    }
}
