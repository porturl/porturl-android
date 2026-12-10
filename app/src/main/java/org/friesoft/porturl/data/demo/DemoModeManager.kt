package org.friesoft.porturl.data.demo

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

enum class DemoPersona {
    ADMIN,
    STANDARD_USER
}

/**
 * Coordinates offline Demo Mode state without mutating persisted user backend, VPN,
 * or OAuth credentials.
 */
@Singleton
class DemoModeManager @Inject constructor() {

    private val _isDemoMode = MutableStateFlow(false)
    val isDemoMode: StateFlow<Boolean> = _isDemoMode.asStateFlow()

    private val _persona = MutableStateFlow(DemoPersona.ADMIN)
    val persona: StateFlow<DemoPersona> = _persona.asStateFlow()

    private val _dataRevision = MutableStateFlow(0L)
    val dataRevision: StateFlow<Long> = _dataRevision.asStateFlow()

    fun enterDemoMode(initialPersona: DemoPersona = DemoPersona.ADMIN) {
        _persona.value = initialPersona
        _isDemoMode.value = true
        _dataRevision.value += 1
    }

    fun switchPersona(newPersona: DemoPersona) {
        if (_isDemoMode.value && _persona.value != newPersona) {
            _persona.value = newPersona
        }
    }

    fun notifyDataReset() {
        _dataRevision.value += 1
    }

    fun exitDemoMode() {
        _isDemoMode.value = false
        _persona.value = DemoPersona.ADMIN
        _dataRevision.value += 1
    }

    companion object {
        const val DEMO_BACKEND_HOST = "demo.porturl.local"
        const val DEMO_BACKEND_URL = "https://$DEMO_BACKEND_HOST"
        const val DEMO_ISSUER_URI = "$DEMO_BACKEND_URL/realms/demo"
        const val DEMO_VERSION = "Demo"
    }
}
