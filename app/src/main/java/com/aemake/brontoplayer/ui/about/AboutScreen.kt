package com.aemake.brontoplayer.ui.about

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Language
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aemake.brontoplayer.BuildConfig
import com.aemake.brontoplayer.R
import com.aemake.brontoplayer.billing.DonationEvent
import com.aemake.brontoplayer.billing.DonationProductUi
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** Narrowest price column; short prices such as "$5" and "$30" share it. */
private val MinPriceColumnWidth = 72.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(
    onBack: () -> Unit,
    viewModel: AboutViewModel = viewModel(factory = AboutViewModel.factory()),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    val websiteUrl = stringResource(R.string.about_website_url)
    val githubUrl = stringResource(R.string.about_github_url)
    val websiteFailed = stringResource(R.string.about_website_failed)
    val snackbarHostState = remember { SnackbarHostState() }

    val thanksMessage = stringResource(R.string.donate_thanks)
    val pendingMessage = stringResource(R.string.donate_pending)
    val unavailableMessage = stringResource(R.string.donate_unavailable)
    // Tied to composition rather than the activity lifecycle: Play's purchase dialog can stop the
    // activity, and the billing connection has to outlast it to receive the result.
    DisposableEffect(viewModel) {
        viewModel.onScreenEntered()
        onDispose { viewModel.onScreenLeft() }
    }
    LaunchedEffect(viewModel) {
        viewModel.events.collectLatest { event ->
            val message = when (event) {
                DonationEvent.ThankYou -> thanksMessage
                DonationEvent.Pending -> pendingMessage
                DonationEvent.Unavailable -> unavailableMessage
            }
            snackbarHostState.replaceSnackbar(message)
        }
    }

    // Open an external link, degrading to a snackbar if the device has no browser to handle it
    // (mirrors how the donation flow degrades instead of crashing).
    val openUrl: (String) -> Unit = { url ->
        try {
            uriHandler.openUri(url)
        } catch (_: IllegalArgumentException) {
            scope.launch { snackbarHostState.replaceSnackbar(websiteFailed) }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.about_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier
                    .widthIn(max = 640.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                AppHeader()
                Spacer(Modifier.height(24.dp))
                AboutCard(
                    onVisitWebsite = { openUrl(websiteUrl) },
                    onViewSource = { openUrl(githubUrl) },
                )
                Spacer(Modifier.height(28.dp))
                DonateSection(
                    products = state.products,
                    onDonate = { product ->
                        activity?.let { viewModel.donate(it, product.tier) }
                    },
                )
            }
        }
    }
}

@Composable
private fun AppHeader() {
    Spacer(Modifier.height(8.dp))
    Box(
        modifier = Modifier
            .size(96.dp)
            .clip(CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        // Brand brown plate behind the launcher foreground, matching the app icon.
        Surface(color = colorResource(R.color.bronto_icon_background), modifier = Modifier.fillMaxSize()) {}
        Image(
            painter = painterResource(R.drawable.ic_launcher_foreground),
            contentDescription = null,
            modifier = Modifier.size(96.dp),
        )
    }
    Spacer(Modifier.height(12.dp))
    Text(
        text = stringResource(R.string.app_name),
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.Bold,
    )
    Text(
        text = stringResource(R.string.about_version, BuildConfig.VERSION_NAME),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(6.dp))
    Text(
        text = stringResource(R.string.about_tagline),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun AboutCard(onVisitWebsite: () -> Unit, onViewSource: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(20.dp)) {
            Text(
                text = stringResource(R.string.about_open_source),
                style = MaterialTheme.typography.bodyLarge,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.about_license),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = stringResource(R.string.about_made_by),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            FilledTonalButton(onClick = onViewSource, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.Code, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(8.dp))
                Text(stringResource(R.string.about_github))
            }
            Spacer(Modifier.height(8.dp))
            FilledTonalButton(onClick = onVisitWebsite, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.Language, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(8.dp))
                Text(stringResource(R.string.about_website))
            }
        }
    }
}

@Composable
private fun DonateSection(
    products: List<DonationProductUi>,
    onDonate: (DonationProductUi) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Icon(
            Icons.Filled.Favorite,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.size(8.dp))
        Text(
            text = stringResource(R.string.donate_title),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
    }
    Spacer(Modifier.height(8.dp))
    Text(
        text = stringResource(R.string.donate_blurb),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(16.dp))
    val priceStyle = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
    val priceColumnWidth = rememberPriceColumnWidth(products, priceStyle)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
        products.forEach { product ->
            DonateRow(
                product = product,
                priceStyle = priceStyle,
                priceColumnWidth = priceColumnWidth,
                onClick = { onDonate(product) },
            )
        }
    }
    Spacer(Modifier.height(12.dp))
    Text(
        text = stringResource(R.string.donate_secure_note),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
    )
}

/** Width that fits the widest price, shared by every row so their descriptions line up. */
@Composable
private fun rememberPriceColumnWidth(products: List<DonationProductUi>, style: TextStyle): Dp {
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(products, style, textMeasurer, density) {
        val widestPx = products.maxOfOrNull {
            textMeasurer.measure(text = it.priceLabel, style = style, softWrap = false, maxLines = 1).size.width
        } ?: 0
        with(density) { widestPx.toDp() }.coerceAtLeast(MinPriceColumnWidth)
    }
}

@Composable
private fun DonateRow(
    product: DonationProductUi,
    priceStyle: TextStyle,
    priceColumnWidth: Dp,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Text(
                text = product.priceLabel,
                style = priceStyle,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.widthIn(min = priceColumnWidth),
            )
            Spacer(Modifier.size(16.dp))
            Text(
                text = stringResource(product.tier.descriptionRes),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
            )
            // Decorative call-to-action — the whole row (the Surface above) is the single,
            // accessibility-friendly click target, so this carries no onClick of its own.
            Surface(
                color = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                shape = RoundedCornerShape(50),
            ) {
                Text(
                    text = stringResource(R.string.donate_action),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
                )
            }
        }
    }
}

/** Shows [message] in place of any visible snackbar, so repeated taps don't queue up messages. */
private suspend fun SnackbarHostState.replaceSnackbar(message: String) {
    currentSnackbarData?.dismiss()
    showSnackbar(message)
}
