package com.example.ioslauncher;

import android.app.Activity;
import android.app.ActivityOptions;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.hardware.camera2.CameraManager;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextClock;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * iOS-style launcher: home screen pages, dock, page dots, clock widget,
 * Control Center (swipe down from the top edge). No root required.
 */
public class MainActivity extends Activity {

    static class AppItem {
        String label;
        String pkg;
        Intent intent;
        Drawable icon;
    }

    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    private FrameLayout root;
    private SnapScroll scroller;
    private LinearLayout pagesRow, dotsRow, dock, ccPanel;
    private FrameLayout cc;
    private GradientDrawable torchBg;
    private SeekBar volBar;
    private AudioManager audio;
    private PackageManager pm;
    private BroadcastReceiver pkgReceiver;

    private final List<AppItem> apps = new ArrayList<>();
    private boolean ccOpen = false, torchOn = false, fromTop = false;
    private float downY;
    private int statusH, navH, screenW, screenH, pageCount = 1;
    private float d;

    private int dp(float v) { return Math.round(v * d); }

    // ---------------------------------------------------------------- lifecycle
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        pm = getPackageManager();
        audio = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        d = getResources().getDisplayMetrics().density;
        DisplayMetrics dm = getResources().getDisplayMetrics();
        screenW = dm.widthPixels;
        screenH = dm.heightPixels;
        statusH = sysDim("status_bar_height", 24);
        navH = sysDim("navigation_bar_height", 0);

        root = new FrameLayout(this);
        root.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x22000000, 0x66000000}));

        int dockH = dp(84);
        int dockBottom = navH + dp(10);
        int dotsBottom = dockBottom + dockH + dp(8);
        int scrollBottom = dotsBottom + dp(22);

        scroller = new SnapScroll(this);
        scroller.setHorizontalScrollBarEnabled(false);
        scroller.setOverScrollMode(View.OVER_SCROLL_NEVER);
        pagesRow = new LinearLayout(this);
        pagesRow.setOrientation(LinearLayout.HORIZONTAL);
        scroller.addView(pagesRow, new FrameLayout.LayoutParams(WRAP, MATCH));
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(MATCH, MATCH);
        sp.topMargin = statusH;
        sp.bottomMargin = scrollBottom;
        root.addView(scroller, sp);

        dotsRow = new LinearLayout(this);
        dotsRow.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams dp1 = new FrameLayout.LayoutParams(WRAP, dp(14),
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        dp1.bottomMargin = dotsBottom;
        root.addView(dotsRow, dp1);

        dock = new LinearLayout(this);
        dock.setGravity(Gravity.CENTER);
        dock.setPadding(dp(10), 0, dp(10), 0);
        GradientDrawable dockBg = new GradientDrawable();
        dockBg.setColor(0x44FFFFFF);
        dockBg.setCornerRadius(dp(30));
        dock.setBackground(dockBg);
        FrameLayout.LayoutParams dk = new FrameLayout.LayoutParams(MATCH, dockH, Gravity.BOTTOM);
        dk.leftMargin = dp(12);
        dk.rightMargin = dp(12);
        dk.bottomMargin = dockBottom;
        root.addView(dock, dk);

        buildControlCenter();
        setContentView(root);

        pkgReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) { rebuild(); }
        };
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_PACKAGE_ADDED);
        f.addAction(Intent.ACTION_PACKAGE_REMOVED);
        f.addAction(Intent.ACTION_PACKAGE_CHANGED);
        f.addDataScheme("package");
        registerReceiver(pkgReceiver, f);

        root.post(new Runnable() { @Override public void run() { rebuild(); } });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (ccOpen) hideCC();
        scroller.smoothScrollTo(0, 0);
    }

    @Override
    public void onBackPressed() {
        if (ccOpen) hideCC(); else scroller.smoothScrollTo(0, 0);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try { unregisterReceiver(pkgReceiver); } catch (Exception ignored) { }
    }

    private int sysDim(String name, int fallbackDp) {
        int id = getResources().getIdentifier(name, "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : dp(fallbackDp);
    }

    // ---------------------------------------------------------------- gestures
    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) {
            downY = e.getRawY();
            fromTop = downY < statusH + dp(36);
        } else if (a == MotionEvent.ACTION_MOVE && fromTop && !ccOpen
                && e.getRawY() - downY > dp(50)) {
            fromTop = false;
            MotionEvent c = MotionEvent.obtain(e);
            c.setAction(MotionEvent.ACTION_CANCEL);
            super.dispatchTouchEvent(c);
            c.recycle();
            showCC();
            return true;
        }
        return super.dispatchTouchEvent(e);
    }

    // ---------------------------------------------------------------- data
    private void rebuild() {
        loadApps();
        buildPages();
        buildDock();
    }

    private void loadApps() {
        apps.clear();
        Intent m = new Intent(Intent.ACTION_MAIN);
        m.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> list = pm.queryIntentActivities(m, 0);
        for (ResolveInfo ri : list) {
            String pkg = ri.activityInfo.packageName;
            if (pkg.equals(getPackageName())) continue;
            AppItem a = new AppItem();
            a.label = String.valueOf(ri.loadLabel(pm));
            a.pkg = pkg;
            a.icon = ri.loadIcon(pm);
            a.intent = new Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER)
                    .setClassName(pkg, ri.activityInfo.name);
            apps.add(a);
        }
        Collections.sort(apps, (x, y) -> x.label.compareToIgnoreCase(y.label));
    }

    // ---------------------------------------------------------------- home pages
    private void buildPages() {
        pagesRow.removeAllViews();
        int W = scroller.getWidth() > 0 ? scroller.getWidth() : screenW;
        int H = scroller.getHeight() > 0 ? scroller.getHeight() : screenH - dp(260);
        int rowH = dp(96), clockH = dp(120);
        int rowsFirst = Math.max(2, (H - clockH) / rowH);
        int rowsOther = Math.max(2, H / rowH);
        int idx = 0, page = 0;
        while (true) {
            boolean first = page == 0;
            int rows = first ? rowsFirst : rowsOther;
            LinearLayout pg = new LinearLayout(this);
            pg.setOrientation(LinearLayout.VERTICAL);
            pg.setPadding(dp(8), 0, dp(8), 0);
            if (first) pg.addView(makeClock(), new LinearLayout.LayoutParams(MATCH, clockH));
            for (int r = 0; r < rows; r++) {
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                for (int c = 0; c < 4; c++) {
                    if (idx < apps.size()) {
                        row.addView(makeCell(apps.get(idx++)), new LinearLayout.LayoutParams(0, MATCH, 1f));
                    } else {
                        row.addView(new View(this), new LinearLayout.LayoutParams(0, MATCH, 1f));
                    }
                }
                pg.addView(row, new LinearLayout.LayoutParams(MATCH, rowH));
            }
            pagesRow.addView(pg, new LinearLayout.LayoutParams(W, MATCH));
            page++;
            if (idx >= apps.size()) break;
        }
        pageCount = page;
        scroller.pageW = W;
        updateDots(Math.min(scroller.lastPage, pageCount - 1));
    }

    private View makeClock() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        TextClock time = new TextClock(this);
        time.setFormat12Hour("h:mm");
        time.setFormat24Hour("HH:mm");
        time.setTextColor(Color.WHITE);
        time.setTextSize(58);
        time.setTypeface(android.graphics.Typeface.create("sans-serif-thin", android.graphics.Typeface.NORMAL));
        time.setShadowLayer(6, 0, 2, 0x66000000);
        TextClock date = new TextClock(this);
        date.setFormat12Hour("EEEE d MMMM");
        date.setFormat24Hour("EEEE d MMMM");
        date.setTextColor(0xEEFFFFFF);
        date.setTextSize(15);
        date.setShadowLayer(4, 0, 1, 0x66000000);
        box.addView(time, new LinearLayout.LayoutParams(WRAP, WRAP));
        box.addView(date, new LinearLayout.LayoutParams(WRAP, WRAP));
        return box;
    }

    private View makeCell(final AppItem a) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        cell.setPadding(0, dp(8), 0, 0);
        final ImageView iv = makeIcon(a, dp(60));
        cell.addView(iv, new LinearLayout.LayoutParams(dp(60), dp(60)));
        TextView tv = new TextView(this);
        tv.setText(a.label);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(11);
        tv.setSingleLine(true);
        tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tv.setGravity(Gravity.CENTER);
        tv.setShadowLayer(3, 0, 1, 0x99000000);
        tv.setPadding(dp(2), 0, dp(2), 0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH, WRAP);
        lp.topMargin = dp(5);
        cell.addView(tv, lp);
        cell.setOnClickListener(v -> launch(a, iv));
        cell.setOnLongClickListener(v -> { appMenu(a); return true; });
        return cell;
    }

    private ImageView makeIcon(AppItem a, int size) {
        ImageView iv = new ImageView(this);
        iv.setImageDrawable(a.icon);
        iv.setScaleType(ImageView.ScaleType.FIT_XY);
        final int radius = Math.round(size * 0.225f);
        iv.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radius);
            }
        });
        iv.setClipToOutline(true);
        return iv;
    }

    private void buildDock() {
        dock.removeAllViews();
        Intent[] ints = {
                new Intent(Intent.ACTION_DIAL),
                new Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:")),
                new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com")),
                new Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
        };
        for (Intent in : ints) {
            ResolveInfo ri = pm.resolveActivity(in, PackageManager.MATCH_DEFAULT_ONLY);
            if (ri == null || ri.activityInfo == null
                    || "android".equals(ri.activityInfo.packageName)) continue;
            AppItem a = new AppItem();
            a.label = String.valueOf(ri.loadLabel(pm));
            a.pkg = ri.activityInfo.packageName;
            a.icon = ri.loadIcon(pm);
            a.intent = in;
            final ImageView iv = makeIcon(a, dp(60));
            final AppItem fa = a;
            iv.setOnClickListener(v -> launch(fa, iv));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(60), dp(60));
            lp.leftMargin = dp(9);
            lp.rightMargin = dp(9);
            dock.addView(iv, lp);
        }
    }

    private void updateDots(int cur) {
        dotsRow.removeAllViews();
        for (int i = 0; i < pageCount; i++) {
            View dot = new View(this);
            GradientDrawable g = new GradientDrawable();
            g.setShape(GradientDrawable.OVAL);
            g.setColor(i == cur ? 0xFFFFFFFF : 0x66FFFFFF);
            dot.setBackground(g);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(7), dp(7));
            lp.leftMargin = dp(4);
            lp.rightMargin = dp(4);
            dotsRow.addView(dot, lp);
        }
    }

    // ---------------------------------------------------------------- actions
    private void launch(AppItem a, View src) {
        try {
            Intent i = new Intent(a.intent);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            Bundle o = ActivityOptions.makeScaleUpAnimation(src, 0, 0,
                    Math.max(1, src.getWidth()), Math.max(1, src.getHeight())).toBundle();
            startActivity(i, o);
        } catch (Exception e) {
            Toast.makeText(this, "تعذّر فتح التطبيق", Toast.LENGTH_SHORT).show();
        }
    }

    private void appMenu(final AppItem a) {
        new AlertDialog.Builder(this)
                .setTitle(a.label)
                .setItems(new CharSequence[]{"معلومات التطبيق", "حذف التطبيق"},
                        (dlg, which) -> {
                            Uri u = Uri.parse("package:" + a.pkg);
                            Intent i = which == 0
                                    ? new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, u)
                                    : new Intent(Intent.ACTION_DELETE, u);
                            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            try { startActivity(i); } catch (Exception ignored) { }
                        })
                .show();
    }

    // ---------------------------------------------------------------- control center
    private void buildControlCenter() {
        cc = new FrameLayout(this);
        cc.setBackgroundColor(0xB3000000);
        cc.setVisibility(View.GONE);
        cc.setClickable(true);
        cc.setOnClickListener(v -> hideCC());

        ccPanel = new LinearLayout(this);
        ccPanel.setOrientation(LinearLayout.VERTICAL);
        ccPanel.setPadding(dp(18), dp(18), dp(18), dp(18));
        ccPanel.setClickable(true);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF02C2C2E);
        bg.setCornerRadius(dp(28));
        ccPanel.setBackground(bg);
        FrameLayout.LayoutParams pp = new FrameLayout.LayoutParams(MATCH, WRAP);
        pp.leftMargin = dp(14);
        pp.rightMargin = dp(14);
        pp.topMargin = statusH + dp(14);
        cc.addView(ccPanel, pp);

        LinearLayout r1 = tileRow();
        r1.addView(tile("📶", "الواي فاي", () -> openSettings(Settings.ACTION_WIFI_SETTINGS)));
        r1.addView(tile("🔵", "بلوتوث", () -> openSettings(Settings.ACTION_BLUETOOTH_SETTINGS)));
        r1.addView(tile("✈️", "وضع الطيران", () -> openSettings(Settings.ACTION_AIRPLANE_MODE_SETTINGS)));
        ccPanel.addView(r1);

        LinearLayout r2 = tileRow();
        View torch = tile("🔦", "الكشاف", this::toggleTorch);
        torchBg = (GradientDrawable) torch.findViewWithTag("circle").getBackground();
        r2.addView(torch);
        r2.addView(tile("☀️", "الشاشة", () -> openSettings(Settings.ACTION_DISPLAY_SETTINGS)));
        r2.addView(tile("⚙️", "الإعدادات", () -> openSettings(Settings.ACTION_SETTINGS)));
        ccPanel.addView(r2);

        TextView vl = new TextView(this);
        vl.setText("🔊  الصوت");
        vl.setTextColor(Color.WHITE);
        vl.setTextSize(14);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(WRAP, WRAP);
        vlp.topMargin = dp(18);
        ccPanel.addView(vl, vlp);

        volBar = new SeekBar(this);
        volBar.setMax(audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        volBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean user) {
                if (user) audio.setStreamVolume(AudioManager.STREAM_MUSIC, p, 0);
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        });
        ccPanel.addView(volBar, new LinearLayout.LayoutParams(MATCH, WRAP));

        root.addView(cc, new FrameLayout.LayoutParams(MATCH, MATCH));
    }

    private LinearLayout tileRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH, WRAP);
        lp.bottomMargin = dp(8);
        row.setLayoutParams(lp);
        return row;
    }

    private View tile(String emoji, String label, final Runnable action) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setGravity(Gravity.CENTER_HORIZONTAL);
        t.setLayoutParams(new LinearLayout.LayoutParams(0, WRAP, 1f));
        TextView c = new TextView(this);
        c.setTag("circle");
        c.setText(emoji);
        c.setTextSize(26);
        c.setGravity(Gravity.CENTER);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(0xFF3A3A3C);
        c.setBackground(g);
        t.addView(c, new LinearLayout.LayoutParams(dp(64), dp(64)));
        TextView l = new TextView(this);
        l.setText(label);
        l.setTextColor(0xFFDDDDDD);
        l.setTextSize(11);
        l.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(WRAP, WRAP);
        lp.topMargin = dp(5);
        t.addView(l, lp);
        t.setOnClickListener(v -> action.run());
        return t;
    }

    private void openSettings(String action) {
        hideCC();
        try {
            startActivity(new Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) {
            Toast.makeText(this, "غير متاح", Toast.LENGTH_SHORT).show();
        }
    }

    private void toggleTorch() {
        try {
            CameraManager cm = (CameraManager) getSystemService(Context.CAMERA_SERVICE);
            String id = cm.getCameraIdList()[0];
            torchOn = !torchOn;
            cm.setTorchMode(id, torchOn);
            torchBg.setColor(torchOn ? 0xFFFFFFFF : 0xFF3A3A3C);
        } catch (Exception e) {
            torchOn = false;
            Toast.makeText(this, "الكشاف غير متاح", Toast.LENGTH_SHORT).show();
        }
    }

    private void showCC() {
        ccOpen = true;
        volBar.setProgress(audio.getStreamVolume(AudioManager.STREAM_MUSIC));
        cc.setVisibility(View.VISIBLE);
        cc.setAlpha(0f);
        ccPanel.setTranslationY(-dp(60));
        cc.animate().alpha(1f).setDuration(180).start();
        ccPanel.animate().translationY(0).setDuration(220).start();
    }

    private void hideCC() {
        ccOpen = false;
        cc.animate().alpha(0f).setDuration(150).withEndAction(new Runnable() {
            @Override public void run() { if (!ccOpen) cc.setVisibility(View.GONE); }
        }).start();
    }

    // ---------------------------------------------------------------- paging scroller
    private class SnapScroll extends HorizontalScrollView {
        int pageW = 1, startPage = 0, lastPage = 0;

        SnapScroll(Context c) { super(c); }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) startPage = Math.round(getScrollX() / (float) pageW);
            boolean r = super.onTouchEvent(e);
            if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                int moved = getScrollX() - startPage * pageW;
                int p = startPage;
                if (moved > pageW / 6) p++; else if (moved < -pageW / 6) p--;
                p = Math.max(0, Math.min(pageCount - 1, p));
                smoothScrollTo(p * pageW, 0);
            }
            return r;
        }

        @Override public void fling(int velocityX) { /* snap handled in onTouchEvent */ }

        @Override
        protected void onScrollChanged(int l, int t, int ol, int ot) {
            super.onScrollChanged(l, t, ol, ot);
            int p = Math.round(l / (float) pageW);
            if (p != lastPage) {
                lastPage = p;
                updateDots(p);
            }
        }
    }
}