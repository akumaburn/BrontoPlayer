package com.aemake.brontoplayer.billing

import android.util.Log
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.ConsumeParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import kotlinx.coroutines.CompletableDeferred

/*
 * Suspending forms of the asynchronous billing calls. The client answers on its own worker threads,
 * and may answer twice when a call times out; completing a deferred is thread-safe and keeps only
 * the first answer, and the caller resumes on its own dispatcher.
 */

private const val TAG = "BillingClientCalls"

internal val BillingResult.isOk: Boolean
    get() = responseCode == BillingClient.BillingResponseCode.OK

/** Play's details for every [DonationTier] it can sell, keyed by product id; null if the query failed. */
internal suspend fun BillingClient.queryTipDetails(): Map<String, ProductDetails>? {
    val params = QueryProductDetailsParams.newBuilder()
        .setProductList(
            DonationTier.entries.map { tier ->
                QueryProductDetailsParams.Product.newBuilder()
                    .setProductId(tier.productId)
                    .setProductType(BillingClient.ProductType.INAPP)
                    .build()
            },
        )
        .build()
    val response = CompletableDeferred<Pair<BillingResult, List<ProductDetails>>>()
    queryProductDetailsAsync(params) { result, details ->
        response.complete(result to details.productDetailsList)
    }
    val (result, details) = response.await()
    return if (result.succeeded("Product query")) details.associateBy { it.productId } else null
}

/** Tips that are owned (paid or pending) and not yet consumed; null if the query failed. */
internal suspend fun BillingClient.queryOutstandingTips(): List<Purchase>? {
    val params = QueryPurchasesParams.newBuilder()
        .setProductType(BillingClient.ProductType.INAPP)
        .build()
    val response = CompletableDeferred<Pair<BillingResult, List<Purchase>>>()
    queryPurchasesAsync(params) { result, purchases ->
        response.complete(result to purchases)
    }
    val (result, purchases) = response.await()
    return if (result.succeeded("Purchase query")) purchases else null
}

/** Consumes the tip identified by [purchaseToken]; false if Play did not confirm it. */
internal suspend fun BillingClient.consumeTip(purchaseToken: String): Boolean {
    val params = ConsumeParams.newBuilder()
        .setPurchaseToken(purchaseToken)
        .build()
    val response = CompletableDeferred<BillingResult>()
    consumeAsync(params) { result, _ ->
        response.complete(result)
    }
    return response.await().succeeded("Consume")
}

private fun BillingResult.succeeded(operation: String): Boolean {
    if (!isOk) Log.w(TAG, "$operation failed: $responseCode $debugMessage")
    return isOk
}
