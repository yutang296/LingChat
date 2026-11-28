package com.noiq.lingchat;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.IBinder;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageView;

import java.io.File;

/**
 * 自用悬浮桌宠：前台服务 + TYPE_APPLICATION_OVERLAY 窗口。
 * 只做三件事：显示一张角色立绘、可拖动、点一下回到主界面。
 * 表情/语音/气泡后续再接。
 */
public class OverlayPetService extends Service {

    private static final String CHANNEL_ID = "overlay_pet";
    private static final int NOTIFY_ID = 1;

    private WindowManager wm;
    private ImageView petView;
    private WindowManager.LayoutParams lp;

    private float downRawX, downRawY;
    private int startX, startY;
    private boolean moved;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    /** 由 MainActivity 调用：没有悬浮窗权限就去申请，有权限就启动服务。 */
    public static void start(android.app.Activity activity) {
        if (!Settings.canDrawOverlays(activity)) {
            Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    android.net.Uri.parse("package:" + activity.getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                activity.startActivity(i);
            } catch (Exception ignored) {
            }
        } else {
            try {
                activity.startService(new Intent(activity, OverlayPetService.class));
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        startForegroundCompat();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!Settings.canDrawOverlays(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (petView == null) {
            showPet();
        }
        return START_STICKY;
    }

    private void startForegroundCompat() {
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_ID, "Pet", NotificationManager.IMPORTANCE_LOW);
                nm.createNotificationChannel(ch);
            }
            b = new Notification.Builder(this, CHANNEL_ID);
        } else {
            b = new Notification.Builder(this);
        }
        Notification n = b.setContentTitle("LingChat pet")
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFY_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFY_ID, n);
        }
    }

    private void showPet() {
        int size = (int) (120 * getResources().getDisplayMetrics().density);
        Bitmap bmp = loadAvatar();

        ImageView iv = new ImageView(this);
        if (bmp != null) {
            iv.setImageBitmap(bmp);
        } else {
            iv.setImageResource(android.R.drawable.ic_menu_myplaces);
        }

        wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        if (wm == null) {
            stopSelf();
            return;
        }

        lp = new WindowManager.LayoutParams(
                size, size,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = 24;
        lp.y = getResources().getDisplayMetrics().heightPixels / 2;

        iv.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downRawX = e.getRawX();
                        downRawY = e.getRawY();
                        startX = lp.x;
                        startY = lp.y;
                        moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        float dx = e.getRawX() - downRawX;
                        float dy = e.getRawY() - downRawY;
                        if (Math.abs(dx) > 12 || Math.abs(dy) > 12) {
                            moved = true;
                        }
                        lp.x = startX + (int) dx;
                        lp.y = startY + (int) dy;
                        try {
                            wm.updateViewLayout(v, lp);
                        } catch (Exception ignored) {
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                        if (!moved) {
                            openApp();
                        }
                        return true;
                    default:
                        return false;
                }
            }
        });

        try {
            wm.addView(iv, lp);
            petView = iv;
        } catch (Exception e) {
            stopSelf();
        }
    }

    /** 从应用数据目录里找第一张角色立绘（filesDir/game_data/characters/<角色>/avatar/*.webp）。 */
    private Bitmap loadAvatar() {
        File charsDir = new File(getFilesDir(), "game_data/characters");
        File[] roles = charsDir.listFiles();
        if (roles == null) {
            return null;
        }
        for (File role : roles) {
            if (role == null || !role.isDirectory()) {
                continue;
            }
            File[] files = new File(role, "avatar").listFiles();
            if (files == null) {
                continue;
            }
            for (File f : files) {
                if (f == null || !f.isFile()) {
                    continue;
                }
                String name = f.getName().toLowerCase();
                if (!name.endsWith(".webp") && !name.endsWith(".png")) {
                    continue;
                }
                Bitmap b = BitmapFactory.decodeFile(f.getAbsolutePath());
                if (b != null) {
                    return b;
                }
            }
        }
        return null;
    }

    private void openApp() {
        Intent i = new Intent(this, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        try {
            startActivity(i);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onDestroy() {
        if (petView != null && wm != null) {
            try {
                wm.removeView(petView);
            } catch (Exception ignored) {
            }
            petView = null;
        }
        super.onDestroy();
    }
}
