package dev.amdl.mobile

import android.app.Activity
import dev.amdl.wrapper.ActivityAuthorizer
import dev.amdl.wrapper.MusicKitAuthorization

internal fun musicKitUi(host: Activity): ActivityAuthorizer = MusicKitAuthorization(host)
