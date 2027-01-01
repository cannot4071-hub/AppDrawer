package app.mrgemstar.appdrawer;

import android.app.Activity;
import android.content.*;
import android.content.pm.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.os.*;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import java.util.*;

/**
 * A second launcher for apps that the home screen leaves out. Tap opens, holding for
 * HOLD_MS puts the app back, and the "+" after the last icon adds another.
 */
public final class HiddenApps extends Activity {
    private static final int HOLD_MS = 5000;
    private static final int TAP_MS = 500;      /* a press let go later than this opens nothing */
    private static final String KEY = "hidden_apps";   /* also read by src/appdrawer.c */

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Map<String, Drawable> icons = new HashMap<String, Drawable>();
    private LinearLayout grid;
    private Runnable holding;                   /* the removal waiting for its 5 seconds */
    private View held;
    private ListPopupWindow dropdown;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        DockSettings.useRenderer(this, "gpu_settings");
        grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setPadding(0, dp(12), 0, dp(24));
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(0xff000000);
        scroll.setFillViewport(true);
        scroll.addView(grid);
        setContentView(scroll);
    }

    @Override protected void onResume() {
        super.onResume();
        show();
    }

    @Override protected void onPause() {
        release();
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (dropdown != null) dropdown.dismiss();
        super.onDestroy();
        icons.clear();
        System.gc();                            /* the icons' APKs */
    }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    /* ---------- the saved list, in the order the apps were added ---------- */
    private List<String> saved() {
        String all = getSharedPreferences("dock", MODE_PRIVATE).getString(KEY, "");
        List<String> out = new ArrayList<String>();
        for (String line : all.split("\n")) if (line.length() > 0) out.add(line);
        return out;
    }

    private void save(List<String> keys) {
        getSharedPreferences("dock", MODE_PRIVATE).edit()
                .putString(KEY, TextUtils.join("\n", keys)).apply();
    }

    private static String key(ResolveInfo app) {
        return app.activityInfo.packageName + "/" + app.activityInfo.name;
    }

    /** Every launchable app but our own: hiding Dock Settings would lock this screen away. */
    private Map<String, ResolveInfo> launchable() {
        Map<String, ResolveInfo> out = new HashMap<String, ResolveInfo>();
        for (ResolveInfo app : getPackageManager().queryIntentActivities(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0))
            if (!app.activityInfo.packageName.equals(getPackageName())) out.put(key(app), app);
        return out;
    }

    private Drawable icon(ResolveInfo app) {
        Drawable d = icons.get(key(app));
        if (d == null) {
            d = Icons.activity(this, app, 56);
            icons.put(key(app), d);
        }
        return d;
    }

    /* ---------- the grid ---------- */
    private void show() {
        release();
        grid.removeAllViews();
        Map<String, ResolveInfo> apps = launchable();
        List<View> cells = new ArrayList<View>();
        for (String key : saved()) {
            ResolveInfo app = apps.get(key);
            if (app != null) cells.add(appCell(app));      /* uninstalled ones take no place */
        }
        cells.add(plusCell());                  /* always in the next free place */

        int columns = Math.max(3, getResources().getDisplayMetrics().widthPixels / dp(88));
        LinearLayout row = null;
        for (int i = 0; i < cells.size(); i++) {
            if (i % columns == 0) {
                row = new LinearLayout(this);
                row.setWeightSum(columns);
                grid.addView(row, new LinearLayout.LayoutParams(-1, dp(104)));
            }
            row.addView(cells.get(i), new LinearLayout.LayoutParams(0, -1, 1f));
        }
    }

    private LinearLayout cell(View picture, String name) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        cell.setPadding(dp(2), dp(8), dp(2), 0);
        cell.addView(picture, new LinearLayout.LayoutParams(dp(56), dp(56)));
        TextView label = new TextView(this);
        label.setText(name);
        label.setTextColor(0xffffffff);
        label.setTextSize(12);
        label.setGravity(Gravity.CENTER);
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        label.setPadding(0, dp(6), 0, 0);
        cell.addView(label, new LinearLayout.LayoutParams(-1, -2));
        return cell;
    }

    private View appCell(final ResolveInfo app) {
        ImageView picture = new ImageView(this);
        picture.setImageDrawable(icon(app));
        final String name = IconCache.label(this, app);
        View cell = cell(picture, name);
        cell.setContentDescription(name);
        cell.setOnTouchListener(new View.OnTouchListener() {
            private float x, y;
            public boolean onTouch(final View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        release();
                        x = e.getX();
                        y = e.getY();
                        held = v;
                        v.animate().alpha(0.25f).setDuration(HOLD_MS);   /* shows the wait */
                        holding = new Runnable() {
                            public void run() {
                                release();
                                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                                List<String> keys = saved();
                                keys.remove(key(app));
                                save(keys);
                                show();
                            }
                        };
                        handler.postDelayed(holding, HOLD_MS);
                        break;
                    case MotionEvent.ACTION_MOVE:
                        int slop = ViewConfiguration.get(HiddenApps.this).getScaledTouchSlop();
                        if (Math.abs(e.getX() - x) > slop || Math.abs(e.getY() - y) > slop)
                            release();
                        break;
                    case MotionEvent.ACTION_UP:
                        boolean tap = held == v && e.getEventTime() - e.getDownTime() < TAP_MS;
                        release();
                        if (tap) open(app);
                        break;
                    case MotionEvent.ACTION_CANCEL:         /* the list started scrolling */
                        release();
                        break;
                }
                return true;
            }
        });
        return cell;
    }

    private void release() {
        if (holding != null) handler.removeCallbacks(holding);
        holding = null;
        if (held != null) {
            held.animate().cancel();
            held.setAlpha(1f);
        }
        held = null;
    }

    private void open(ResolveInfo app) {
        try {
            startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                    .setClassName(app.activityInfo.packageName, app.activityInfo.name)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));
        } catch (RuntimeException gone) {       /* removed or disabled meanwhile */
            show();
        }
    }

    private View plusCell() {
        TextView plus = new TextView(this);
        plus.setText("+");
        plus.setTextColor(0xffffffff);
        plus.setTextSize(36);
        plus.setGravity(Gravity.CENTER);
        plus.setIncludeFontPadding(false);
        View cell = cell(plus, "");
        cell.setContentDescription("Add an app");
        cell.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { choose(v); }
        });
        return cell;
    }

    /* ---------- the dropdown under the "+" ---------- */
    private void choose(View anchor) {
        final Map<String, ResolveInfo> all = launchable();
        for (String key : saved()) all.remove(key);
        if (all.isEmpty()) {
            Toast.makeText(this, "Every app is already here", Toast.LENGTH_SHORT).show();
            return;
        }
        final List<ResolveInfo> apps = new ArrayList<ResolveInfo>(all.values());
        final Map<ResolveInfo, String> names = new HashMap<ResolveInfo, String>();
        for (ResolveInfo app : apps) names.put(app, IconCache.label(this, app));
        Collections.sort(apps, new Comparator<ResolveInfo>() {
            public int compare(ResolveInfo a, ResolveInfo b) {
                return names.get(a).compareToIgnoreCase(names.get(b));
            }
        });

        BaseAdapter rows = new BaseAdapter() {
            public int getCount() { return apps.size(); }
            public Object getItem(int at) { return apps.get(at); }
            public long getItemId(int at) { return at; }
            public View getView(int at, View reuse, ViewGroup parent) {
                TextView row = (TextView) reuse;
                if (row == null) {
                    row = new TextView(HiddenApps.this);
                    row.setTextColor(0xffffffff);
                    row.setTextSize(16);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setMinHeight(dp(56));
                    row.setPadding(dp(12), dp(8), dp(12), dp(8));
                    row.setCompoundDrawablePadding(dp(12));
                }
                /* a copy: the grid's drawable must not share these bounds */
                Drawable d = icon(apps.get(at)).getConstantState().newDrawable();
                d.setBounds(0, 0, dp(40), dp(40));
                row.setCompoundDrawables(d, null, null, null);
                row.setText(names.get(apps.get(at)));
                return row;
            }
        };

        GradientDrawable black = new GradientDrawable();
        black.setColor(0xff000000);
        black.setStroke(Math.max(1, dp(1)), 0xff555555);    /* visible against the black screen */

        dropdown = new ListPopupWindow(this);
        dropdown.setAnchorView(anchor);
        dropdown.setAdapter(rows);
        dropdown.setBackgroundDrawable(black);
        dropdown.setModal(true);
        dropdown.setWidth(Math.min(dp(280),
                getResources().getDisplayMetrics().widthPixels - dp(16)));
        dropdown.setHeight(Math.min(dp(56) * apps.size(),
                getResources().getDisplayMetrics().heightPixels / 2));
        dropdown.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            public void onItemClick(AdapterView<?> list, View v, int at, long id) {
                List<String> keys = saved();
                keys.add(key(apps.get(at)));
                save(keys);
                dropdown.dismiss();
                show();                         /* the "+" moves along one place */
            }
        });
        dropdown.show();
    }
}
