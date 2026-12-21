package com.skippy.adskipper.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.format.DateUtils
import android.view.View
import android.view.accessibility.AccessibilityManager
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.skippy.adskipper.BuildConfig
import com.skippy.adskipper.R
import com.skippy.adskipper.data.SkippyPreferences
import com.skippy.adskipper.databinding.ActivityMainBinding
import com.skippy.adskipper.service.YouTubeAdSkipAccessibilityService

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var preferences: SkippyPreferences

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        runOnUiThread { renderState() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        preferences = SkippyPreferences(this)
        setupControls()
        renderState()
    }

    override fun onStart() {
        super.onStart()
        preferences.registerListener(prefsListener)
    }

    override fun onResume() {
        super.onResume()
        renderState()
    }

    override fun onStop() {
        preferences.unregisterListener(prefsListener)
        super.onStop()
    }

    private fun setupControls() {
        binding.btnEnableAccessibility.setOnClickListener {
            openAccessibilitySettings()
        }

        binding.btnOpenAppInfo.setOnClickListener {
            openAppInfoSettings()
        }

        binding.switchAutoSkip.setOnCheckedChangeListener { _, isChecked ->
            if (preferences.isAutoSkipEnabled != isChecked) {
                preferences.isAutoSkipEnabled = isChecked
                renderState()
            }
        }

        binding.switchMuteAds.setOnCheckedChangeListener { _, isChecked ->
            if (preferences.isMuteDuringAdsEnabled != isChecked) {
                preferences.isMuteDuringAdsEnabled = isChecked
            }
        }

        binding.btnResetStats.setOnClickListener {
            preferences.resetStats()
            renderState()
        }

        binding.txtVersion.text = getString(R.string.version_footer, BuildConfig.VERSION_NAME)
    }

    private fun renderState() {
        val serviceEnabled = isAccessibilityServiceEnabled()
        val autoSkipEnabled = preferences.isAutoSkipEnabled
        val muteAdsEnabled = preferences.isMuteDuringAdsEnabled
        val skippedCount = preferences.adsSkippedCount
        val lastSkipMs = preferences.lastSkipTimestampMs

        // Sync switches without fighting user interaction
        if (binding.switchAutoSkip.isChecked != autoSkipEnabled) {
            binding.switchAutoSkip.isChecked = autoSkipEnabled
        }
        if (binding.switchMuteAds.isChecked != muteAdsEnabled) {
            binding.switchMuteAds.isChecked = muteAdsEnabled
        }

        // Status card
        when {
            !serviceEnabled -> {
                binding.cardStatus.setCardBackgroundColor(
                    ContextCompat.getColor(this, R.color.status_setup_bg)
                )
                binding.imgStatusIcon.setImageResource(R.drawable.ic_open_settings)
                binding.imgStatusIcon.setColorFilter(
                    ContextCompat.getColor(this, R.color.status_setup_accent)
                )
                binding.txtStatusTitle.text = getString(R.string.status_setup_title)
                binding.txtStatusTitle.setTextColor(
                    ContextCompat.getColor(this, R.color.status_setup_accent)
                )
                binding.txtStatusSubtitle.text = getString(R.string.status_setup_subtitle)
                binding.layoutSetupActions.visibility = View.VISIBLE
                binding.txtRestrictedHint.visibility =
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) View.VISIBLE else View.GONE
                binding.btnOpenAppInfo.visibility =
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) View.VISIBLE else View.GONE
            }

            autoSkipEnabled -> {
                binding.cardStatus.setCardBackgroundColor(
                    ContextCompat.getColor(this, R.color.status_active_bg)
                )
                binding.imgStatusIcon.setImageResource(R.drawable.ic_shield_check)
                binding.imgStatusIcon.setColorFilter(
                    ContextCompat.getColor(this, R.color.status_active_accent)
                )
                binding.txtStatusTitle.text = getString(R.string.status_active_title)
                binding.txtStatusTitle.setTextColor(
                    ContextCompat.getColor(this, R.color.status_active_accent)
                )
                binding.txtStatusSubtitle.text = getString(R.string.status_active_subtitle)
                binding.layoutSetupActions.visibility = View.GONE
            }

            else -> {
                binding.cardStatus.setCardBackgroundColor(
                    ContextCompat.getColor(this, R.color.status_paused_bg)
                )
                binding.imgStatusIcon.setImageResource(R.drawable.ic_skip_next)
                binding.imgStatusIcon.setColorFilter(
                    ContextCompat.getColor(this, R.color.status_paused_accent)
                )
                binding.txtStatusTitle.text = getString(R.string.status_paused_title)
                binding.txtStatusTitle.setTextColor(
                    ContextCompat.getColor(this, R.color.status_paused_accent)
                )
                binding.txtStatusSubtitle.text = getString(R.string.status_paused_subtitle)
                binding.layoutSetupActions.visibility = View.GONE
            }
        }

        // Stats card
        binding.txtSkippedCount.text = skippedCount.toString()
        binding.btnResetStats.isEnabled = skippedCount > 0
        binding.btnResetStats.alpha = if (skippedCount > 0) 1f else 0.4f

        binding.txtLastSkipped.text = if (lastSkipMs > 0L) {
            val relative = DateUtils.getRelativeTimeSpanString(
                lastSkipMs,
                System.currentTimeMillis(),
                DateUtils.MINUTE_IN_MILLIS
            )
            getString(R.string.last_skipped_value, relative)
        } else {
            getString(R.string.last_skipped_never)
        }
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        if (YouTubeAdSkipAccessibilityService.isRunning) return true

        val expectedComponent = ComponentName(this, YouTubeAdSkipAccessibilityService::class.java)
        val accessibilityManager =
            getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        val enabledServices = accessibilityManager
            ?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .orEmpty()

        val matchedInManager = enabledServices.any { info ->
            val serviceInfo = info.resolveInfo?.serviceInfo ?: return@any false
            serviceInfo.packageName == expectedComponent.packageName &&
                serviceInfo.name == expectedComponent.className
        }
        if (matchedInManager) return true

        val enabledSetting = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false

        return enabledSetting.split(':').any { entry ->
            val component = ComponentName.unflattenFromString(entry)
            component == expectedComponent
        }
    }

    private fun openAccessibilitySettings() {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
    }

    private fun openAppInfoSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
    }
}
