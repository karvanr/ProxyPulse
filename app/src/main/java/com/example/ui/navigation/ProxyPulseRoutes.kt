package com.example.ui.navigation

import kotlinx.serialization.Serializable

sealed interface TopLevelRoute

@Serializable
data object HomeRoute : TopLevelRoute

@Serializable
data object ServersRoute : TopLevelRoute

@Serializable
data object SettingsRoute : TopLevelRoute

@Serializable
data class ServerDetailRoute(val configId: Long)
