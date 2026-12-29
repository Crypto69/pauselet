package com.pauselet.pauselet

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import com.google.android.play.core.review.ReviewInfo
import com.google.android.play.core.review.ReviewManagerFactory
import com.pauselet.pauselet.delivery.Permissions
import com.pauselet.pauselet.ui.PauseletTheme
import com.pauselet.pauselet.ui.RootScreen
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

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
    }

    override fun onStart() {
        super.onStart()
        model.requestRating = ratingSheet
        model.screenAppeared(AppModel.Screen.MAIN)
    }

    override fun onStop() {
        if (model.requestRating === ratingSheet) model.requestRating = null
        // Turning the phone is not leaving.
        if (!isChangingConfigurations) model.screenDisappeared(AppModel.Screen.MAIN)
        super.onStop()
    }

    /**
     * Google Play's own rating sheet. It may show nothing: Play limits how
     * often anyone sees it, and never says whether it appeared. It does say when
     * it could not be reached, as with no connection.
     */
    private val ratingSheet: suspend () -> Boolean = {
        val manager = ReviewManagerFactory.create(this)
        val info = suspendCancellableCoroutine<ReviewInfo?> { waiting ->
            manager.requestReviewFlow().addOnCompleteListener { task ->
                waiting.resume(if (task.isSuccessful) task.result else null)
            }
        }
        val isInFront = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        if (info != null && isInFront) manager.launchReviewFlow(this, info)
        info != null && isInFront
    }
}
