package com.huanchengfly.tieba.post.arch

import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.InternalComposeApi
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.navigation.compose.hiltViewModel as androidxHiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.flowWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.cancellable
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlin.reflect.KProperty1

fun <T> Flow<T>.collectIn(
    lifecycleOwner: LifecycleOwner,
    minActiveState: Lifecycle.State = Lifecycle.State.STARTED,
    action: (T) -> Unit
): Job = lifecycleOwner.lifecycleScope.launch {
    flowWithLifecycle(lifecycleOwner.lifecycle, minActiveState).collect(action)
}

@Composable
inline fun <reified T : UiState, A> Flow<T>.collectPartialAsState(
    prop1: KProperty1<T, A>,
    initial: A,
): State<A> {
    @Suppress("UNCHECKED_CAST")
    val stateFlow = this as? StateFlow<T>
    val state = remember(this, prop1, if (stateFlow != null) Unit else initial) {
        mutableStateOf(
            if (stateFlow != null) prop1.get(stateFlow.value) else initial
        )
    }
    LaunchedEffect(this, prop1) {
        val partialFlow = this@collectPartialAsState
            .map {
                prop1.get(it)
            }
            .distinctUntilChanged()
        if (stateFlow != null) {
            partialFlow.collect {
                state.value = it
            }
        } else {
            partialFlow
                .flowOn(Dispatchers.IO)
                .collect {
                    state.value = it
                }
        }
    }
    return state
}

@Composable
inline fun <reified Event : UiEvent> Flow<UiEvent>.onEvent(
    noinline listener: suspend (Event) -> Unit
) {
    val coroutineScope = rememberCoroutineScope()
    DisposableEffect(key1 = listener, key2 = this) {
        with(coroutineScope) {
            val job = launch {
                this@onEvent
                    .filterIsInstance<Event>()
                    .cancellable()
                    .flowOn(Dispatchers.IO)
                    .collect {
                        launch {
                            listener(it)
                        }
                    }
            }

            onDispose { job.cancel() }
        }
    }
}

@OptIn(InternalComposeApi::class)
@Composable
inline fun <reified Event : UiEvent> BaseViewModel<*, *, *, *>.onEvent(
    noinline listener: suspend (Event) -> Unit
) {
    val applyContext = currentComposer.applyCoroutineContext
    val coroutineScope = remember(applyContext) { CoroutineScope(applyContext) }
    DisposableEffect(key1 = listener, key2 = this) {
        val job = coroutineScope.launch {
            uiEventFlow
                .filterIsInstance<Event>()
                .cancellable()
                .flowOn(Dispatchers.IO)
                .collect {
                    coroutineScope.launch {
                        listener(it)
                    }
                }
        }

        onDispose { job.cancel() }
    }
}

@Composable
inline fun <reified VM : ViewModel> hiltViewModel(
    viewModelStoreOwner: ViewModelStoreOwner = checkNotNull(LocalViewModelStoreOwner.current) {
        "No ViewModelStoreOwner was provided via LocalViewModelStoreOwner"
    },
    key: String? = null,
): VM {
    return if (viewModelStoreOwner is NavBackStackEntry) {
        androidxHiltViewModel<VM>(viewModelStoreOwner, key)
    } else {
        viewModel(viewModelStoreOwner, key = key)
    }
}

@Composable
inline fun <reified VM : BaseViewModel<*, *, *, *>> pageViewModel(
    key: String? = null,
): VM {
    return hiltViewModel<VM>(key = key).apply {
        val context = LocalContext.current
        if (context is BaseComposeActivity) {
            val coroutineScope = rememberCoroutineScope()

            DisposableEffect(key1 = this) {
                with(coroutineScope) {
                    val job =
                        uiEventFlow
                            .filterIsInstance<CommonUiEvent>()
                            .cancellable()
                            .flowOn(Dispatchers.IO)
                            .collectIn(context) {
                                context.handleCommonEvent(it)
                            }

                    onDispose {
                        Log.i("pageViewModel", "onDispose")
                        job.cancel()
                    }
                }
            }
        }
    }
}

@Composable
inline fun <INTENT : UiIntent, reified VM : BaseViewModel<INTENT, *, *, *>> pageViewModel(
    initialIntent: List<INTENT> = emptyList(),
    key: String? = null,
): VM {
    return pageViewModel<VM>(key = key).apply {
        if (initialIntent.isNotEmpty()) {
            if (!initialized) {
                initialized = true
                initialIntent.asFlow()
                    .onEach(this@apply::send)
                    .flowOn(Dispatchers.IO)
                    .launchIn(viewModelScope)
            }
        }
    }
}