package com.pauselet.pauselet

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.google.android.play.core.review.ReviewManagerFactory
import com.pauselet.pauselet.delivery.Permissions
import com.pauselet.pauselet.ui.PauseletTheme
import com.pauselet.pauselet.ui.RootScreen
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** The app's everyday screens. */
class MainActivity : ComponentActivity() {
    private val model by lazy { PauseletApp.model(this) }

    private val askForNotifications =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            Permissions.rememberAsked(this)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { PauseletTheme { RootScreen(model, PauseletApp.of(this).speech) } }

        // Asked for once, on the first launch, as on the iPhone. After that it
        // is in Settings.
        if (savedInstanceState == null &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            Permissions.canAskForNotifications(this)
        ) {
            askForNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        lifecycleScope.launch {
            model.surfaces.map { it.ratingRequests }.distinctUntilChanged().drop(1)
                .collect { requestReview() }
        }
    }

    override fun onStart() {
        super.onStart()
        model.screenAppeared(AppModel.Screen.MAIN)
    }

    override fun onStop() {
        model.screenDisappeared(AppModel.Screen.MAIN)
        super.onStop()
    }

    /**
     * Google Play's own rating sheet. It may show nothing: Play limits how
     * often anyone sees it, and never says whether it appeared.
     */
    private fun requestReview() {
        val manager = ReviewManagerFactory.create(this)
        manager.requestReviewFlow().addOnSuccessListener { info ->
            if (!isFinishing && !isDestroyed) manager.launchReviewFlow(this, info)
        }
    }
}
