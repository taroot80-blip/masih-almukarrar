package com.almaateeq.mukarrar;

import android.app.Activity;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;

import com.google.android.gms.ads.AdListener;
import com.google.android.gms.ads.AdRequest;
import com.google.android.gms.ads.AdSize;
import com.google.android.gms.ads.AdView;
import com.google.android.gms.ads.LoadAdError;
import com.google.android.gms.ads.MobileAds;
import com.google.android.gms.ads.RequestConfiguration;
import com.google.android.gms.ads.interstitial.InterstitialAd;
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback;
import com.google.android.ump.ConsentInformation;
import com.google.android.ump.ConsentRequestParameters;
import com.google.android.ump.UserMessagingPlatform;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Scanner;

/**
 * إعلانات جوجل (AdMob) مع «مفتاح الإعلانات» عن بُعد.
 * يقرأ التطبيق حالته من جدول ad_switches في Supabase عند كل فتح:
 *   صف التطبيق (app_id = APP_ID) وصف «all» للإيقاف العام.
 * إن لم يصل إلى الجدول يعمل بآخر حالة محفوظة، وفي أول تشغيل تبقى الإعلانات مطفأة.
 * وإن كان حقل الحزمة في اللوحة فارغًا أرسل التطبيق حزمته (getPackageName) مرة واحدة
 * إلى ad_report_package، فتظهر في اللوحة دون كتابة يدوية. الدالة لا تكتب فوق حزمة موجودة.
 *
 * القالب المعتمد لكل تطبيق جديد: انسخه، وغيّر السطر الأول وAPP_ID وأرقام الوحدات فقط.
 */
public final class AdsManager {
    // ---- تُضبط لكل تطبيق ----
    static final String APP_ID = "mukarrar";
    // أرقام الوحدات الحقيقية تُكتب هنا بعد إنشاء التطبيق في AdMob (mukarrar_banner_bottom وmukarrar_interstitial_break).
    // ما دامت فارغة، أو في نسخة التجربة، تُعرض إعلانات Google التجريبية.
    static final String REAL_BANNER = "ca-app-pub-3387103384174605/8027572249";
    static final String REAL_INTERSTITIAL = "ca-app-pub-3387103384174605/7836000550";
    static final boolean TEST_MODE = BuildConfig.DEBUG || REAL_BANNER.isEmpty() || REAL_INTERSTITIAL.isEmpty();
    static final String BANNER_ID = TEST_MODE ? "ca-app-pub-3940256099942544/6300978111" : REAL_BANNER;
    static final String INTERSTITIAL_ID = TEST_MODE ? "ca-app-pub-3940256099942544/1033173712" : REAL_INTERSTITIAL;
    static final String SUPABASE_URL = "https://ckounswwbsfbvtwczoqn.supabase.co";
    static final String SUPABASE_ANON = "sb_publishable_5reApMleeJ9PPRSdmAD0MQ_kNlNuECa"; // مفتاح القراءة العام فقط
    static final long INTERSTITIAL_GAP_MS = 3 * 60 * 1000;          // إعلان واحد كل 3 دقائق على الأكثر

    private final Activity act;
    private final FrameLayout bannerHolder;
    private final SharedPreferences prefs;
    private volatile boolean bannerOn, interstitialOn, started;
    private AdView banner;
    private InterstitialAd inter;
    private long lastInter;

    // الاستماع المباشر: ما دام التطبيق ظاهرًا يقرأ المفتاح كل LIVE_MS، فيصل التبديل خلال ثوانٍ
    static final long LIVE_MS = 3000;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean fetching, pkgSent;
    private boolean visible;
    private final Runnable live = new Runnable() {
        @Override public void run() {
            if (!visible) return;
            fetchSwitch();
            main.postDelayed(this, LIVE_MS);
        }
    };

    public AdsManager(Activity act, FrameLayout bannerHolder) {
        this.act = act;
        this.bannerHolder = bannerHolder;
        this.prefs = act.getSharedPreferences("ads_switch", 0);
        bannerOn = prefs.getBoolean("banner", false);
        interstitialOn = prefs.getBoolean("interstitial", false);
        bannerHolder.setVisibility(View.GONE);
    }

    /** يُستدعى من onCreate: يجلب المفتاح، ثم الموافقة (UMP)، ثم الإعلانات. */
    public void start() {
        fetchSwitch();
        ConsentRequestParameters p = new ConsentRequestParameters.Builder().build();
        ConsentInformation ci = UserMessagingPlatform.getConsentInformation(act);
        ci.requestConsentInfoUpdate(act, p,
                () -> UserMessagingPlatform.loadAndShowConsentFormIfRequired(act, e -> { if (ci.canRequestAds()) init(); }),
                e -> { if (ci.canRequestAds()) init(); });
        if (ci.canRequestAds()) init();
    }

    private void init() {
        if (started) return;
        started = true;
        // تصنيف G: إعلانات مناسبة لكل الأعمار، ويتقدّم على إعداد الحساب
        MobileAds.setRequestConfiguration(new RequestConfiguration.Builder()
                .setMaxAdContentRating(RequestConfiguration.MAX_AD_CONTENT_RATING_G).build());
        MobileAds.initialize(act, s -> act.runOnUiThread(this::apply));
    }

    /** المشترك في «ماسح المكرر» لا يرى إعلانات. */
    private volatile boolean premium;
    public void setPremium(boolean p) {
        if (premium == p) return;
        premium = p;
        main.post(this::apply);
    }

    /** يطبّق الحالة الحالية للمفتاح: يُظهر الإعلان أو يُخفيه تمامًا. */
    private void apply() {
        if (!started) return;
        if (bannerOn && !premium) {
            if (banner == null) {
                banner = new AdView(act);
                banner.setAdUnitId(BANNER_ID);
                banner.setAdSize(AdSize.BANNER);
                banner.setAdListener(new AdListener() {
                    @Override public void onAdLoaded() { bannerHolder.setVisibility(bannerOn ? View.VISIBLE : View.GONE); }
                    @Override public void onAdFailedToLoad(LoadAdError e) { bannerHolder.setVisibility(View.GONE); }
                });
                bannerHolder.addView(banner, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
                banner.loadAd(new AdRequest.Builder().build());
            }
        } else {
            bannerHolder.setVisibility(View.GONE);
            if (banner != null) { bannerHolder.removeAllViews(); banner.destroy(); banner = null; }
        }
        if (interstitialOn && !premium && inter == null) loadInterstitial();
        if (!interstitialOn || premium) inter = null;
    }

    private void loadInterstitial() {
        if (INTERSTITIAL_ID.isEmpty()) return;
        InterstitialAd.load(act, INTERSTITIAL_ID, new AdRequest.Builder().build(), new InterstitialAdLoadCallback() {
            @Override public void onAdLoaded(InterstitialAd ad) { inter = ad; }
            @Override public void onAdFailedToLoad(LoadAdError e) { inter = null; }
        });
    }

    /** يُستدعى عند استراحة طبيعية فقط (مثل الرجوع من صفحة النتيجة)، لا عند الفتح ولا الخروج. */
    public void maybeShowInterstitial() {
        long now = System.currentTimeMillis();
        if (premium || !interstitialOn || inter == null || now - lastInter < INTERSTITIAL_GAP_MS) return;
        lastInter = now;
        InterstitialAd ad = inter;
        inter = null;
        ad.show(act);
        loadInterstitial();
    }

    /** يقرأ صف التطبيق وصف «all» من Supabase في خيط جانبي. */
    private void fetchSwitch() {
        if (SUPABASE_URL.isEmpty() || fetching) return;
        fetching = true;
        new Thread(() -> {
            try {
                URL u = new URL(SUPABASE_URL + "/rest/v1/ad_switches?select=app_id,package,enabled,banner,interstitial&app_id=in.(all," + APP_ID + ")");
                HttpURLConnection c = (HttpURLConnection) u.openConnection();
                c.setConnectTimeout(6000);
                c.setReadTimeout(6000);
                c.setRequestProperty("apikey", SUPABASE_ANON);
                c.setRequestProperty("Authorization", "Bearer " + SUPABASE_ANON);
                String body;
                try (InputStream in = c.getInputStream(); Scanner sc = new Scanner(in, "UTF-8").useDelimiter("\\A")) {
                    body = sc.hasNext() ? sc.next() : "[]";
                }
                JSONArray rows = new JSONArray(body);
                boolean all = true, on = false, b = false, i = false, noPkg = false;
                for (int k = 0; k < rows.length(); k++) {
                    JSONObject r = rows.getJSONObject(k);
                    if ("all".equals(r.optString("app_id"))) all = r.optBoolean("enabled", true);
                    else {
                        on = r.optBoolean("enabled", false); b = r.optBoolean("banner", true); i = r.optBoolean("interstitial", false);
                        noPkg = r.isNull("package") || r.optString("package", "").trim().isEmpty();
                    }
                }
                // الأولوية للمفتاح: تُطبَّق حالته فورًا قبل أي خطوة أخرى
                boolean nb = all && on && b, ni = all && on && i;
                boolean changed = nb != bannerOn || ni != interstitialOn;
                if (changed || !started) main.post(() -> { bannerOn = nb; interstitialOn = ni; apply(); });
                if (changed) prefs.edit().putBoolean("banner", nb).putBoolean("interstitial", ni).apply();
                // بعده وفي الخلفية: يرسل حزمته إن كانت فارغة في اللوحة
                if (noPkg && !pkgSent) { pkgSent = true; reportPackage(); }
            } catch (Exception ignored) {
                // دون اتصال: تبقى آخر حالة محفوظة
            } finally {
                fetching = false;
            }
        }).start();
    }

    /** يرسل حزمة التطبيق إلى اللوحة حين يكون حقلها فارغًا (يُستدعى من خيط جانبي). */
    private void reportPackage() {
        try {
            URL u = new URL(SUPABASE_URL + "/rest/v1/rpc/ad_report_package");
            HttpURLConnection c = (HttpURLConnection) u.openConnection();
            c.setConnectTimeout(6000);
            c.setReadTimeout(6000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("apikey", SUPABASE_ANON);
            c.setRequestProperty("Authorization", "Bearer " + SUPABASE_ANON);
            c.setRequestProperty("Content-Type", "application/json");
            JSONObject body = new JSONObject().put("p_app", APP_ID).put("p_package", act.getPackageName());
            try (java.io.OutputStream out = c.getOutputStream()) { out.write(body.toString().getBytes("UTF-8")); }
            c.getResponseCode();
            c.disconnect();
        } catch (Exception ignored) {
            // يُعاد المحاولة عند الفتح التالي
        }
    }

    public void resume() {
        if (banner != null) banner.resume();
        visible = true;
        main.removeCallbacks(live);
        main.post(live);   // قراءة فورية ثم كل LIVE_MS
    }
    public void pause() { visible = false; main.removeCallbacks(live); if (banner != null) banner.pause(); }
    public void destroy() { visible = false; main.removeCallbacks(live); if (banner != null) banner.destroy(); }
}
