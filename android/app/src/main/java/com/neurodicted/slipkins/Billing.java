package com.neurodicted.slipkins;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import android.util.Log;

import com.android.billingclient.api.AcknowledgePurchaseParams;
import com.android.billingclient.api.BillingClient;
import com.android.billingclient.api.BillingClientStateListener;
import com.android.billingclient.api.BillingFlowParams;
import com.android.billingclient.api.BillingResult;
import com.android.billingclient.api.ConsumeParams;
import com.android.billingclient.api.PendingPurchasesParams;
import com.android.billingclient.api.ProductDetails;
import com.android.billingclient.api.Purchase;
import com.android.billingclient.api.QueryProductDetailsParams;
import com.android.billingclient.api.QueryPurchasesParams;

import org.json.JSONArray;
import org.json.JSONObject;

import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Google Play Billing (v3.18) for the seven in-app products.
 *
 * A purchase is granted exactly once: when Play reports it as paid (and its signature checks out), it is first saved
 * here as a pending grant, then handed to the game (slipkins.purchaseDone). The game adds the coins or items, saves,
 * and answers SlipkinsNative.grantDone(token); only then is the pending grant dropped. If the app closes in between,
 * the grant is handed over again at the next launch, and the game ignores a token it has already granted.
 * Coin and hint packs are consumed so they can be bought again; the starter pack and Remove ads are kept (acknowledged),
 * so "Restore purchases" and a reinstall bring them back.
 */
final class Billing {
    interface Host {
        Activity activity();
        void js(String code);
        /** A paid product: Remove ads switches off forced ads; a new purchase also starts the no-interstitial quiet time. */
        void purchased(String productId, boolean isNew);
    }

    static final String STARTER = "starter_pack", NOADS = "remove_ads";
    static final List<String> PRODUCTS = Arrays.asList(STARTER, NOADS, "coins_500", "coins_1200", "coins_3200", "coins_7500", "hints_10");
    private static final Set<String> KEPT = new HashSet<>(Arrays.asList(STARTER, NOADS));
    private static final String TAG = "SlipkinsBilling";
    private static final String PREFS = "slipkins_billing";

    private final Host host;
    private final Context app;
    private BillingClient client;
    private final Map<String, ProductDetails> details = new HashMap<>();
    private boolean connected, gameReady;
    private String buying;

    Billing(Host host) {
        this.host = host;
        this.app = host.activity().getApplicationContext();
    }

    /** Off when Remote Config says so, or in a Play build whose licence key is still a placeholder. */
    static boolean available() {
        if (!Rc.bool("iap_enabled")) return false;
        return BuildConfig.DEBUG || Ads.set(BuildConfig.PLAY_LICENSEKEY);
    }

    void start() {
        if (!available() || client != null) return;
        client = BillingClient.newBuilder(app)
                .setListener(this::onPurchasesUpdated)
                .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
                .enableAutoServiceReconnection()
                .build();
        client.startConnection(new BillingClientStateListener() {
            @Override public void onBillingSetupFinished(BillingResult r) {
                if (r.getResponseCode() != BillingClient.BillingResponseCode.OK) {
                    Log.w(TAG, "billing not ready: " + r.getResponseCode() + " " + r.getDebugMessage());
                    return;
                }
                connected = true;
                queryProducts();
                checkOwned(false);
            }
            @Override public void onBillingServiceDisconnected() { connected = false; }
        });
    }

    void destroy() {
        if (client != null) try { client.endConnection(); } catch (Exception ignored) {}
        client = null;
    }

    private SharedPreferences prefs() { return app.getSharedPreferences(PREFS, Context.MODE_PRIVATE); }

    // ---------------------------------------------------------------- products

    private void queryProducts() {
        List<QueryProductDetailsParams.Product> list = new ArrayList<>();
        for (String id : PRODUCTS) list.add(QueryProductDetailsParams.Product.newBuilder()
                .setProductId(id).setProductType(BillingClient.ProductType.INAPP).build());
        client.queryProductDetailsAsync(QueryProductDetailsParams.newBuilder().setProductList(list).build(), (r, result) -> {
            if (r.getResponseCode() != BillingClient.BillingResponseCode.OK) {
                Log.w(TAG, "products not loaded: " + r.getResponseCode() + " " + r.getDebugMessage());
                return;
            }
            synchronized (details) {
                for (ProductDetails d : result.getProductDetailsList()) details.put(d.getProductId(), d);
            }
            Log.d(TAG, details.size() + " of " + PRODUCTS.size() + " products found in Play"
                    + (result.getUnfetchedProductList().isEmpty() ? "" : ", missing " + result.getUnfetchedProductList().size()));
            pushProducts();
        });
    }

    /** JSON list for the shop: id, Play's own price text (local currency, taxes as Play shows them), micros and currency. */
    String productsJson() {
        JSONArray a = new JSONArray();
        if (!available()) return a.toString();
        synchronized (details) {
            for (String id : PRODUCTS) {
                ProductDetails d = details.get(id);
                if (d == null) continue;
                ProductDetails.OneTimePurchaseOfferDetails o = d.getOneTimePurchaseOfferDetails();
                if (o == null) continue;
                try {
                    a.put(new JSONObject().put("id", id).put("price", o.getFormattedPrice())
                            .put("micros", o.getPriceAmountMicros()).put("currency", o.getPriceCurrencyCode())
                            .put("name", d.getName()));
                } catch (Exception ignored) {}
            }
        }
        return a.toString();
    }

    private void pushProducts() {
        host.js("window.slipkins&&slipkins.productsReady&&slipkins.productsReady(" + productsJson() + ")");
    }

    // ---------------------------------------------------------------- buying

    void buy(String id) {
        ProductDetails d;
        synchronized (details) { d = details.get(id); }
        if (!connected || d == null || !available()) {
            result(id, "failed", "not_ready");
            return;
        }
        ProductDetails.OneTimePurchaseOfferDetails o = d.getOneTimePurchaseOfferDetails();
        Events.log(app, "purchase_attempt", Events.of("product_id", id, "currency", o == null ? "" : o.getPriceCurrencyCode(),
                "price_micros", o == null ? 0 : o.getPriceAmountMicros()));
        buying = id;
        BillingFlowParams p = BillingFlowParams.newBuilder()
                .setProductDetailsParamsList(java.util.Collections.singletonList(
                        BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(d).build()))
                .build();
        BillingResult r = client.launchBillingFlow(host.activity(), p);
        if (r.getResponseCode() != BillingClient.BillingResponseCode.OK) {
            buying = null;
            result(id, r.getResponseCode() == BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED ? "owned" : "failed", "code_" + r.getResponseCode());
            if (r.getResponseCode() == BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED) checkOwned(true);
        }
    }

    private void onPurchasesUpdated(BillingResult r, List<Purchase> purchases) {
        int code = r.getResponseCode();
        String id = buying;
        buying = null;
        if (code == BillingClient.BillingResponseCode.OK && purchases != null) {
            for (Purchase p : purchases) handle(p, true);
        } else if (code == BillingClient.BillingResponseCode.USER_CANCELED) {
            if (id != null) result(id, "cancelled", "");
        } else if (code == BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED) {
            if (id != null) result(id, "owned", "");
            checkOwned(true);
        } else if (id != null) {
            result(id, "failed", "code_" + code);
        }
    }

    private void result(String id, String status, String detail) {
        Events.log(app, "purchase_result", Events.of("product_id", id, "status", status, "detail", detail));
        host.js("window.slipkins&&slipkins.purchaseDone&&slipkins.purchaseDone(" + JSONObject.quote(id) + "," + JSONObject.quote(status) + ",'')");
    }

    /** One purchase from Play, new or found at launch. */
    private void handle(Purchase p, boolean fresh) {
        if (p.getProducts().isEmpty()) return;
        String id = p.getProducts().get(0);
        if (p.getPurchaseState() == Purchase.PurchaseState.PENDING) {
            if (fresh) result(id, "pending", "");
            return;
        }
        if (p.getPurchaseState() != Purchase.PurchaseState.PURCHASED) return;
        if (!verified(p)) {
            Log.w(TAG, "purchase signature did not check out; nothing granted");
            if (fresh) result(id, "failed", "signature");
            return;
        }
        String token = p.getPurchaseToken();
        boolean kept = KEPT.contains(id);
        // An acknowledged kept product found at launch was granted long ago: only its ownership matters now.
        if (kept && p.isAcknowledged()) {
            if (fresh) result(id, "owned", "");
            return;
        }
        if (!granted(token)) addPending(id, token, p.getOrderId());
        host.purchased(id, true);
        deliver();
        if (kept) {
            client.acknowledgePurchase(AcknowledgePurchaseParams.newBuilder().setPurchaseToken(token).build(),
                    br -> Log.d(TAG, "acknowledged " + id + ": " + br.getResponseCode()));
        } else {
            client.consumeAsync(ConsumeParams.newBuilder().setPurchaseToken(token).build(),
                    (br, t) -> Log.d(TAG, "consumed " + id + ": " + br.getResponseCode()));
        }
        Events.log(app, "purchase_result", Events.of("product_id", id, "status", "granted", "detail", fresh ? "new" : "found_at_launch"));
    }

    /** Checks Play's signature with the licence key. Debug builds without the real key skip the check. */
    private boolean verified(Purchase p) {
        String key = BuildConfig.PLAY_LICENSEKEY;
        if (!Ads.set(key)) return BuildConfig.DEBUG;
        try {
            PublicKey pub = KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(Base64.decode(key.trim(), Base64.DEFAULT)));
            Signature s = Signature.getInstance("SHA1withRSA");
            s.initVerify(pub);
            s.update(p.getOriginalJson().getBytes("UTF-8"));
            return s.verify(Base64.decode(p.getSignature(), Base64.DEFAULT));
        } catch (Exception e) {
            Log.w(TAG, "signature check failed", e);
            return false;
        }
    }

    // ---------------------------------------------------------------- grants

    private JSONArray pending() {
        try { return new JSONArray(prefs().getString("pending", "[]")); } catch (Exception e) { return new JSONArray(); }
    }

    private boolean granted(String token) {
        if (prefs().getStringSet("granted", new HashSet<>()).contains(token)) return true;
        JSONArray a = pending();
        for (int i = 0; i < a.length(); i++) if (token.equals(a.optJSONObject(i).optString("token"))) return true;
        return false;
    }

    private void addPending(String id, String token, String order) {
        JSONArray a = pending();
        try { a.put(new JSONObject().put("id", id).put("token", token).put("order", order == null ? "" : order)); } catch (Exception ignored) {}
        prefs().edit().putString("pending", a.toString()).commit();
    }

    /** The game page has loaded and can take grants. */
    void gameReady() {
        gameReady = true;
        deliver();
        pushProducts();
    }

    /** Hands every grant the game has not confirmed yet to the game. */
    void deliver() {
        if (!gameReady) return;
        JSONArray a = pending();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            host.js("window.slipkins&&slipkins.purchaseDone&&slipkins.purchaseDone(" + JSONObject.quote(o.optString("id"))
                    + ",'granted'," + JSONObject.quote(o.optString("token")) + ")");
        }
    }

    /** The game saved the items for this purchase. */
    void grantDone(String token) {
        JSONArray a = pending(), keep = new JSONArray();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && !token.equals(o.optString("token"))) keep.put(o);
        }
        Set<String> g = new HashSet<>(prefs().getStringSet("granted", new HashSet<>()));
        g.add(token);
        prefs().edit().putString("pending", keep.toString()).putStringSet("granted", g).commit();
    }

    // ---------------------------------------------------------------- restore

    /** Asks Play what the player owns: kept products go to the game as slipkins.owned([...]); unfinished purchases are granted. */
    void checkOwned(boolean tellGame) {
        if (client == null || !connected) {
            if (tellGame) host.js("window.slipkins&&slipkins.owned&&slipkins.owned(null)");
            return;
        }
        client.queryPurchasesAsync(QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.INAPP).build(), (r, list) -> {
            JSONArray owned = new JSONArray();
            if (r.getResponseCode() == BillingClient.BillingResponseCode.OK) {
                for (Purchase p : list) {
                    if (p.getPurchaseState() != Purchase.PurchaseState.PURCHASED || p.getProducts().isEmpty()) continue;
                    String id = p.getProducts().get(0);
                    if (KEPT.contains(id) && verified(p)) { owned.put(id); host.purchased(id, false); }
                    if (!p.isAcknowledged()) handle(p, false);
                }
            }
            Events.log(app, "restore_purchases", Events.of("owned", owned.length(), "asked", tellGame ? 1 : 0, "code", r.getResponseCode()));
            host.js("window.slipkins&&slipkins.owned&&slipkins.owned(" + (r.getResponseCode() == BillingClient.BillingResponseCode.OK ? owned.toString() : "null") + ")");
        });
    }
}
