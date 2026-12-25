package com.aemake.brontoplayer.billing

import android.app.Activity
import android.content.Context
import android.util.Log
import androidx.annotation.MainThread
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Thin wrapper around the Google Play Billing client for the optional donation tips.
 *
 * Design notes:
 * - The three tiers are **consumable** one-time products. A completed purchase grants nothing; it is
 *   consumed immediately so the user can tip again. Play refunds tips left unconsumed for three
 *   days, so [reconcileOutstanding] also picks up tips that completed while nobody was listening.
 * - All mutable state is confined to the main thread. The billing client answers most calls on its
 *   own worker threads, so every answer is handed back to [scope] before any state is touched.
 * - The connection is reference counted. The About screen holds it between [start] and [stop], an
 *   open purchase dialog holds it until its result arrives, and each piece of work holds it until
 *   Play has answered. It closes when the last hold is released.
 * - Everything degrades gracefully: on a build that can't reach Play billing (e.g. sideloaded, or
 *   before the products are configured in the Play Console) the buttons keep their fallback prices
 *   and a tap surfaces [DonationEvent.Unavailable] instead of crashing.
 */
class BillingManager(context: Context) {

    /** A billing client and the outcome of its setup, which completes with false if it is unusable. */
    private class Connection(val client: BillingClient) {
        val setup = CompletableDeferred<Boolean>()
    }

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(DonationState())
    val state: StateFlow<DonationState> = _state.asStateFlow()

    private val _events = Channel<DonationEvent>(Channel.CONFLATED)

    /**
     * One-shot outcomes for a single collector. The latest one is kept until it is collected, so a
     * tip consumed while the About screen is closed is still acknowledged when it next opens.
     */
    val events: Flow<DonationEvent> = _events.receiveAsFlow()

    private var connection: Connection? = null
    private var holds = 0

    /** Whether an open purchase dialog currently accounts for one of the [holds]. */
    private var purchaseFlowHeld = false

    /** The tap being turned into a purchase dialog, if Play still has to be asked for its details. */
    private var purchaseRequest: Job? = null

    /** Resolved Play product details, keyed by product id — needed to launch the purchase flow. */
    private var productDetailsById: Map<String, ProductDetails> = emptyMap()

    /**
     * Tokens of tips that are consumed or being consumed. The same tip can be reported by both the
     * purchase listener and a purchase query; this gives it one consume call and one thank-you.
     */
    private var settledTokens: Set<String> = emptySet()

    /**
     * The single place purchase outcomes are mapped to events. Play reports every launch here,
     * including launches that fail before a dialog is shown.
     */
    private val purchasesListener = PurchasesUpdatedListener { result, purchases ->
        scope.launch {
            try {
                onPurchaseResult(result, purchases.orEmpty())
            } finally {
                releasePurchaseFlow()
            }
        }
    }

    /** Holds the connection open and refreshes prices. Pair every call with one [stop]. */
    @MainThread
    fun start() {
        holds++
        scope.launch { withConnection { refreshProducts(it) } }
        reconcileOutstanding()
    }

    /** Releases the hold taken by [start] and drops a tap that has not reached Play's dialog yet. */
    @MainThread
    fun stop() {
        purchaseRequest?.cancel()
        purchaseRequest = null
        release()
    }

    /**
     * Consumes tips that completed outside a live purchase, such as a pending payment that has since
     * cleared or a tip whose consume call failed. Cheap enough to call on every foreground; when
     * Play is unavailable it only logs, and the tips are picked up by a later call.
     */
    @MainThread
    fun reconcileOutstanding() {
        scope.launch { withConnection { consumeOutstanding(it) } }
    }

    /**
     * Opens the Play purchase dialog for [tier], first connecting and resolving its product details
     * if needed. Reports [DonationEvent.Unavailable] if Play can't be asked to sell it.
     */
    @MainThread
    fun purchase(activity: Activity, tier: DonationTier) {
        purchaseRequest?.cancel()
        purchaseRequest = scope.launch {
            val requested = withConnection { client ->
                val details = productDetailsById[tier.productId]
                    ?: refreshProducts(client)?.get(tier.productId)
                if (details != null) launchPurchaseFlow(client, activity, details)
                details != null
            }
            if (requested != true) emit(DonationEvent.Unavailable)
        }
    }

    private fun launchPurchaseFlow(client: BillingClient, activity: Activity, details: ProductDetails) {
        val productParams = BillingFlowParams.ProductDetailsParams.newBuilder()
            .setProductDetails(details)
            .build()
        val flowParams = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(listOf(productParams))
            .build()
        holdPurchaseFlow()
        val result = client.launchBillingFlow(activity, flowParams)
        if (!result.isOk) {
            // The user-facing outcome comes from purchasesListener, which receives this result too.
            Log.w(TAG, "Purchase dialog not opened: ${result.responseCode} ${result.debugMessage}")
        }
    }

    private suspend fun onPurchaseResult(result: BillingResult, purchases: List<Purchase>) {
        when (result.responseCode) {
            BillingClient.BillingResponseCode.OK -> {
                if (purchases.any { it.isPending }) emit(DonationEvent.Pending)
                withConnection { consumeCompleted(it, purchases) }
            }
            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED ->
                recoverOwnedTip()
            BillingClient.BillingResponseCode.USER_CANCELED ->
                Unit // Silent — the user simply backed out.
            else -> {
                Log.w(TAG, "Purchase failed: ${result.responseCode} ${result.debugMessage}")
                emit(DonationEvent.Unavailable)
            }
        }
    }

    /**
     * Clears the earlier tip that is blocking a new one. A tip consumed here is thanked for by
     * [consume]; otherwise the user is told why the tap had no effect.
     */
    private suspend fun recoverOwnedTip() {
        val remaining = withConnection { consumeOutstanding(it) }
        when {
            remaining == null -> emit(DonationEvent.Unavailable)
            remaining.any { it.isPending } -> emit(DonationEvent.Pending)
            remaining.isNotEmpty() -> emit(DonationEvent.Unavailable)
        }
    }

    /** Consumes every completed tip Play knows of. Returns those left over, or null if unknown. */
    private suspend fun consumeOutstanding(client: BillingClient): List<Purchase>? =
        client.queryOutstandingTips()?.let { consumeCompleted(client, it) }

    /** Consumes the completed tips among [purchases] and returns the ones that remain outstanding. */
    private suspend fun consumeCompleted(client: BillingClient, purchases: List<Purchase>): List<Purchase> =
        purchases.filterNot { it.isCompleted && consume(client, it.purchaseToken) }

    private suspend fun consume(client: BillingClient, token: String): Boolean {
        if (token in settledTokens) return true
        settledTokens = settledTokens + token
        val consumed = client.consumeTip(token)
        if (consumed) {
            emit(DonationEvent.ThankYou)
        } else {
            settledTokens = settledTokens - token
        }
        return consumed
    }

    /** Fetches product details and publishes their prices. Returns null if Play didn't answer. */
    private suspend fun refreshProducts(client: BillingClient): Map<String, ProductDetails>? {
        val detailsById = client.queryTipDetails() ?: return null
        productDetailsById = detailsById
        _state.update { current ->
            current.copy(products = DonationTier.entries.map { it.toUi(detailsById[it.productId]) })
        }
        return detailsById
    }

    /**
     * Runs [block] on a connected client, keeping the connection open until it returns. Returns null
     * without running it if Play can't be reached; the failed client is discarded so that the next
     * call starts from a fresh one.
     */
    private suspend fun <T> withConnection(block: suspend (BillingClient) -> T): T? {
        holds++
        try {
            val current = connection ?: openConnection()
            val connected = withTimeoutOrNull(SETUP_TIMEOUT_MS) { current.setup.await() } == true
            if (!connected) {
                if (connection === current) closeConnection()
                return null
            }
            return block(current.client)
        } finally {
            release()
        }
    }

    private fun openConnection(): Connection {
        val client = BillingClient.newBuilder(appContext)
            .setListener(purchasesListener)
            .enablePendingPurchases(
                PendingPurchasesParams.newBuilder().enableOneTimeProducts().build(),
            )
            .enableAutoServiceReconnection()
            .build()
        val opened = Connection(client)
        connection = opened
        try {
            client.startConnection(SetupListener(opened.setup))
        } catch (e: SecurityException) {
            Log.w(TAG, "Not allowed to bind to the billing service", e)
            opened.setup.complete(false)
        }
        return opened
    }

    private fun closeConnection() {
        val closing = connection ?: return
        connection = null
        productDetailsById = emptyMap()
        closing.setup.complete(false)
        closing.client.endConnection()
    }

    private fun release() {
        holds = (holds - 1).coerceAtLeast(0)
        if (holds == 0) closeConnection()
    }

    private fun holdPurchaseFlow() {
        if (purchaseFlowHeld) return
        purchaseFlowHeld = true
        holds++
    }

    private fun releasePurchaseFlow() {
        if (!purchaseFlowHeld) return
        purchaseFlowHeld = false
        release()
    }

    private fun emit(event: DonationEvent) {
        // A conflated channel that is never closed accepts every send.
        _events.trySend(event)
    }

    /** Reports the first setup outcome; may be called on any thread. */
    private class SetupListener(private val setup: CompletableDeferred<Boolean>) : BillingClientStateListener {
        override fun onBillingSetupFinished(result: BillingResult) {
            if (!result.isOk) {
                Log.w(TAG, "Billing setup failed: ${result.responseCode} ${result.debugMessage}")
            }
            setup.complete(result.isOk)
        }

        override fun onBillingServiceDisconnected() {
            // enableAutoServiceReconnection() makes the next API call reconnect.
            Log.i(TAG, "Billing service disconnected")
        }
    }

    private companion object {
        const val TAG = "BillingManager"
        const val SETUP_TIMEOUT_MS = 15_000L
    }
}

private val Purchase.isCompleted: Boolean
    get() = purchaseState == Purchase.PurchaseState.PURCHASED

private val Purchase.isPending: Boolean
    get() = purchaseState == Purchase.PurchaseState.PENDING

private fun DonationTier.toUi(details: ProductDetails?) = DonationProductUi(
    tier = this,
    priceLabel = details?.oneTimePurchaseOfferDetails?.formattedPrice ?: fallbackPrice,
)
