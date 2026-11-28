package com.noiq.lingchat;

import android.app.AlertDialog;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 自用悬浮桌宠：
 *  - 立绘从「应用专属外部存储」读取（Rust 侧 data_dir 就是这个目录）
 *  - 长按出菜单：尺寸 / 隐藏 / 打开 App / 关闭
 *  - 拖动移动，位置持久化
 *  - 预留：读 overlay_state.json 里的 text/emotion（下轮接前端口）
 */
public class OverlayPetService extends Service {

    private static final String CHANNEL_ID = "overlay_pet";
    private static final int NOTIFY_ID = 1;
    private static final String PREFS = "overlay_pet_prefs";

    private WindowManager wm;
    private LinearLayout root;
    private ImageView petView;
    private TextView bubble;
    private WindowManager.LayoutParams lp;

    private SharedPreferences prefs;
    private Handler handler;
    private Runnable poller;

    private float downRawX, downRawY;
    private int startX, startY;
    private boolean moved;

    private String lastEmotion = "";
    private String lastText = "";
    private double lastStateScale = -1;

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
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        handler = new Handler(Looper.getMainLooper());
        startForegroundCompat();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!Settings.canDrawOverlays(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (root == null) {
            showPet();
        }
        startPolling();
        return START_STICKY;
    }

    // ─── 通知 ────────────────────────────────────────────────

    private void startForegroundCompat() {
        Intent open = new Intent(this, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int piFlags = Build.VERSION.SDK_INT >= 23
                ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                : PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, piFlags);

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
        Notification n = b.setContentTitle("桌宠运行中")
                .setContentText("点按回到 LingChat")
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFY_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFY_ID, n);
        }
    }

    // ─── 悬浮窗 ──────────────────────────────────────────────

    private void showPet() {
        wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        if (wm == null) {
            stopSelf();
            return;
        }

        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);

        bubble = new TextView(this);
        bubble.setTextColor(0xFF222222);
        bubble.setTextSize(13f);
        bubble.setPadding(dp(8), dp(5), dp(8), dp(5));
        bubble.setBackgroundColor(0xF2FFFFFF);
        bubble.setVisibility(View.GONE);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.bottomMargin = dp(4);
        root.addView(bubble, blp);

        petView = new ImageView(this);
        root.addView(petView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        applyScale();

        lp = new WindowManager.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = prefs.getInt("x", 24);
        lp.y = prefs.getInt("y", getResources().getDisplayMetrics().heightPixels / 2);

        root.setOnTouchListener(new View.OnTouchListener() {
            private long downTime;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downRawX = e.getRawX();
                        downRawY = e.getRawY();
                        startX = lp.x;
                        startY = lp.y;
                        moved = false;
                        downTime = System.currentTimeMillis();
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
                        if (moved) {
                            prefs.edit().putInt("x", lp.x).putInt("y", lp.y).apply();
                        } else if (System.currentTimeMillis() - downTime > 600) {
                            showMenu();
                        } else {
                            openApp();
                        }
                        return true;
                    default:
                        return false;
                }
            }
        });

        try {
            wm.addView(root, lp);
        } catch (Exception e) {
            stopSelf();
        }
    }

    /** 按比例显示立绘：宽度固定，高度按图片实际比例。 */
    private void applyScale() {
        float scale = prefs.contains("scale") ? prefs.getFloat("scale", 1f) : defaultScaleFromCharacter();
        if (scale < 0.4f) scale = 0.4f;
        if (scale > 2.5f) scale = 2.5f;
        int w = (int) (120 * scale * getResources().getDisplayMetrics().density);

        Bitmap bmp = loadAvatar(prefs.getString("emotion", ""));
        if (bmp != null) {
            int h = (int) ((float) bmp.getHeight() / bmp.getWidth() * w);
            petView.setImageBitmap(bmp);
            ViewGroup.LayoutParams p = petView.getLayoutParams();
            p.width = w;
            p.height = h;
            petView.setLayoutParams(p);
        } else {
            petView.setImageResource(android.R.drawable.ic_menu_myplaces);
            ViewGroup.LayoutParams p = petView.getLayoutParams();
            p.width = w;
            p.height = w;
            petView.setLayoutParams(p);
        }
    }


    /** 复用角色设置里的「桌宠缩放」(settings.yml 的 scale_p) 作为首次显示的默认值。 */
    private float defaultScaleFromCharacter() {
        File charsDir = new File(getExternalFilesDir(null), "game_data/characters");
        File[] roles = charsDir.listFiles();
        if (roles == null) {
            return 1f;
        }
        for (File role : roles) {
            if (role == null || !role.isDirectory()) {
                continue;
            }
            File yml = new File(role, "settings.yml");
            if (!yml.exists()) {
                continue;
            }
            try {
                String text = readText(yml);
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("(?m)^scale_p:\\s*([0-9.]+)").matcher(text);
                if (m.find()) {
                    return Float.parseFloat(m.group(1));
                }
            } catch (Exception ignored) {
            }
        }
        return 1f;
    }

    private String readText(File f) throws Exception {
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    /** 长按菜单：桌宠自己的设置。 */
    private void showMenu() {
        final String[] items = {"小", "中", "大", "隐藏", "打开 App", "关闭桌宠"};
        AlertDialog d = new AlertDialog.Builder(this)
                .setTitle("桌宠")
                .setItems(items, (dialog, which) -> {
                    switch (which) {
                        case 0:
                            prefs.edit().putFloat("scale", 0.8f).apply();
                            applyScale();
                            break;
                        case 1:
                            prefs.edit().putFloat("scale", 1.0f).apply();
                            applyScale();
                            break;
                        case 2:
                            prefs.edit().putFloat("scale", 1.4f).apply();
                            applyScale();
                            break;
                        case 3:
                            hidePet();
                            break;
                        case 4:
                            openApp();
                            break;
                        case 5:
                            stopSelf();
                            break;
                    }
                })
                .create();
        if (d.getWindow() != null) {
            d.getWindow().setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY);
        }
        try {
            d.show();
        } catch (Exception ignored) {
        }
    }

    /** 只把窗口摘掉，服务继续跑（下次 enabled=true 时能立刻回来）。 */
    private void hideView() {
        if (root != null && wm != null) {
            try {
                wm.removeView(root);
            } catch (Exception ignored) {
            }
            root = null;
        }
    }

    private void hidePet() {
        if (root != null && wm != null) {
            try {
                wm.removeView(root);
            } catch (Exception ignored) {
            }
            root = null;
        }
        stopSelf();
    }

    // ─── 状态轮询（为下一轮「表情 / 气泡」预留） ──────────────

    private void startPolling() {
        if (poller != null) {
            return;
        }
        poller = new Runnable() {
            @Override
            public void run() {
                try {
                    pollOnce();
                } catch (Exception ignored) {
                }
                handler.postDelayed(this, 1200);
            }
        };
        handler.post(poller);
    }

    private void pollOnce() {
        if (root == null) {
            return;
        }
        JSONObject o = readState();
        if (o == null) {
            return;
        }

        // 注意：这里故意不读 "enabled"。
        // 前端 currently 按「是否在桌宠页」写 enabled，会把刚画出来的窗口立刻收掉
        // （表现为启动后闪 0.1 秒）。显示/隐藏统一交给长按菜单与通知栏，
        // 等 App 内做出真正的开关后再启用。

        // scale：复用设置里已有的 pet.scale。
        // 只在文件里的值**发生变化**时应用，否则长按菜单里调的尺寸
        // 会被每秒一次的轮询立刻改回去。
        double sc = o.optDouble("scale", 1f);
        if (lastStateScale < 0) {
            lastStateScale = sc;
        } else if (Math.abs(sc - lastStateScale) > 0.01d) {
            lastStateScale = sc;
            prefs.edit().putFloat("scale", (float) sc).apply();
            applyScale();
        }

        String emotion = o.optString("emotion", "");
        String text = o.optString("text", "");
        if (!emotion.isEmpty() && !emotion.equals(lastEmotion)) {
            lastEmotion = emotion;
            prefs.edit().putString("emotion", emotion).apply();
            applyScale();
        }
        if (!text.isEmpty() && !text.equals(lastText) && bubble != null) {
            lastText = text;
            bubble.setText(text);
            bubble.setVisibility(View.VISIBLE);
            handler.removeCallbacks(hideBubble);
            handler.postDelayed(hideBubble, 9000);
        }
    }

    private final Runnable hideBubble = new Runnable() {
        @Override
        public void run() {
            if (bubble != null) {
                bubble.setVisibility(View.GONE);
            }
        }
    };

    /** 读取 data_dir/overlay_state.json（Rust 侧写的文件）。 */
    private JSONObject readState() {
        List<File> candidates = new ArrayList<>();
        File ext = getExternalFilesDir(null);
        if (ext != null) {
            candidates.add(new File(ext, "overlay_state.json"));
        }
        candidates.add(new File(getFilesDir().getParentFile(), "files/overlay_state.json"));
        candidates.add(new File(getFilesDir(), "overlay_state.json"));
        for (File f : candidates) {
            if (!f.exists()) {
                continue;
            }
            try (FileInputStream in = new FileInputStream(f)) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                }
                return new JSONObject(new String(bos.toByteArray(), StandardCharsets.UTF_8));
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    // ─── 立绘 ────────────────────────────────────────────────

    private Bitmap loadAvatar(String emotion) {
        File charsDir = new File(getExternalFilesDir(null), "game_data/characters");
        File[] roles = charsDir.listFiles();
        if (roles == null) {
            return null;
        }
        // 先按情绪找，再退化成任意一张
        for (File role : roles) {
            if (role == null || !role.isDirectory()) {
                continue;
            }
            if (!emotion.isEmpty()) {
                Bitmap b = decode(new File(new File(role, "avatar"), emotion + ".webp"));
                if (b != null) {
                    return b;
                }
            }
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
                if (f != null && f.isFile() && f.getName().toLowerCase().endsWith(".webp")) {
                    Bitmap b = BitmapFactory.decodeFile(f.getAbsolutePath());
                    if (b != null) {
                        return b;
                    }
                }
            }
        }
        return null;
    }

    private Bitmap decode(File f) {
        if (f == null || !f.exists()) {
            return null;
        }
        return BitmapFactory.decodeFile(f.getAbsolutePath());
    }

    private void openApp() {
        Intent i = new Intent(this, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        try {
            startActivity(i);
        } catch (Exception ignored) {
        }
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    @Override
    public void onDestroy() {
        if (handler != null && poller != null) {
            handler.removeCallbacks(poller);
        }
        if (root != null && wm != null) {
            try {
                wm.removeView(root);
            } catch (Exception ignored) {
            }
            root = null;
        }
        super.onDestroy();
    }
}
