package com.vwid.applauncher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private static final String PREFS_NAME = "vwid_launcher_prefs";
    private static final String KEY_PINNED = "pinned_keys";
    private static final String CAR_SETTINGS_PKG = "com.android.car.settings";
    private static final String CAR_SETTINGS_CLS = "com.android.car.settings.common.CarSettingActivity";

    private static final int FILTER_ALL = 0;
    private static final int FILTER_USER = 1;
    private static final int FILTER_SYSTEM = 2;

    private static final int COLOR_BG = 0xFF0E141C;
    private static final int COLOR_HEADER = 0xFF161F2B;
    private static final int COLOR_CARD = 0xFF1C2636;
    private static final int COLOR_CARD_PRESSED = 0xFF2B3B52;
    private static final int COLOR_CARD_DELETE_BORDER = 0xFFE53935;
    private static final int COLOR_ACCENT = 0xFF1E88E5;
    private static final int COLOR_ACCENT_PRESSED = 0xFF1565C0;
    private static final int COLOR_DANGER = 0xFFD32F2F;
    private static final int COLOR_DANGER_PRESSED = 0xFFB71C1C;
    private static final int COLOR_TAB_BG = 0xFF233044;
    private static final int COLOR_TEXT = 0xFFF2F6FC;
    private static final int COLOR_TEXT_SUB = 0xFF93A4BC;
    private static final int COLOR_PIN = 0xFFFFCA28;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final List<AppEntry> allApps = new ArrayList<>();
    private final List<AppEntry> visibleApps = new ArrayList<>();

    private SharedPreferences prefs;
    private Set<String> pinnedKeys = new HashSet<>();
    private int currentFilter = FILTER_ALL;
    private boolean uninstallMode = false;
    private boolean pkgReceiverRegistered = false;

    private TextView countBadge;
    private TextView tabAll;
    private TextView tabUser;
    private TextView tabSystem;
    private TextView btnUninstallMode;
    private GridView gridView;
    private TextView emptyView;
    private AppGridAdapter adapter;

    private final BroadcastReceiver packageChangeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            reloadApps();
        }
    };

    static final class AppEntry {
        final String key;
        final String packageName;
        final String activityName;
        final String label;
        final String versionName;
        final boolean isSystem;
        final boolean isUpdatedSystem;
        final boolean isCarSettings;
        final Drawable icon;

        AppEntry(String key, String packageName, String activityName, String label,
                 String versionName, boolean isSystem, boolean isUpdatedSystem,
                 boolean isCarSettings, Drawable icon) {
            this.key = key;
            this.packageName = packageName;
            this.activityName = activityName;
            this.label = label;
            this.versionName = versionName;
            this.isSystem = isSystem;
            this.isUpdatedSystem = isUpdatedSystem;
            this.isCarSettings = isCarSettings;
            this.icon = icon;
        }

        boolean canUninstall() {
            if (isCarSettings) return false;
            return !isSystem || isUpdatedSystem;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        loadPinnedKeys();

        getWindow().setStatusBarColor(COLOR_HEADER);
        getWindow().setNavigationBarColor(COLOR_BG);

        setContentView(buildRootView());

        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_PACKAGE_ADDED);
        filter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        filter.addAction(Intent.ACTION_PACKAGE_REPLACED);
        filter.addDataScheme("package");
        registerReceiver(packageChangeReceiver, filter);
        pkgReceiverRegistered = true;

        reloadApps();
    }

    @Override
    protected void onResume() {
        super.onResume();
        reloadApps();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (pkgReceiverRegistered) {
            try {
                unregisterReceiver(packageChangeReceiver);
            } catch (Throwable ignored) {
            }
            pkgReceiverRegistered = false;
        }
        executor.shutdownNow();
    }

    @Override
    public void onBackPressed() {
        if (uninstallMode) {
            setUninstallMode(false);
            return;
        }
        super.onBackPressed();
    }

    private void loadPinnedKeys() {
        Set<String> saved = prefs.getStringSet(KEY_PINNED, null);
        pinnedKeys = new HashSet<>();
        if (saved != null) {
            pinnedKeys.addAll(saved);
        } else {
            pinnedKeys.add(CAR_SETTINGS_PKG + "/" + CAR_SETTINGS_CLS);
        }
    }

    private void savePinnedKeys() {
        prefs.edit().putStringSet(KEY_PINNED, new HashSet<>(pinnedKeys)).apply();
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics()));
    }

    private GradientDrawable roundRect(int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private GradientDrawable roundRectWithStroke(int color, int strokeColor, int strokeDp, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        d.setStroke(dp(strokeDp), strokeColor);
        return d;
    }

    private StateListDrawable clickableRoundRect(int normalColor, int pressedColor, int radiusDp) {
        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_pressed}, roundRect(pressedColor, radiusDp));
        sld.addState(new int[]{android.R.attr.state_focused}, roundRect(pressedColor, radiusDp));
        sld.addState(new int[]{}, roundRect(normalColor, radiusDp));
        return sld;
    }

    private StateListDrawable clickableCardDeleteBg() {
        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_pressed},
                roundRectWithStroke(0xFF3A1E24, COLOR_CARD_DELETE_BORDER, 2, 16));
        sld.addState(new int[]{},
                roundRectWithStroke(COLOR_CARD, COLOR_CARD_DELETE_BORDER, 2, 16));
        return sld;
    }

    private View buildRootView() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(COLOR_BG);

        // Header bar
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(COLOR_HEADER);
        header.setPadding(dp(20), dp(10), dp(20), dp(10));
        root.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(68)));

        // Title + count
        TextView title = new TextView(this);
        title.setText("车机应用启动器");
        title.setTextColor(COLOR_TEXT);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(title);

        countBadge = new TextView(this);
        countBadge.setText("加载中...");
        countBadge.setTextColor(COLOR_TEXT_SUB);
        countBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        countBadge.setBackground(roundRect(COLOR_TAB_BG, 12));
        countBadge.setPadding(dp(10), dp(4), dp(10), dp(4));
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        badgeLp.leftMargin = dp(10);
        header.addView(countBadge, badgeLp);

        // Spacer
        header.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        // Filter segmented bar
        LinearLayout tabContainer = new LinearLayout(this);
        tabContainer.setOrientation(LinearLayout.HORIZONTAL);
        tabContainer.setBackground(roundRect(COLOR_TAB_BG, 22));
        tabContainer.setPadding(dp(4), dp(4), dp(4), dp(4));
        header.addView(tabContainer);

        tabAll = makeTabButton("全部", FILTER_ALL);
        tabUser = makeTabButton("第三方", FILTER_USER);
        tabSystem = makeTabButton("系统", FILTER_SYSTEM);
        tabContainer.addView(tabAll);
        tabContainer.addView(tabUser);
        tabContainer.addView(tabSystem);
        updateTabStyles();

        header.addView(new View(this), new LinearLayout.LayoutParams(dp(12), 1));

        // Uninstall mode toggle button
        btnUninstallMode = new TextView(this);
        btnUninstallMode.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        btnUninstallMode.setTypeface(Typeface.DEFAULT_BOLD);
        btnUninstallMode.setGravity(Gravity.CENTER);
        btnUninstallMode.setPadding(dp(15), dp(10), dp(15), dp(10));
        btnUninstallMode.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setUninstallMode(!uninstallMode);
            }
        });
        header.addView(btnUninstallMode);
        updateUninstallButtonStyle();

        // Quick button: Car Settings
        TextView btnSettings = new TextView(this);
        btnSettings.setText("⚙ 设置");
        btnSettings.setTextColor(Color.WHITE);
        btnSettings.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        btnSettings.setTypeface(Typeface.DEFAULT_BOLD);
        btnSettings.setGravity(Gravity.CENTER);
        btnSettings.setBackground(clickableRoundRect(COLOR_ACCENT, COLOR_ACCENT_PRESSED, 22));
        btnSettings.setPadding(dp(16), dp(10), dp(16), dp(10));
        LinearLayout.LayoutParams setLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        setLp.leftMargin = dp(10);
        btnSettings.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openCarSettings();
            }
        });
        header.addView(btnSettings, setLp);

        // Refresh button
        TextView btnRefresh = new TextView(this);
        btnRefresh.setText("↻ 刷新");
        btnRefresh.setTextColor(COLOR_TEXT);
        btnRefresh.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        btnRefresh.setGravity(Gravity.CENTER);
        btnRefresh.setBackground(clickableRoundRect(COLOR_TAB_BG, COLOR_CARD_PRESSED, 22));
        btnRefresh.setPadding(dp(14), dp(10), dp(14), dp(10));
        LinearLayout.LayoutParams refreshLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        refreshLp.leftMargin = dp(10);
        btnRefresh.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                reloadApps();
                Toast.makeText(MainActivity.this, "已刷新应用列表", Toast.LENGTH_SHORT).show();
            }
        });
        header.addView(btnRefresh, refreshLp);

        // Divider
        View divider = new View(this);
        divider.setBackgroundColor(0xFF243142);
        root.addView(divider, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));

        // Content container
        FrameLayout content = new FrameLayout(this);
        root.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        gridView = new GridView(this);
        gridView.setNumColumns(6);
        gridView.setHorizontalSpacing(dp(14));
        gridView.setVerticalSpacing(dp(14));
        gridView.setPadding(dp(20), dp(16), dp(20), dp(20));
        gridView.setClipToPadding(false);
        gridView.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        gridView.setSelector(android.R.color.transparent);
        gridView.setScrollbarFadingEnabled(false);

        adapter = new AppGridAdapter();
        gridView.setAdapter(adapter);
        gridView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (position < 0 || position >= visibleApps.size()) return;
                AppEntry entry = visibleApps.get(position);
                if (uninstallMode) {
                    if (entry.canUninstall()) {
                        requestUninstall(entry);
                    } else {
                        Toast.makeText(MainActivity.this,
                                entry.label + " 为系统预置应用，无法直接卸载", Toast.LENGTH_SHORT).show();
                    }
                } else {
                    launchApp(entry);
                }
            }
        });
        gridView.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
                if (position >= 0 && position < visibleApps.size()) {
                    AppEntry entry = visibleApps.get(position);
                    if (entry.canUninstall()) {
                        requestUninstall(entry);
                    } else {
                        showSystemAppMenu(entry);
                    }
                    return true;
                }
                return false;
            }
        });
        content.addView(gridView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        emptyView = new TextView(this);
        emptyView.setText("正在加载车机应用...");
        emptyView.setTextColor(COLOR_TEXT_SUB);
        emptyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        emptyView.setGravity(Gravity.CENTER);
        content.addView(emptyView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        return root;
    }

    private void setUninstallMode(boolean enabled) {
        uninstallMode = enabled;
        updateUninstallButtonStyle();
        adapter.notifyDataSetChanged();
        if (enabled) {
            Toast.makeText(this, "卸载模式：点击带红色 ✕ 的应用即可卸载", Toast.LENGTH_SHORT).show();
        }
    }

    private void updateUninstallButtonStyle() {
        if (uninstallMode) {
            btnUninstallMode.setText("✓ 完成卸载");
            btnUninstallMode.setTextColor(Color.WHITE);
            btnUninstallMode.setBackground(clickableRoundRect(COLOR_DANGER, COLOR_DANGER_PRESSED, 22));
        } else {
            btnUninstallMode.setText("🗑 卸载模式");
            btnUninstallMode.setTextColor(0xFFFF8A80);
            btnUninstallMode.setBackground(clickableRoundRect(COLOR_TAB_BG, COLOR_CARD_PRESSED, 22));
        }
    }

    private TextView makeTabButton(String label, final int filterMode) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(16), dp(7), dp(16), dp(7));
        tv.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (currentFilter != filterMode) {
                    currentFilter = filterMode;
                    updateTabStyles();
                    applyFilterAndSort();
                }
            }
        });
        return tv;
    }

    private void updateTabStyles() {
        styleTab(tabAll, currentFilter == FILTER_ALL);
        styleTab(tabUser, currentFilter == FILTER_USER);
        styleTab(tabSystem, currentFilter == FILTER_SYSTEM);
    }

    private void styleTab(TextView tv, boolean active) {
        if (active) {
            tv.setBackground(roundRect(COLOR_ACCENT, 18));
            tv.setTextColor(Color.WHITE);
            tv.setTypeface(Typeface.DEFAULT_BOLD);
        } else {
            tv.setBackgroundColor(Color.TRANSPARENT);
            tv.setTextColor(COLOR_TEXT_SUB);
            tv.setTypeface(Typeface.DEFAULT);
        }
    }

    private void reloadApps() {
        executor.execute(new Runnable() {
            @Override
            public void run() {
                final List<AppEntry> loaded = queryInstalledApps();
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        allApps.clear();
                        allApps.addAll(loaded);
                        applyFilterAndSort();
                    }
                });
            }
        });
    }

    private List<AppEntry> queryInstalledApps() {
        PackageManager pm = getPackageManager();
        String selfPkg = getPackageName();
        Map<String, AppEntry> dedup = new HashMap<>();

        Intent launcherIntent = new Intent(Intent.ACTION_MAIN, null);
        launcherIntent.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> resolved = pm.queryIntentActivities(launcherIntent, 0);
        if (resolved != null) {
            for (ResolveInfo ri : resolved) {
                if (ri.activityInfo == null) continue;
                String pkg = ri.activityInfo.packageName;
                String cls = ri.activityInfo.name;
                if (selfPkg.equals(pkg)) continue;
                String key = pkg + "/" + cls;
                if (dedup.containsKey(key)) continue;

                CharSequence cs = ri.loadLabel(pm);
                String label = (cs != null && cs.length() > 0) ? cs.toString().trim() : pkg;
                Drawable icon = null;
                try {
                    icon = ri.loadIcon(pm);
                } catch (Throwable ignored) {
                }
                boolean isSys = false;
                boolean isUpdatedSys = false;
                String ver = "";
                try {
                    PackageInfo pi = pm.getPackageInfo(pkg, 0);
                    if (pi.versionName != null) ver = pi.versionName;
                    if (pi.applicationInfo != null) {
                        int flags = pi.applicationInfo.flags;
                        isSys = (flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                        isUpdatedSys = (flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0;
                    }
                } catch (Throwable ignored) {
                }
                dedup.put(key, new AppEntry(key, pkg, cls, label, ver, isSys, isUpdatedSys, false, icon));
            }
        }

        // Always include Android Car Settings
        String settingsKey = CAR_SETTINGS_PKG + "/" + CAR_SETTINGS_CLS;
        if (!dedup.containsKey(settingsKey)) {
            try {
                ApplicationInfo ai = pm.getApplicationInfo(CAR_SETTINGS_PKG, 0);
                PackageInfo pi = pm.getPackageInfo(CAR_SETTINGS_PKG, 0);
                Drawable icon = pm.getApplicationIcon(ai);
                String ver = pi.versionName != null ? pi.versionName : "";
                dedup.put(settingsKey, new AppEntry(
                        settingsKey, CAR_SETTINGS_PKG, CAR_SETTINGS_CLS,
                        "安卓车载设置", ver, true, false, true, icon));
            } catch (Throwable ignored) {
            }
        }

        return new ArrayList<>(dedup.values());
    }

    private void applyFilterAndSort() {
        visibleApps.clear();
        for (AppEntry entry : allApps) {
            if (currentFilter == FILTER_USER && entry.isSystem) continue;
            if (currentFilter == FILTER_SYSTEM && !entry.isSystem) continue;
            visibleApps.add(entry);
        }

        final Collator collator = Collator.getInstance(Locale.CHINA);
        Collections.sort(visibleApps, new Comparator<AppEntry>() {
            @Override
            public int compare(AppEntry a, AppEntry b) {
                boolean pa = pinnedKeys.contains(a.key);
                boolean pb = pinnedKeys.contains(b.key);
                if (pa != pb) return pa ? -1 : 1;
                if (currentFilter == FILTER_ALL && a.isSystem != b.isSystem) {
                    return a.isSystem ? 1 : -1;
                }
                return collator.compare(a.label, b.label);
            }
        });

        adapter.notifyDataSetChanged();
        countBadge.setText(visibleApps.size() + " 个应用");
        if (visibleApps.isEmpty()) {
            emptyView.setText("当前分类下没有可启动的应用");
            emptyView.setVisibility(View.VISIBLE);
        } else {
            emptyView.setVisibility(View.GONE);
        }
    }

    private void openCarSettings() {
        try {
            Intent intent = new Intent();
            intent.setComponent(new ComponentName(CAR_SETTINGS_PKG, CAR_SETTINGS_CLS));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
            return;
        } catch (Throwable ignored) {
        }
        try {
            Intent fallback = new Intent(Settings.ACTION_SETTINGS);
            fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(fallback);
        } catch (Throwable t) {
            Toast.makeText(this, "无法打开车机设置: " + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void requestUninstall(AppEntry entry) {
        try {
            Intent intent = new Intent(Intent.ACTION_DELETE);
            intent.setData(Uri.parse("package:" + entry.packageName));
            intent.putExtra(Intent.EXTRA_RETURN_RESULT, true);
            startActivity(intent);
        } catch (Throwable t) {
            Toast.makeText(this, "无法调起卸载界面: " + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void launchApp(AppEntry entry) {
        try {
            Intent intent = new Intent(Intent.ACTION_MAIN);
            if (!entry.isCarSettings) {
                intent.addCategory(Intent.CATEGORY_LAUNCHER);
            }
            intent.setComponent(new ComponentName(entry.packageName, entry.activityName));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            startActivity(intent);
        } catch (Throwable t) {
            try {
                Intent fallback = getPackageManager().getLaunchIntentForPackage(entry.packageName);
                if (fallback != null) {
                    fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(fallback);
                    return;
                }
            } catch (Throwable ignored) {
            }
            Toast.makeText(this, "启动失败: " + entry.label, Toast.LENGTH_SHORT).show();
        }
    }

    private void showSystemAppMenu(final AppEntry entry) {
        final boolean isPinned = pinnedKeys.contains(entry.key);
        String verInfo = TextUtils.isEmpty(entry.versionName) ? "" : ("  v" + entry.versionName);
        String subtitle = entry.packageName + verInfo + "（系统应用，不可卸载）";

        final List<String> actions = new ArrayList<>();
        actions.add("启动应用");
        actions.add(isPinned ? "取消置顶" : "置顶到最前");
        actions.add("打开安卓车载设置（管理通知 / 强停 / 存储）");

        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(entry.label + "\n" + subtitle)
                .setItems(actions.toArray(new String[0]), (dialog, which) -> {
                    String picked = actions.get(which);
                    if ("启动应用".equals(picked)) {
                        launchApp(entry);
                    } else if ("置顶到最前".equals(picked)) {
                        pinnedKeys.add(entry.key);
                        savePinnedKeys();
                        applyFilterAndSort();
                        Toast.makeText(MainActivity.this, "已置顶: " + entry.label, Toast.LENGTH_SHORT).show();
                    } else if ("取消置顶".equals(picked)) {
                        pinnedKeys.remove(entry.key);
                        savePinnedKeys();
                        applyFilterAndSort();
                        Toast.makeText(MainActivity.this, "已取消置顶: " + entry.label, Toast.LENGTH_SHORT).show();
                    } else {
                        openCarSettings();
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private final class AppGridAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return visibleApps.size();
        }

        @Override
        public Object getItem(int position) {
            return visibleApps.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            ViewHolder holder;
            if (convertView == null) {
                FrameLayout card = new FrameLayout(MainActivity.this);
                card.setLayoutParams(new GridView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(132)));

                LinearLayout inner = new LinearLayout(MainActivity.this);
                inner.setOrientation(LinearLayout.VERTICAL);
                inner.setGravity(Gravity.CENTER);
                inner.setPadding(dp(10), dp(14), dp(10), dp(10));
                card.addView(inner, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                ImageView iv = new ImageView(MainActivity.this);
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                inner.addView(iv, new LinearLayout.LayoutParams(dp(62), dp(62)));

                TextView tv = new TextView(MainActivity.this);
                tv.setTextColor(COLOR_TEXT);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
                tv.setGravity(Gravity.CENTER);
                tv.setMaxLines(2);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams tvLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                tvLp.topMargin = dp(8);
                inner.addView(tv, tvLp);

                TextView pinStar = new TextView(MainActivity.this);
                pinStar.setText("★");
                pinStar.setTextColor(COLOR_PIN);
                pinStar.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
                FrameLayout.LayoutParams pinLp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                pinLp.gravity = Gravity.TOP | Gravity.END;
                pinLp.topMargin = dp(6);
                pinLp.rightMargin = dp(10);
                card.addView(pinStar, pinLp);

                TextView delBadge = new TextView(MainActivity.this);
                delBadge.setText("✕");
                delBadge.setTextColor(Color.WHITE);
                delBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                delBadge.setTypeface(Typeface.DEFAULT_BOLD);
                delBadge.setGravity(Gravity.CENTER);
                delBadge.setBackground(roundRect(COLOR_DANGER, 13));
                FrameLayout.LayoutParams delLp = new FrameLayout.LayoutParams(dp(26), dp(26));
                delLp.gravity = Gravity.TOP | Gravity.END;
                delLp.topMargin = dp(8);
                delLp.rightMargin = dp(8);
                card.addView(delBadge, delLp);

                holder = new ViewHolder(card, iv, tv, pinStar, delBadge);
                card.setTag(holder);
                convertView = card;
            } else {
                holder = (ViewHolder) convertView.getTag();
            }

            AppEntry entry = visibleApps.get(position);
            holder.label.setText(entry.label);
            if (entry.icon != null) {
                holder.icon.setImageDrawable(entry.icon);
            } else {
                holder.icon.setImageResource(android.R.drawable.sym_def_app_icon);
            }

            boolean showDelete = uninstallMode && entry.canUninstall();
            if (showDelete) {
                holder.card.setBackground(clickableCardDeleteBg());
                holder.card.setAlpha(1.0f);
                holder.delBadge.setVisibility(View.VISIBLE);
                holder.pinStar.setVisibility(View.GONE);
            } else {
                holder.card.setBackground(clickableRoundRect(COLOR_CARD, COLOR_CARD_PRESSED, 16));
                holder.card.setAlpha(uninstallMode ? 0.42f : 1.0f);
                holder.delBadge.setVisibility(View.GONE);
                holder.pinStar.setVisibility(pinnedKeys.contains(entry.key) ? View.VISIBLE : View.GONE);
            }
            return convertView;
        }
    }

    private static final class ViewHolder {
        final FrameLayout card;
        final ImageView icon;
        final TextView label;
        final TextView pinStar;
        final TextView delBadge;

        ViewHolder(FrameLayout card, ImageView icon, TextView label, TextView pinStar, TextView delBadge) {
            this.card = card;
            this.icon = icon;
            this.label = label;
            this.pinStar = pinStar;
            this.delBadge = delBadge;
        }
    }
}
