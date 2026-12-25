package com.aemake.brontoplayer.ui.about

import android.app.Activity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.aemake.brontoplayer.billing.BillingManager
import com.aemake.brontoplayer.billing.DonationEvent
import com.aemake.brontoplayer.billing.DonationState
import com.aemake.brontoplayer.billing.DonationTier
import com.aemake.brontoplayer.di.ServiceLocator
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Exposes the donation state to the About screen and forwards purchase requests. This view model is
 * scoped to the activity and outlives the screen, so the screen itself brackets its time in
 * composition with [onScreenEntered] and [onScreenLeft] to hold and release the billing connection.
 */
class AboutViewModel(private val billing: BillingManager) : ViewModel() {

    val state: StateFlow<DonationState> = billing.state
    val events: Flow<DonationEvent> = billing.events

    fun onScreenEntered() = billing.start()

    fun onScreenLeft() = billing.stop()

    fun donate(activity: Activity, tier: DonationTier) = billing.purchase(activity, tier)

    companion object {
        fun factory() = viewModelFactory {
            initializer { AboutViewModel(ServiceLocator.billingManager) }
        }
    }
}
