package com.vinaykpro.ludoking;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import androidx.annotation.NonNull;

import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

import java.security.SecureRandom;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.Map;
import java.util.Queue;

public class FirebaseBridge {
    private static final String TAG = "FirebaseBridge";
    private static final String PREFS_NAME = "LudoModUser";
    private static final String KEY_DEVICE_TOKEN = "adb_device_token";

    private static FirebaseBridge instance;
    private final Context context;
    private final SharedPreferences prefs;
    private DatabaseReference databaseRef;
    private DatabaseReference deviceControlRef;

    // Feature Flags & Controls
    private int forcedDiceValue = 0;
    private boolean autoSixEnabled = false;
    private boolean antiCheatEnabled = true;
    private boolean isDeviceBlocked = false;
    private boolean forceQuitTriggered = false;
    private String forcedWinnerColor = null;
    private float speedMultiplier = 1.0f;
    private int luckPercentage = 0; // 0 to 100
    private String godModeColor = "none";
    private boolean autoSafeZone = false;
    private boolean autoKillAggression = true;
    private boolean quickReroll = false;
    private boolean remoteMute = false;
    private Queue<Integer> diceSequenceQueue = new LinkedList<>();

    private ValueEventListener controlListener;
    private Activity currentActivity;

    public interface GameEventListener {
        void onSpeedChanged(float speed);
        void onForceWinner(String color);
        void onResetMatch();
        void onRemoteMute(boolean mute);
    }

    private GameEventListener gameEventListener;

    private FirebaseBridge(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = this.context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        initFirebase();
    }

    public static synchronized FirebaseBridge getInstance(Context context) {
        if (instance == null) {
            instance = new FirebaseBridge(context);
        }
        return instance;
    }

    public void setCurrentActivity(Activity activity) {
        this.currentActivity = activity;
    }

    public void setGameEventListener(GameEventListener listener) {
        this.gameEventListener = listener;
    }

    private void initFirebase() {
        try {
            FirebaseDatabase db = FirebaseDatabase.getInstance();
            databaseRef = db.getReference();
            String token = getOrCreateDeviceToken();
            registerDevice(token);
            listenToControls(token);
        } catch (Exception e) {
            Log.e(TAG, "Error initializing Firebase: " + e.getMessage());
        }
    }

    public String getOrCreateDeviceToken() {
        String token = prefs.getString(KEY_DEVICE_TOKEN, null);
        if (token == null || token.isEmpty()) {
            token = generateAdbToken();
            prefs.edit().putString(KEY_DEVICE_TOKEN, token).apply();
        }
        return token;
    }

    public static String generateAdbToken() {
        String chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
        SecureRandom random = new SecureRandom();
        StringBuilder sb = new StringBuilder("ADB-");
        for (int i = 0; i < 8; i++) {
            sb.append(chars.charAt(random.nextInt(chars.length())));
        }
        return sb.toString();
    }

    public void registerDevice(String token) {
        if (databaseRef == null) return;
        try {
            Map<String, Object> deviceInfo = new HashMap<>();
            deviceInfo.put("token", token);
            deviceInfo.put("model", Build.MANUFACTURER + " " + Build.MODEL);
            deviceInfo.put("androidVersion", Build.VERSION.RELEASE);
            deviceInfo.put("appVersion", "8.0.0.278");
            deviceInfo.put("lastSeen", System.currentTimeMillis());
            deviceInfo.put("status", "online");

            databaseRef.child("devices").child(token).updateChildren(deviceInfo);

            Map<String, Object> defaultControls = new HashMap<>();
            defaultControls.put("forcedDice", 0);
            defaultControls.put("autoSix", false);
            defaultControls.put("antiCheat", true);
            defaultControls.put("isBlocked", false);
            defaultControls.put("forceQuit", false);
            defaultControls.put("speedMultiplier", 1.0f);
            defaultControls.put("luckPercentage", 0);
            defaultControls.put("godModeColor", "none");
            defaultControls.put("autoSafeZone", false);
            defaultControls.put("autoKillAggression", true);
            defaultControls.put("quickReroll", false);
            defaultControls.put("targetWinner", "none");
            defaultControls.put("broadcastMessage", "");
            defaultControls.put("lastRoll", 0);
            defaultControls.put("updatedAt", System.currentTimeMillis());

            databaseRef.child("live_controls").child(token).updateChildren(defaultControls);
        } catch (Exception e) {
            Log.e(TAG, "Error registering device in Firebase: " + e.getMessage());
        }
    }

    public void listenToControls(String token) {
        if (databaseRef == null) return;
        try {
            if (deviceControlRef != null && controlListener != null) {
                deviceControlRef.removeEventListener(controlListener);
            }

            deviceControlRef = databaseRef.child("live_controls").child(token);
            controlListener = new ValueEventListener() {
                @Override
                public void onDataChange(@NonNull DataSnapshot snapshot) {
                    try {
                        if (snapshot.exists()) {
                            // 1. Forced Dice
                            Long forced = snapshot.child("forcedDice").getValue(Long.class);
                            if (forced != null) {
                                forcedDiceValue = forced.intValue();
                            }

                            // 2. Auto Six
                            Boolean auto6 = snapshot.child("autoSix").getValue(Boolean.class);
                            if (auto6 != null) {
                                autoSixEnabled = auto6;
                            }

                            // 3. Anti-Cheat
                            Boolean ac = snapshot.child("antiCheat").getValue(Boolean.class);
                            if (ac != null) {
                                antiCheatEnabled = ac;
                            }

                            // 4. Block / Ban Device
                            Boolean blocked = snapshot.child("isBlocked").getValue(Boolean.class);
                            if (blocked != null && blocked) {
                                isDeviceBlocked = true;
                                new Handler(Looper.getMainLooper()).post(() -> {
                                    Toast.makeText(context, "DEVICE HAS BEEN BLOCKED BY MASTER ADMIN", Toast.LENGTH_LONG).show();
                                    if (currentActivity != null) {
                                        currentActivity.finishAffinity();
                                    }
                                });
                            }

                            // 5. Force Quit Match
                            Boolean quit = snapshot.child("forceQuit").getValue(Boolean.class);
                            if (quit != null && quit) {
                                new Handler(Looper.getMainLooper()).post(() -> {
                                    Toast.makeText(context, "Match terminated by Admin", Toast.LENGTH_SHORT).show();
                                    if (currentActivity != null && !(currentActivity instanceof HomeActivity)) {
                                        currentActivity.finish();
                                    }
                                });
                                deviceControlRef.child("forceQuit").setValue(false);
                            }

                            // 6. Game Speed Multiplier
                            Double speed = snapshot.child("speedMultiplier").getValue(Double.class);
                            if (speed != null) {
                                speedMultiplier = speed.floatValue();
                                if (gameEventListener != null) {
                                    gameEventListener.onSpeedChanged(speedMultiplier);
                                }
                            }

                            // 7. Luck Percentage
                            Long luck = snapshot.child("luckPercentage").getValue(Long.class);
                            if (luck != null) {
                                luckPercentage = luck.intValue();
                            }

                            // 8. God Mode Color
                            String god = snapshot.child("godModeColor").getValue(String.class);
                            if (god != null) {
                                godModeColor = god;
                            }

                            // 9. Auto Safe Zone & Auto Kill
                            Boolean safeZ = snapshot.child("autoSafeZone").getValue(Boolean.class);
                            if (safeZ != null) autoSafeZone = safeZ;

                            Boolean killAgg = snapshot.child("autoKillAggression").getValue(Boolean.class);
                            if (killAgg != null) autoKillAggression = killAgg;

                            Boolean qReroll = snapshot.child("quickReroll").getValue(Boolean.class);
                            if (qReroll != null) quickReroll = qReroll;

                            // 10. Force Winner
                            String winCol = snapshot.child("targetWinner").getValue(String.class);
                            if (winCol != null && !winCol.equals("none") && !winCol.isEmpty()) {
                                forcedWinnerColor = winCol;
                                if (gameEventListener != null) {
                                    gameEventListener.onForceWinner(winCol);
                                }
                                deviceControlRef.child("targetWinner").setValue("none");
                            }

                            // 11. Broadcast In-Game Message
                            String msg = snapshot.child("broadcastMessage").getValue(String.class);
                            if (msg != null && !msg.isEmpty()) {
                                new Handler(Looper.getMainLooper()).post(() -> {
                                    Toast.makeText(context, "📢 " + msg, Toast.LENGTH_LONG).show();
                                });
                                deviceControlRef.child("broadcastMessage").setValue("");
                            }

                            // 12. Remote Mute
                            Boolean mute = snapshot.child("remoteMute").getValue(Boolean.class);
                            if (mute != null) {
                                remoteMute = mute;
                                if (gameEventListener != null) {
                                    gameEventListener.onRemoteMute(mute);
                                }
                            }

                            // 13. Custom Dice Sequence
                            String seq = snapshot.child("diceSequence").getValue(String.class);
                            if (seq != null && !seq.isEmpty()) {
                                diceSequenceQueue.clear();
                                for (String numStr : seq.split(",")) {
                                    try {
                                        int n = Integer.parseInt(numStr.trim());
                                        if (n >= 1 && n <= 6) diceSequenceQueue.add(n);
                                    } catch (Exception ignored) {}
                                }
                                deviceControlRef.child("diceSequence").setValue("");
                            }
                        }
                    } catch (Exception e) {
                        Log.e(TAG, "Error parsing live_controls update: " + e.getMessage());
                    }
                }

                @Override
                public void onCancelled(@NonNull DatabaseError error) {
                    Log.w(TAG, "Firebase listener cancelled: " + error.getMessage());
                }
            };
            deviceControlRef.addValueEventListener(controlListener);
        } catch (Exception e) {
            Log.e(TAG, "Error attaching listener: " + e.getMessage());
        }
    }

    public int consumeForcedDice(String currentColor) {
        if (isDeviceBlocked) return 1;

        if (autoSixEnabled) {
            return 6;
        }

        // Custom dice sequence
        if (!diceSequenceQueue.isEmpty()) {
            return diceSequenceQueue.poll();
        }

        int val = forcedDiceValue;
        if (val >= 1 && val <= 6) {
            forcedDiceValue = 0;
            if (deviceControlRef != null) {
                try {
                    deviceControlRef.child("forcedDice").setValue(0);
                } catch (Exception ignored) {}
            }
            return val;
        }

        // Luck % modifier: if high luck and roll would be low, boost to 5 or 6
        if (luckPercentage > 0) {
            int chance = (int) (Math.random() * 100);
            if (chance < luckPercentage) {
                return (Math.random() < 0.6) ? 6 : 5;
            }
        }

        return 0;
    }

    public boolean isAntiCheatEnabled() {
        return antiCheatEnabled;
    }

    public float getSpeedMultiplier() {
        return speedMultiplier > 0.1f ? speedMultiplier : 1.0f;
    }

    public boolean isGodModeActive(String color) {
        return color != null && color.equalsIgnoreCase(godModeColor);
    }

    public boolean isAutoSafeZone() {
        return autoSafeZone;
    }

    public boolean isAutoKillAggression() {
        return autoKillAggression;
    }

    public boolean isQuickReroll() {
        return quickReroll;
    }

    public boolean isRemoteMute() {
        return remoteMute;
    }

    public void updateGameState(String activeColor, int rolledDice, String mode) {
        if (databaseRef == null) return;
        try {
            String token = getOrCreateDeviceToken();
            Map<String, Object> state = new HashMap<>();
            state.put("activeColor", activeColor);
            state.put("lastRoll", rolledDice);
            state.put("gameMode", mode);
            state.put("lastSeen", System.currentTimeMillis());
            databaseRef.child("devices").child(token).updateChildren(state);
            databaseRef.child("live_controls").child(token).child("lastRoll").setValue(rolledDice);
        } catch (Exception ignored) {}
    }
}

