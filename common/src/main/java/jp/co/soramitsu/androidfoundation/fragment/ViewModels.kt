package jp.co.soramitsu.androidfoundation.fragment

import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import java.util.concurrent.atomic.AtomicBoolean

class CustomViewModelFactory<T : ViewModel>(private val create: () -> T) : ViewModelProvider.Factory {
    override fun <VM : ViewModel> create(modelClass: Class<VM>): VM =
        requireNotNull(modelClass.cast(create.invoke()))
}

/** Delivers an action to one active observer, without replaying it after rotation. */
class SingleLiveEvent<T> : MutableLiveData<T> {
    constructor() : super()
    constructor(value: T) : super(value)

    private val pending = AtomicBoolean(false)

    override fun setValue(value: T?) {
        pending.set(true)
        super.setValue(value)
    }

    override fun observe(owner: LifecycleOwner, observer: Observer<in T>) {
        super.observe(owner) { event ->
            if (pending.getAndSet(false)) observer.onChanged(event)
        }
    }

    fun call() {
        value = null
    }
}

fun SingleLiveEvent<Unit>.trigger() {
    value = Unit
}
