package com.skippy.adskipper

import android.app.Application
import com.google.android.material.color.DynamicColors

class SkippyApp : Application() {
    override fun onCreate() {
        super.onCreate()
        DynamicColors.applyToActivitiesIfAvailable(this)
    }
}
