package com.almaateeq.mukarrar;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.net.Uri;

import com.android.billingclient.api.AcknowledgePurchaseParams;
import com.android.billingclient.api.BillingClient;
import com.android.billingclient.api.BillingClientStateListener;
import com.android.billingclient.api.BillingFlowParams;
import com.android.billingclient.api.BillingResult;
import com.android.billingclient.api.PendingPurchasesParams;
import com.android.billingclient.api.ProductDetails;
import com.android.billingclient.api.Purchase;
import com.android.billingclient.api.PurchasesUpdatedListener;
import com.android.billingclient.api.QueryProductDetailsParams;
import com.android.billingclient.api.QueryPurchasesParams;

import org.json.JSONObject;

import java.util.Collections;
import java.util.List;

/**
 * خطة «ماسح المكرر»: شهر مجاني كامل من أول تثبيت، ثم اشتراك شهري من Google Play (mukarrar_monthly).
 * بعد انتهاء الشهر يبقى المسح والمعاينة، ويُقفل الحذف والنقل حتى يشترك المستخدم.
 * الاشتراك يُلغي الإعلانات. وإن لم يتجدد الاشتراك يعود القفل.
 */
public final class Plan {

    public static final String PRODUCT = "mukarrar_monthly";
    static final long TRIAL_MS = 30L * 24 * 60 * 60 * 1000;

    public interface Listener { void onPlan(JSONObject state); }

    private final Activity act;
    private final Listener listener;
    private final SharedPreferences prefs;
    private BillingClient client;
    private ProductDetails details;
    private volatile boolean subscribed;
    private volatile String price = "";

    public Plan(Activity act, Listener listener) {
        this.act = act;
        this.listener = listener;
        this.prefs = act.getSharedPreferences("plan", 0);
        subscribed = prefs.getBoolean("sub", false);     // آخر حالة معروفة حتى يرد Google Play
        if (!prefs.contains("start")) prefs.edit().putLong("start", firstInstall()).apply();
    }

    private long firstInstall() {
        try {
            PackageInfo p = act.getPackageManager().getPackageInfo(act.getPackageName(), 0);
            return p.firstInstallTime;
        } catch (Exception e) { return System.currentTimeMillis(); }
    }

    public long trialLeftMs() {
        long left = prefs.getLong("start", System.currentTimeMillis()) + TRIAL_MS - System.currentTimeMillis();
        return Math.max(0, left);
    }

    /** هل يُسمح بالحذف والنقل الآن؟ */
    public boolean unlocked() { return owner() || subscribed || trialLeftMs() > 0; }
    /** المالك (حساب المطوّر) لا يرى الاشتراك ولا يُقفل عليه شيء. */
    public boolean owner() { return prefs.getBoolean("owner", false); }
    public void republish() { publish(); }
    public boolean subscribed() { return subscribed; }

    public void start() {
        client = BillingClient.newBuilder(act)
                .setListener(new PurchasesUpdatedListener() {
                    @Override
                    public void onPurchasesUpdated(BillingResult r, List<Purchase> list) {
                        if (r.getResponseCode() == BillingClient.BillingResponseCode.OK && list != null) handle(list);
                        else publish();
                    }
                })
                .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
                .enableAutoServiceReconnection()
                .build();
        connect();
        publish();
    }

    private void connect() {
        client.startConnection(new BillingClientStateListener() {
            @Override
            public void onBillingSetupFinished(BillingResult r) {
                if (r.getResponseCode() != BillingClient.BillingResponseCode.OK) { publish(); return; }
                refresh();
                loadDetails();
            }
            @Override public void onBillingServiceDisconnected() { }
        });
    }

    /** يقرأ الاشتراك النشط من Google Play (عند الفتح وعند العودة إلى التطبيق). */
    public void refresh() {
        if (client == null || !client.isReady()) return;
        client.queryPurchasesAsync(QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.SUBS).build(),
                (r, list) -> { if (r.getResponseCode() == BillingClient.BillingResponseCode.OK) handle(list); });
    }

    private void handle(List<Purchase> list) {
        boolean active = false;
        for (Purchase p : list) {
            if (!p.getProducts().contains(PRODUCT)) continue;
            if (p.getPurchaseState() != Purchase.PurchaseState.PURCHASED) continue;
            active = true;
            if (!p.isAcknowledged()) {
                client.acknowledgePurchase(AcknowledgePurchaseParams.newBuilder().setPurchaseToken(p.getPurchaseToken()).build(), r -> { });
            }
        }
        subscribed = active;
        prefs.edit().putBoolean("sub", active).apply();
        publish();
    }

    private void loadDetails() {
        QueryProductDetailsParams q = QueryProductDetailsParams.newBuilder()
                .setProductList(Collections.singletonList(QueryProductDetailsParams.Product.newBuilder()
                        .setProductId(PRODUCT).setProductType(BillingClient.ProductType.SUBS).build()))
                .build();
        client.queryProductDetailsAsync(q, (r, res) -> {
            List<ProductDetails> l = res.getProductDetailsList();
            if (l != null && !l.isEmpty()) {
                details = l.get(0);
                try {
                    List<ProductDetails.SubscriptionOfferDetails> offers = details.getSubscriptionOfferDetails();
                    List<ProductDetails.PricingPhase> phases = offers.get(0).getPricingPhases().getPricingPhaseList();
                    price = phases.get(phases.size() - 1).getFormattedPrice();
                } catch (Exception ignored) { }
            }
            publish();
        });
    }

    /** يفتح شاشة الاشتراك من Google Play. */
    public void subscribe() {
        if (client == null || !client.isReady() || details == null || details.getSubscriptionOfferDetails() == null
                || details.getSubscriptionOfferDetails().isEmpty()) {
            if (client != null && !client.isReady()) connect();
            notReady();
            return;
        }
        String token = details.getSubscriptionOfferDetails().get(0).getOfferToken();
        BillingFlowParams p = BillingFlowParams.newBuilder()
                .setProductDetailsParamsList(Collections.singletonList(BillingFlowParams.ProductDetailsParams.newBuilder()
                        .setProductDetails(details).setOfferToken(token).build()))
                .build();
        client.launchBillingFlow(act, p);
    }

    /** صفحة إدارة الاشتراك وإلغائه في Google Play. */
    public void manage() {
        try {
            act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(
                    "https://play.google.com/store/account/subscriptions?sku=" + PRODUCT + "&package=" + act.getPackageName())));
        } catch (Exception ignored) { }
    }

    private void notReady() {
        try { JSONObject o = state(); o.put("error", "تعذّر الوصول إلى Google Play الآن. تأكد من الإنترنت وجرّب بعد قليل."); listener.onPlan(o); }
        catch (Exception ignored) { }
    }

    public JSONObject state() {
        JSONObject o = new JSONObject();
        try {
            o.put("sub", subscribed);
            o.put("owner", owner());
            long left = trialLeftMs();
            o.put("trialDays", (int) Math.ceil(left / 86400000.0));
            o.put("unlocked", unlocked());
            o.put("price", price);
        } catch (Exception ignored) { }
        return o;
    }

    private void publish() { listener.onPlan(state()); }

    public void release() { if (client != null) client.endConnection(); }
}
