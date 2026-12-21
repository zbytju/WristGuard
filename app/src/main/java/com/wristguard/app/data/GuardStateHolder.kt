package com.wristguard.app.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

object GuardStateHolder {
    private val _state = MutableStateFlow(GuardRuntimeState())
    val state: StateFlow<GuardRuntimeState> = _state.asStateFlow()

    fun update(block: (GuardRuntimeState) -> GuardRuntimeState) {
        _state.update(block)
    }
}
