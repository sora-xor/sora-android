package jp.co.soramitsu.androidfoundation.resource

import android.app.Activity
import android.app.Application
import android.content.res.Resources
import android.os.Bundle
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes

/** Track localized resources without retaining an Activity or its views. */
class ResourceManager : Application.ActivityLifecycleCallbacks {
    @Volatile
    private var current: Resources? = null

    private fun resources(): Resources = checkNotNull(current) { "ResourceManager: no resources" }

    fun getString(@StringRes resource: Int): String = resources().getString(resource)

    fun getString(@StringRes resource: Int, vararg formatArgs: Any): String =
        resources().getString(resource, *formatArgs)

    fun getQuantityString(@PluralsRes id: Int, quantity: Int): String =
        resources().getQuantityString(id, quantity)

    fun dp2px(dp: Int): Int = (dp * resources().displayMetrics.density).toInt()

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
        current = activity.resources
    }

    override fun onActivityResumed(activity: Activity) {
        current = activity.resources
    }

    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
}
