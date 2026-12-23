package com.almaateeq.mukarrar;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaScannerConnection;
import android.media.ThumbnailUtils;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.Size;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** غلاف أندرويد: يعرض الواجهة المشتركة (assets/www) ويخدمها بمحرك المسح. */
public class MainActivity extends Activity {

    private static final String HOST = "mukarrar.app";
    private static final int GREEN = 0xff173a2b, LIGHT = 0xfff6f7f5;

    private WebView web;
    private View topPad, bottomPad;
    private Scanner scanner;
    private volatile byte[] result = "{\"groups\":[]}".getBytes();
    private List<File> roots = new ArrayList<File>();
    private AdsManager ads;
    private InAppUpdates updates;
    private Plan plan;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        topPad = new View(this); topPad.setBackgroundColor(GREEN);
        bottomPad = new View(this); bottomPad.setBackgroundColor(LIGHT);
        web = new WebView(this);
        web.setBackgroundColor(LIGHT);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        root.addView(topPad, new LinearLayout.LayoutParams(-1, 0));
        root.addView(web, new LinearLayout.LayoutParams(-1, 0, 1f));
        // مكان الشريط الإعلاني أسفل الشاشة (يختفي تمامًا حين يُطفأ من «مفتاح الإعلانات»)
        FrameLayout bannerHolder = new FrameLayout(this);
        bannerHolder.setBackgroundColor(LIGHT);
        root.addView(bannerHolder, new LinearLayout.LayoutParams(-1, -2));
        root.addView(bottomPad, new LinearLayout.LayoutParams(-1, 0));
        setContentView(root);

        // أندرويد 15+ يرسم التطبيق تحت أشرطة النظام؛ نملأ مكانها بلون الواجهة.
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets in) {
                int top, bottom;
                if (Build.VERSION.SDK_INT >= 30) {
                    android.graphics.Insets i = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                    top = i.top; bottom = i.bottom;
                } else {
                    top = in.getSystemWindowInsetTop(); bottom = in.getSystemWindowInsetBottom();
                }
                topPad.getLayoutParams().height = top;
                bottomPad.getLayoutParams().height = bottom;
                topPad.requestLayout(); bottomPad.requestLayout();
                return in;
            }
        });

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setTextZoom(100);
        web.addJavascriptInterface(new Bridge(), "AndroidBridge");
        web.setWebViewClient(new Client());
        web.setLongClickable(false);
        web.setHapticFeedbackEnabled(false);
        findRoots();
        web.loadUrl("https://" + HOST + "/index.html");

        // الإعلانات: المفتاح عن بُعد أولًا، ثم موافقة المستخدم (UMP)، ثم الإعلان
        ads = new AdsManager(this, bannerHolder);
        // الخطة: شهر مجاني ثم اشتراك شهري؛ المشترك بلا إعلانات
        plan = new Plan(this, new Plan.Listener() {
            @Override public void onPlan(JSONObject st) {
                if (ads != null) ads.setPremium(st.optBoolean("sub"));
                emit("plan", st);
            }
        });
        ads.setPremium(plan.subscribed());
        ads.start();
        plan.start();
        // تحديثات Google Play: مرن افتراضيًا، وإجباري إذا رُفعت النسخة بأولوية 4 أو 5
        updates = new InAppUpdates(this);
        updates.check();
    }

    @Override
    protected void onPause() {
        if (ads != null) ads.pause();
        super.onPause();
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        if (updates != null && updates.onActivityResult(code, result)) return;
        if (Owner.onResult(this, code, result, data, new Runnable() { @Override public void run() { if (plan != null) plan.republish(); } })) return;
        super.onActivityResult(code, result, data);
    }

    /** إعلان ملء الشاشة عند استراحة طبيعية فقط: بعد ظهور النتيجة أو انتهاء الحذف والنقل، مرة كل 3 دقائق على الأكثر. */
    private void naturalBreak() {
        web.postDelayed(new Runnable() {
            @Override
            public void run() { if (ads != null && !isFinishing()) ads.maybeShowInterstitial(); }
        }, 1200);
    }

    @Override
    protected void onResume() {
        super.onResume();
        findRoots();
        emitCaps();
        if (updates != null) updates.onResume();
        if (ads != null) ads.resume();
        if (plan != null) plan.refresh();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] p, int[] r) { emitCaps(); }

    @Override
    public void onBackPressed() {
        web.evaluateJavascript("window.Bridge?Bridge.back():false", new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String v) { if (!"true".equals(v)) finish(); }
        });
    }

    @Override
    protected void onDestroy() {
        if (scanner != null) scanner.cancel = true;
        if (updates != null) updates.release();
        if (ads != null) ads.destroy();
        if (plan != null) plan.release();
        web.destroy();
        super.onDestroy();
    }

    /* ---------- التخزين ---------- */

    /** الذاكرة الداخلية، وكل بطاقة ذاكرة أو قرص موصول. */
    private void findRoots() {
        List<File> l = new ArrayList<File>();
        l.add(Environment.getExternalStorageDirectory());
        File[] ext = getExternalFilesDirs(null);
        if (ext != null) for (File f : ext) {
            if (f == null) continue;
            String p = f.getPath();
            int i = p.indexOf("/Android/data/");
            if (i <= 0) continue;
            File r = new File(p.substring(0, i));
            if (!l.contains(r)) l.add(r);
        }
        roots = l;
    }

    private boolean granted() {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        return checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private void askPermission() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            }
        } else {
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE}, 1);
        }
    }

    /** لا يُمسّ ملف خارج الذاكرة الداخلية وبطاقات الذاكرة. */
    private File rootOf(File f) {
        try {
            String p = f.getCanonicalPath();
            for (File r : roots) if (p.startsWith(r.getCanonicalPath() + "/")) return r;
        } catch (Exception ignored) { }
        return null;
    }

    /* ---------- الجسر ---------- */

    private void emit(final String name, final JSONObject data) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() { web.evaluateJavascript("window.Bridge&&Bridge.emit('" + name + "'," + data + ")", null); }
        });
    }

    private void emitCaps() {
        try {
            JSONObject o = new JSONObject();
            o.put("platform", "android");
            o.put("types", new JSONArray(new String[]{"image", "video", "audio", "other"}));
            o.put("move", "folder");
            o.put("granted", granted());
            o.put("sd", roots.size() > 1);
            emit("caps", o);
        } catch (Exception ignored) { }
    }

    private void keepAwake(final boolean on) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }
        });
    }

    private final class Bridge {
        @JavascriptInterface
        public void post(String json) {
            try {
                final JSONObject o = new JSONObject(json);
                String cmd = o.optString("cmd");
                if ("ready".equals(cmd)) { emitCaps(); if (plan != null) emit("plan", plan.state()); }
                else if ("subscribe".equals(cmd)) runOnUiThread(new Runnable() { @Override public void run() { plan.subscribe(); } });
                else if ("manage".equals(cmd)) runOnUiThread(new Runnable() { @Override public void run() { plan.manage(); } });
                else if ("permission".equals(cmd)) runOnUiThread(new Runnable() { @Override public void run() { askPermission(); } });
                else if ("cancel".equals(cmd)) { if (scanner != null) scanner.cancel = true; }
                else if ("scan".equals(cmd)) scan(o);
                else if ("delete".equals(cmd) || "move".equals(cmd)) {
                    // بعد الشهر المجاني: الحذف والنقل للمشتركين فقط (يُتحقق هنا لا في الصفحة وحدها)
                    if (plan != null && !plan.unlocked()) { JSONObject st = plan.state(); st.put("locked", true); emit("plan", st); emit("done", new JSONObject().put("cancelled", true)); }
                    else apply(cmd, o.getJSONArray("ids"));
                }
                else if ("open".equals(cmd)) openPage(o.optString("page"));
                else if ("win".equals(cmd)) runOnUiThread(new Runnable() { @Override public void run() { Feedback.success(MainActivity.this); } });
                else if ("rate".equals(cmd)) runOnUiThread(new Runnable() { @Override public void run() { Feedback.askReview(MainActivity.this); } });
                else if ("store".equals(cmd)) runOnUiThread(new Runnable() { @Override public void run() { Feedback.store(MainActivity.this); } });
                else if ("share".equals(cmd)) runOnUiThread(new Runnable() { @Override public void run() { Feedback.share(MainActivity.this, "ماسح المكرر"); } });
                else if ("owner".equals(cmd)) runOnUiThread(new Runnable() { @Override public void run() { Owner.pick(MainActivity.this); } });
            } catch (Exception e) {
                fail(e);
            }
        }
    }

    /** يفتح صفحة الخصوصية أو الشروط في المتصفح؛ لا يُفتح غيرهما. */
    private void openPage(String page) {
        final String url = "terms".equals(page) ? "https://www.almaateeq.com/apps/mukarrar/terms.html"
                : "privacy".equals(page) ? "https://www.almaateeq.com/apps/mukarrar/privacy.html" : null;
        if (url == null) return;
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); } catch (Exception ignored) { }
            }
        });
    }

    private void fail(Exception e) {
        try { emit("error", new JSONObject().put("msg", "حدث خطأ: " + e.getClass().getSimpleName())); } catch (Exception ignored) { }
    }

    private void scan(JSONObject o) throws Exception {
        if (!granted()) { emitCaps(); return; }
        if (scanner != null) scanner.cancel = true;
        final Scanner sc = scanner = new Scanner();
        final Set<String> types = new HashSet<String>();
        JSONArray t = o.getJSONArray("types");
        for (int i = 0; i < t.length(); i++) types.add(t.getString(i));
        final boolean hidden = o.optBoolean("hidden");
        final List<File> rs = roots;
        new Thread(new Runnable() {
            @Override
            public void run() {
                keepAwake(true);
                try {
                    final long[] last = {0};
                    byte[] r = sc.run(rs, types, hidden, new Scanner.Out() {
                        @Override
                        public void progress(String phase, int done, int total) {
                            long now = System.currentTimeMillis();
                            if (done != total && now - last[0] < 120) return;
                            last[0] = now;
                            try { emit("progress", new JSONObject().put("phase", phase).put("done", done).put("total", total)); } catch (Exception ignored) { }
                        }
                    });
                    if (r != null && !sc.cancel) { result = r; emit("result", new JSONObject()); runOnUiThread(new Runnable() { @Override public void run() { naturalBreak(); } }); }
                } catch (Exception e) {
                    fail(e);
                } catch (OutOfMemoryError e) {
                    try { emit("error", new JSONObject().put("msg", "الملفات كثيرة جدًا على ذاكرة الجهاز. امسح نوعًا واحدًا في كل مرة.")); } catch (Exception ignored) { }
                } finally {
                    keepAwake(false);
                }
            }
        }, "scan").start();
    }

    private void apply(final String op, final JSONArray ids) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                keepAwake(true);
                JSONArray failed = new JSONArray();
                List<String> touched = new ArrayList<String>();
                String dest = null;
                int n = ids.length();
                try {
                    for (int i = 0; i < n; i++) {
                        String id = ids.getString(i);
                        File f = new File(id);
                        File r = rootOf(f);
                        boolean ok = false;
                        if (r != null && f.isFile()) {
                            if ("delete".equals(op)) {
                                ok = f.delete();
                            } else {
                                File dir = new File(r, Scanner.QUARANTINE);
                                if (dir.isDirectory() || dir.mkdirs()) {
                                    File to = Scanner.freeName(dir, f.getName());
                                    ok = f.renameTo(to);
                                    if (ok) { touched.add(to.getPath()); if (dest == null) dest = dir.getPath(); }
                                }
                            }
                        }
                        if (ok) touched.add(id); else failed.put(id);
                        if (i % 40 == 0) emit("opprogress", new JSONObject().put("done", i).put("total", n));
                    }
                    // ليختفي المحذوف من المعرض فورًا
                    for (int i = 0; i < touched.size(); i += 400) {
                        List<String> part = touched.subList(i, Math.min(touched.size(), i + 400));
                        MediaScannerConnection.scanFile(MainActivity.this, part.toArray(new String[0]), null, null);
                    }
                    JSONObject d = new JSONObject().put("op", op).put("failed", failed);
                    if (dest != null) d.put("dest", dest);
                    emit("done", d);
                    runOnUiThread(new Runnable() { @Override public void run() { naturalBreak(); } });
                } catch (Exception e) {
                    fail(e);
                } finally {
                    keepAwake(false);
                }
            }
        }, "apply").start();
    }

    /* ---------- خدمة الواجهة والصور المصغّرة ---------- */

    private final class Client extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) { return true; }

        @Override
        public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest req) {
            Uri u = req.getUrl();
            try {
                if (!HOST.equals(u.getHost())) return notFound();
                String p = u.getPath();
                if ("/api/result".equals(p)) return ok("application/json", new ByteArrayInputStream(result));
                if ("/api/thumb".equals(p)) {
                    String s = u.getQueryParameter("s");
                    byte[] jpg = thumb(u.getQueryParameter("id"), s == null ? 220 : Math.min(1200, Integer.parseInt(s)));
                    return jpg == null ? notFound() : ok("image/jpeg", new ByteArrayInputStream(jpg));
                }
                if (p == null || p.contains("..")) return notFound();
                return ok(mime(p), getAssets().open("www" + p));
            } catch (Exception e) {
                return notFound();
            }
        }
    }

    private static WebResourceResponse ok(String mime, InputStream in) {
        Map<String, String> h = new HashMap<String, String>();
        h.put("Cache-Control", "no-store");
        return new WebResourceResponse(mime, mime.startsWith("text") || mime.endsWith("json") || mime.endsWith("javascript") ? "utf-8" : null, 200, "OK", h, in);
    }

    private static WebResourceResponse notFound() {
        return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found", new HashMap<String, String>(), new ByteArrayInputStream(new byte[0]));
    }

    private static String mime(String p) {
        if (p.endsWith(".html")) return "text/html";
        if (p.endsWith(".css")) return "text/css";
        if (p.endsWith(".js")) return "application/javascript";
        if (p.endsWith(".woff2")) return "font/woff2";
        if (p.endsWith(".svg")) return "image/svg+xml";
        if (p.endsWith(".png")) return "image/png";
        return "application/octet-stream";
    }

    @SuppressWarnings("deprecation")
    private byte[] thumb(String id, int size) throws Exception {
        if (id == null) return null;
        File f = new File(id);
        if (rootOf(f) == null || !f.isFile()) return null;
        Bitmap bm;
        if ("video".equals(Scanner.typeOf(f.getName()))) {
            bm = Build.VERSION.SDK_INT >= 29
                    ? ThumbnailUtils.createVideoThumbnail(f, new Size(size, size), null)
                    : ThumbnailUtils.createVideoThumbnail(id, MediaStore.Video.Thumbnails.MINI_KIND);
        } else {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(id, o);
            int sample = 1;
            while (Math.min(o.outWidth, o.outHeight) / (sample * 2) >= size) sample *= 2;
            o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            bm = BitmapFactory.decodeFile(id, o);
        }
        if (bm == null) return null;
        ByteArrayOutputStream out = new ByteArrayOutputStream(16384);
        bm.compress(Bitmap.CompressFormat.JPEG, 78, out);
        bm.recycle();
        return out.toByteArray();
    }
}
