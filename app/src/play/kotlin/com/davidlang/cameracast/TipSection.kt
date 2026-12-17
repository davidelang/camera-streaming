package com.davidlang.cameracast

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.ConsumeParams
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import com.google.android.material.button.MaterialButton
import java.util.concurrent.atomic.AtomicInteger

/**
 * Google Play build: optional Play Billing tips on About (DESIGN F32). The product IDs are the
 * ones David's other apps use. Prices come from Play. Billing connects only when the person taps
 * Tip, or at a later launch only to finish a tip that was started and not finished. Every tip is
 * consumed, so it can be given again.
 */
internal class TipSection(private val activity: AppCompatActivity) {
    private val items: LinearLayout = activity.findViewById(R.id.tip_items)
    private val status: TextView = activity.findViewById(R.id.tip_status)
    private var client: BillingClient? = null
    private var destroyed = false

    init {
        activity.findViewById<View>(R.id.tip_section).visibility = View.VISIBLE
        showTipButton()
    }

    fun destroy() {
        destroyed = true
        try {
            client?.endConnection()
        } catch (_: Throwable) {
        }
        client = null
    }

    private fun onUi(block: () -> Unit) {
        activity.runOnUiThread {
            if (!destroyed && !activity.isDestroyed) block()
        }
    }

    private fun addChoice(label: String, onClick: () -> Unit) {
        val button = activity.layoutInflater.inflate(R.layout.tip_choice, items, false) as MaterialButton
        button.text = label
        button.setOnClickListener { onClick() }
        items.addView(button)
    }

    private fun showTipButton() {
        items.removeAllViews()
        addChoice(TipText.tip()) { connect() }
    }

    private fun showStatus(text: String?) {
        status.text = text.orEmpty()
        status.visibility = if (text == null) View.GONE else View.VISIBLE
    }

    private fun showUnavailable() {
        showTipButton()
        showStatus(TipText.unavailable())
    }

    private fun connect() {
        val current = client
        if (current != null && current.isReady) {
            queryTiers(current)
            return
        }
        try {
            current?.endConnection()
        } catch (_: Throwable) {
        }
        client = null
        showStatus(null)
        val app = activity.applicationContext
        val built = try {
            newClient(app) { result, purchases -> onPurchasesUpdated(result, purchases) }
        } catch (_: Throwable) {
            showUnavailable()
            return
        }
        client = built
        try {
            built.startConnection(object : BillingClientStateListener {
                override fun onBillingSetupFinished(result: BillingResult) {
                    if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                        queryTiers(built)
                        finishOwned(app, built) {}
                    } else {
                        onUi { showUnavailable() }
                    }
                }

                override fun onBillingServiceDisconnected() {
                    onUi { if (client === built) client = null }
                }
            })
        } catch (_: Throwable) {
            client = null
            showUnavailable()
        }
    }

    private fun queryTiers(billing: BillingClient) {
        val products = TIP_IDS.map { id ->
            QueryProductDetailsParams.Product.newBuilder()
                .setProductId(id)
                .setProductType(BillingClient.ProductType.INAPP)
                .build()
        }
        val params = QueryProductDetailsParams.newBuilder().setProductList(products).build()
        billing.queryProductDetailsAsync(params) { result, queryResult ->
            val details = queryResult.productDetailsList.orEmpty()
                .filter { it.productId in TIP_IDS }
                .sortedBy { TIP_IDS.indexOf(it.productId) }
            onUi {
                if (result.responseCode != BillingClient.BillingResponseCode.OK || details.isEmpty()) {
                    showUnavailable()
                } else {
                    showTiers(details)
                }
            }
        }
    }

    private fun showTiers(details: List<ProductDetails>) {
        items.removeAllViews()
        showStatus(null)
        for (item in details) addChoice(priceOf(item)) { launch(item) }
    }

    private fun priceOf(item: ProductDetails): String =
        item.oneTimePurchaseOfferDetailsList?.firstOrNull()?.formattedPrice
            ?: item.oneTimePurchaseOfferDetails?.formattedPrice
            ?: item.name.ifBlank { item.productId }

    private fun launch(item: ProductDetails) {
        val billing = client
        if (billing == null || !billing.isReady) {
            connect()
            return
        }
        val offer = item.oneTimePurchaseOfferDetailsList?.firstOrNull()?.offerToken
            ?: item.oneTimePurchaseOfferDetails?.offerToken
        val product = BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(item)
        if (!offer.isNullOrBlank()) product.setOfferToken(offer)
        val flow = BillingFlowParams.newBuilder().setProductDetailsParamsList(listOf(product.build())).build()
        val app = activity.applicationContext
        markStarted(app)
        val result = try {
            billing.launchBillingFlow(activity, flow)
        } catch (_: Throwable) {
            null
        }
        when (result?.responseCode) {
            BillingClient.BillingResponseCode.OK -> Unit
            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> finishOwned(app, billing) {}
            else -> {
                clearStarted(app)
                showStatus(TipText.unavailable())
            }
        }
    }

    private fun onPurchasesUpdated(result: BillingResult, purchases: List<Purchase>?) {
        val app = activity.applicationContext
        val billing = client
        when (result.responseCode) {
            BillingClient.BillingResponseCode.OK -> {
                val list = purchases.orEmpty()
                if (list.any { it.purchaseState == Purchase.PurchaseState.PURCHASED }) {
                    onUi {
                        showTipButton()
                        showStatus(TipText.thanks())
                    }
                    if (billing != null) finishOwned(app, billing) {}
                } else if (list.any { it.purchaseState == Purchase.PurchaseState.PENDING }) {
                    onUi { showStatus(TipText.pending()) }
                }
            }
            BillingClient.BillingResponseCode.USER_CANCELED,
            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED,
            -> if (billing != null) finishOwned(app, billing) {}
            else -> onUi { showStatus(TipText.unavailable()) }
        }
    }

    companion object {
        private val TIP_IDS = listOf("tip_small", "tip_medium", "tip_large")
        private const val PREFS = "tips"
        private const val STARTED = "started"

        /** App start: connects to Google Play only when a tip was started and not finished. */
        fun finishStartedTip(context: Context) {
            val app = context.applicationContext
            if (!app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(STARTED, false)) return
            val billing = try {
                newClient(app) { _, _ -> }
            } catch (_: Throwable) {
                return
            }
            val end = {
                try {
                    billing.endConnection()
                } catch (_: Throwable) {
                }
            }
            try {
                billing.startConnection(object : BillingClientStateListener {
                    override fun onBillingSetupFinished(result: BillingResult) {
                        if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                            finishOwned(app, billing) { end() }
                        } else {
                            end()
                        }
                    }

                    override fun onBillingServiceDisconnected() = Unit
                })
            } catch (_: Throwable) {
                end()
            }
        }

        private fun newClient(context: Context, listener: (BillingResult, List<Purchase>?) -> Unit): BillingClient =
            BillingClient.newBuilder(context)
                .setListener { result, purchases -> listener(result, purchases) }
                .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
                .build()

        private fun markStarted(app: Context) {
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(STARTED, true).apply()
        }

        private fun clearStarted(app: Context) {
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(STARTED).apply()
        }

        /**
         * Consumes every purchased tip, so it can be given again. The started mark is cleared once
         * nothing is purchased-but-unconsumed or pending.
         */
        private fun finishOwned(app: Context, billing: BillingClient, done: () -> Unit) {
            val params = QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.INAPP).build()
            billing.queryPurchasesAsync(params) { result, purchases ->
                if (result.responseCode != BillingClient.BillingResponseCode.OK) {
                    done()
                } else {
                    val tips = purchases.filter { purchase -> purchase.products.any { it in TIP_IDS } }
                    val bought = tips.filter { it.purchaseState == Purchase.PurchaseState.PURCHASED }
                    val waiting = tips.any { it.purchaseState == Purchase.PurchaseState.PENDING }
                    if (bought.isEmpty()) {
                        if (!waiting) clearStarted(app)
                        done()
                    } else {
                        val left = AtomicInteger(bought.size)
                        var allConsumed = true
                        for (purchase in bought) {
                            val consume = ConsumeParams.newBuilder().setPurchaseToken(purchase.purchaseToken).build()
                            billing.consumeAsync(consume) { consumed, _ ->
                                synchronized(left) {
                                    if (consumed.responseCode != BillingClient.BillingResponseCode.OK) allConsumed = false
                                }
                                if (left.decrementAndGet() == 0) {
                                    if (synchronized(left) { allConsumed } && !waiting) clearStarted(app)
                                    done()
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
