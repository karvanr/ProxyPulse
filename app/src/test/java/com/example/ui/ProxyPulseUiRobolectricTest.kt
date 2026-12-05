package com.example.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.LayoutDirection
import com.example.MainActivity
import com.example.core.i18n.AppLanguage
import com.example.core.i18n.NumeralsMode
import com.example.core.proxy.SplitTunnelMode
import com.example.data.preferences.UserSettings
import com.example.data.repository.BuiltInRepoId
import com.example.data.repository.SourceRepository
import com.example.domain.collector.CollectionProgress
import com.example.domain.collector.ManualImportOutcome
import com.example.domain.model.ConfigRiskLevel
import com.example.domain.model.ConfigSource
import com.example.domain.model.ProxyConfig
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SecurityType
import com.example.domain.model.SourceType
import com.example.domain.model.TelegramProxy
import com.example.domain.model.TestOutcomeStatus
import com.example.domain.model.TestResult
import com.example.domain.model.TestStage
import com.example.domain.model.TransportType
import com.example.domain.testing.ScoredServerCandidate
import com.example.domain.model.VerificationStatus
import com.example.domain.testing.TestErrorReason
import com.example.domain.testing.TestProgress
import com.example.ui.home.HomeScreen
import com.example.ui.home.HomeUiState
import com.example.ui.servers.CountryServerGroup
import com.example.ui.servers.ServerDetailScreen
import com.example.ui.servers.ServerDetailUiState
import com.example.ui.servers.ServerHealthFilter
import com.example.ui.servers.ServersScreen
import com.example.ui.servers.ServersSectionTab
import com.example.ui.servers.ServersUiState
import com.example.ui.settings.SettingsDataSummary
import com.example.ui.settings.SettingsScreen
import com.example.ui.settings.SettingsUiState
import com.example.ui.theme.ProxyPulseTheme
import com.example.vpn.TunnelHealthStatus
import com.example.vpn.VpnErrorReason
import com.example.vpn.VpnState
import com.example.worker.AutoConnectPhase
import com.example.worker.StartupAutomationState
import com.example.worker.StartupSyncPhase
import com.example.worker.StartupTestPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProxyPulseActivityNavigationRobolectricTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun `main activity launches dashboard and switches across three top level tabs and server subtabs`() {
        composeRule.onNodeWithTag("bottom_navigation_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("home_hero_card").assertIsDisplayed()
        composeRule.onNodeWithTag("home_connect_button").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("nav_servers").performClick()
        composeRule.onNodeWithTag("servers_subtab_servers").assertIsDisplayed()
        composeRule.onNodeWithTag("servers_subtab_repositories").assertIsDisplayed()
        composeRule.onNodeWithTag("servers_subtab_add_config").assertIsDisplayed()
        composeRule.onNodeWithTag("servers_subtab_testing").assertIsDisplayed()
        composeRule.onNodeWithTag("servers_search_input").assertIsDisplayed()

        composeRule.onNodeWithTag("servers_view_countries_chip").performClick()
        composeRule.onNodeWithTag("countries_resolve_button").assertIsDisplayed()

        composeRule.onNodeWithTag("servers_subtab_repositories").performClick()
        composeRule.onNodeWithTag("repo_use_all_switch").assertIsDisplayed()
        composeRule.onNodeWithTag("sources_list").performScrollToNode(hasTestTag("sources_refresh_all_button"))
        composeRule.onNodeWithTag("sources_refresh_all_button").assertIsDisplayed()
        composeRule.onNodeWithTag("sources_add_button").assertIsDisplayed()

        composeRule.onNodeWithTag("servers_subtab_add_config").performClick()
        composeRule.onNodeWithTag("sources_import_manual_button").assertIsDisplayed()

        composeRule.onNodeWithTag("servers_subtab_testing").performClick()
        composeRule.onNodeWithTag("servers_subtab_testing").assertIsSelected()
        composeRule.onNodeWithTag("servers_test_all").assertIsDisplayed()

        // Navigate away to Settings and back to Servers -> active subtab (Testing) is preserved
        composeRule.onNodeWithTag("nav_settings").performClick()
        composeRule.onNodeWithTag("settings_language_row").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_servers").performClick()
        composeRule.onNodeWithTag("servers_subtab_testing").assertIsSelected()
        composeRule.onNodeWithTag("servers_test_all").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_home").performClick()
        composeRule.onNodeWithTag("home_hero_card").assertIsDisplayed()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProxyPulseScreensUiRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleConfig(
        id: Long = 1L,
        remark: String = "Frankfurt Node",
        protocol: ProxyProtocol = ProxyProtocol.VLESS,
        latency: Int? = 84,
        health: Int = 92,
        speed: Double? = 42.5,
        failures: Int = 0
    ): ProxyConfig = ProxyConfig(
        id = id,
        normalizedHash = "hash-$id",
        protocol = protocol,
        server = "de-$id.example.net",
        port = 443,
        credential = "11111111-1111-1111-1111-11111111111$id",
        transport = TransportType.WS,
        security = SecurityType.TLS,
        sni = "cdn.example.net",
        alpn = listOf("h2", "http/1.1"),
        remark = remark,
        countryCode = "DE",
        countryFlag = "🇩🇪",
        hostCountryCode = "DE",
        hostCountryFlag = "🇩🇪",
        sourceName = "TestSource",
        rawUri = "vless://uuid@de-$id.example.net:443",
        lastTestedAtMs = 1_700_000_000_000L,
        lastLatencyMs = latency,
        lastDownloadSpeedMbps = speed,
        lastUploadSpeedMbps = 14.2,
        packetLossPercent = 0.0,
        verificationStatus = if (failures == 0) VerificationStatus.FULLY_TESTED else VerificationStatus.FAILED,
        consecutiveFailures = failures,
        healthScore = health,
        isFavorite = id == 1L,
        isEnabled = true,
        riskLevel = ConfigRiskLevel.PUBLIC_TLS_WARNING
    )

    @Test
    fun `home screen renders connected telemetry, startup banner, and RTL Persian mode cleanly`() {
        val cfg = sampleConfig()
        var toggled = false
        val state = HomeUiState(
            vpnState = VpnState.Connected(
                config = cfg,
                connectedAtMs = System.currentTimeMillis() - 125_000L,
                bytesUp = 2_048_000L,
                bytesDown = 18_432_000L,
                speedUpBps = 512_000L,
                speedDownBps = 4_194_304L,
                killSwitchActive = false
            ),
            healthStatus = TunnelHealthStatus.Healthy(System.currentTimeMillis()),
            settings = UserSettings(language = AppLanguage.FA, killSwitchEnabled = true),
            selectedServer = cfg,
            bestAvailableServer = cfg,
            bestScoredCandidate = ScoredServerCandidate(
                config = cfg,
                compositeScore = 91,
                latencyComponent = 94,
                downloadComponent = 88,
                uploadComponent = 80,
                packetLossComponent = 100,
                stabilityComponent = 92,
                preferredMatchBonus = 0,
                reasonSummary = "95ms"
            ),
            startupState = StartupAutomationState(
                syncPhase = StartupSyncPhase.Completed(4, 1, 2, 350L),
                testPhase = StartupTestPhase.Completed(3, 1),
                autoConnectPhase = AutoConnectPhase.Idle
            ),
            totalServersCount = 12,
            enabledServersCount = 10,
            healthyServersCount = 8,
            coreName = "sing-box 1.11.4",
            isCoreAvailable = true
        )

        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                ProxyPulseTheme(darkTheme = true, dynamicColor = false) {
                    HomeScreen(
                        uiState = state,
                        snackbarHostState = SnackbarHostState(),
                        onPrimaryConnectToggle = { toggled = true },
                        onSwitchToBestServer = {},
                        onClearManualSelection = {},
                        onNavigateToServers = {},
                        onNavigateToServerDetail = {},
                        onNavigateToSources = {},
                        onNavigateToTesting = {},
                        onNavigateToAddConfig = {},
                        onNavigateToSettings = {}
                    )
                }
            }
        }

        composeRule.onNodeWithTag("home_startup_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("home_connect_button").performScrollTo().assertIsDisplayed().performClick()
        assertTrue(toggled)
        composeRule.onNodeWithTag("home_duration_value").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("home_selected_server_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Frankfurt Node").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `home screen shows kill switch error state and auto-connect consent dialog`() {
        var accepted = false
        val state = HomeUiState(
            vpnState = VpnState.Error(
                reason = VpnErrorReason.START_FAILED,
                detail = "Core exited",
                killSwitchHoldingTun = true
            ),
            startupState = StartupAutomationState(
                autoConnectPhase = AutoConnectPhase.NeedsConsent
            )
        )

        composeRule.setContent {
            ProxyPulseTheme(dynamicColor = false) {
                HomeScreen(
                    uiState = state,
                    snackbarHostState = SnackbarHostState(),
                    onPrimaryConnectToggle = {},
                    onSwitchToBestServer = {},
                    onClearManualSelection = {},
                    onNavigateToServers = {},
                    onNavigateToServerDetail = {},
                    onNavigateToSources = {},
                    onNavigateToTesting = {},
                    onNavigateToAddConfig = {},
                    onNavigateToSettings = {},
                    onAcceptAutoConnectConsent = { accepted = true }
                )
            }
        }

        composeRule.onNodeWithText("Core exited").assertIsDisplayed()
        composeRule.onNodeWithTag("auto_connect_consent_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("auto_connect_consent_accept").performClick()
        assertTrue(accepted)
    }

    @Test
    fun `servers screen renders unified header, pause control, and all-servers filters`() {
        val configs = listOf(
            sampleConfig(id = 1L, remark = "Alpha Germany", protocol = ProxyProtocol.VLESS),
            sampleConfig(id = 2L, remark = "Beta Trojan", protocol = ProxyProtocol.TROJAN, latency = 240, health = 55)
        )
        var lastFilter: ServerHealthFilter? = null
        var pausedClicked = false

        composeRule.setContent {
            ProxyPulseTheme(dynamicColor = false) {
                ServersScreen(
                    uiState = ServersUiState(
                        allConfigs = configs,
                        filteredConfigs = configs,
                        selectedConfigId = 1L,
                        totalCount = 2,
                        workingCount = 2,
                        testProgress = TestProgress.Running(
                            stage = TestStage.STAGE2_REAL_HTTP,
                            completedInStage = 1,
                            totalInStage = 2,
                            passedCount = 1,
                            failedCount = 0,
                            currentRemark = "Alpha Germany"
                        )
                    ),
                    selectedTab = ServersSectionTab.SERVERS,
                    onSelectTab = {},
                    pendingQrPreview = null,
                    language = AppLanguage.EN,
                    numeralsMode = NumeralsMode.AUTO,
                    snackbarHostState = SnackbarHostState(),
                    onSearchQueryChange = {},
                    onSortByChange = {},
                    onHealthFilterChange = { lastFilter = it },
                    onProtocolFilterChange = {},
                    onCountryFilterChange = {},
                    onMaxPingChange = {},
                    onClearAllFilters = {},
                    onActivateServer = {},
                    onTestSingle = {},
                    onStartTestAll = {},
                    onStartTestVisible = {},
                    onStartTestUntested = {},
                    onPauseTests = { pausedClicked = true },
                    onResumeTests = {},
                    onStopTests = {},
                    onToggleSpeedTest = {},
                    onSelectPreferred = {},
                    onToggleFavorite = {},
                    onSetEnabled = { _, _ -> },
                    onUpdateRemark = { _, _ -> },
                    onDeleteConfig = {},
                    onDeleteDeadConfigs = {},
                    onResolveMissingCountries = {},
                    onOpenServerDetail = {},
                    onCopyUri = {},
                    onAddTelegramSource = { _, _, _, _ -> },
                    onAddUrlSource = { _, _, _ -> },
                    onUpdateTelegramSettings = { _, _, _, _ -> },
                    onUpdateUrlSourceDetails = { _, _, _ -> },
                    onSetSourceEnabled = { _, _ -> },
                    onDeleteSource = {},
                    onCollectSingleSource = {},
                    onCollectAllEnabled = {},
                    onCancelBatchCollection = {},
                    onRestoreDefaultSources = {},
                    onImportText = {},
                    onPreviewQrPayload = {},
                    onConfirmQrPreview = {},
                    onDismissQrPreview = {},
                    onPickFile = {},
                    onPickQrImage = {},
                    onCheckTelegramProxy = {},
                    onCopyTelegramProxy = {},
                    onOpenTelegramProxy = {},
                    onDeleteTelegramProxy = {}
                )
            }
        }

        composeRule.onNodeWithTag("servers_quick_pause_resume").performClick()
        assertTrue(pausedClicked)
        composeRule.onNodeWithTag("servers_list").performScrollToNode(hasTestTag("server_card_1"))
        composeRule.onNodeWithTag("server_card_1").assertIsDisplayed()
        composeRule.onNodeWithTag("servers_list").performScrollToNode(hasTestTag("server_card_2"))
        composeRule.onNodeWithTag("server_card_2").assertIsDisplayed()
        composeRule.onNodeWithTag("servers_filter_working").performClick()
        assertEquals(ServerHealthFilter.WORKING, lastFilter)
    }

    @Test
    fun `servers screen repositories and add-config tabs display repo selector, sources, and isolated telegram proxies`() {
        val cfg = sampleConfig(id = 1L, remark = "Germany Fast")
        val src = ConfigSource(
            id = 5L,
            name = "V2Ray Sub1",
            type = SourceType.RAW_URL,
            location = "https://raw.githubusercontent.com/barry-far/V2ray-config/main/Sub1.txt",
            isBuiltIn = true,
            builtInGroup = SourceRepository.GROUP_BARRYFAR,
            lastFoundCount = 34
        )
        val igareckSrc = ConfigSource(
            id = 6L,
            name = "Igareck BLACK VLESS Mobile",
            type = SourceType.RAW_URL,
            location = "https://raw.githubusercontent.com/igareck/vpn-configs-for-russia/refs/heads/main/BLACK_VLESS_RUS_mobile.txt",
            isBuiltIn = true,
            builtInGroup = SourceRepository.GROUP_IGARECK,
            lastFoundCount = 42
        )
        val tgProxy = TelegramProxy(
            id = 11L,
            normalizedHash = "tg-11",
            server = "198.51.100.10",
            port = 443,
            secret = "dd00000000000000000000000000000000",
            sourceName = "TGProto",
            rawUri = "tg://proxy?server=198.51.100.10&port=443&secret=dd00000000000000000000000000000000"
        )
        var activeTab = ServersSectionTab.REPOSITORIES

        var syncRepoClicked: BuiltInRepoId? = null
        var toggledRepoKey: String? = null
        var useAllVal: Boolean? = null

        composeRule.setContent {
            ProxyPulseTheme(dynamicColor = false) {
                ServersScreen(
                    uiState = ServersUiState(
                        allConfigs = listOf(cfg),
                        countryGroups = listOf(
                            CountryServerGroup(
                                code = "DE",
                                flag = "🇩🇪",
                                totalCount = 1,
                                workingCount = 1,
                                bestLatencyMs = 84,
                                configs = listOf(cfg)
                            )
                        ),
                        sources = listOf(src, igareckSrc),
                        configCountsBySourceId = mapOf(5L to 34, 6L to 42),
                        telegramProxies = listOf(tgProxy),
                        collectionProgress = CollectionProgress.Running(
                            completedSources = 1,
                            totalSources = 3,
                            currentSourceName = "V2Ray Sub1",
                            partialReports = emptyList()
                        ),
                        settings = UserSettings(useAllRepositories = false)
                    ),
                    selectedTab = activeTab,
                    onSelectTab = { activeTab = it },
                    pendingQrPreview = null,
                    language = AppLanguage.EN,
                    numeralsMode = NumeralsMode.AUTO,
                    snackbarHostState = SnackbarHostState(),
                    onSearchQueryChange = {},
                    onSortByChange = {},
                    onHealthFilterChange = {},
                    onProtocolFilterChange = {},
                    onCountryFilterChange = {},
                    onMaxPingChange = {},
                    onClearAllFilters = {},
                    onActivateServer = {},
                    onTestSingle = {},
                    onStartTestAll = {},
                    onStartTestVisible = {},
                    onStartTestUntested = {},
                    onPauseTests = {},
                    onResumeTests = {},
                    onStopTests = {},
                    onToggleSpeedTest = {},
                    onSelectPreferred = {},
                    onToggleFavorite = {},
                    onSetEnabled = { _, _ -> },
                    onUpdateRemark = { _, _ -> },
                    onDeleteConfig = {},
                    onDeleteDeadConfigs = {},
                    onResolveMissingCountries = {},
                    onOpenServerDetail = {},
                    onCopyUri = {},
                    onAddTelegramSource = { _, _, _, _ -> },
                    onAddUrlSource = { _, _, _ -> },
                    onUpdateTelegramSettings = { _, _, _, _ -> },
                    onUpdateUrlSourceDetails = { _, _, _ -> },
                    onSetSourceEnabled = { _, _ -> },
                    onDeleteSource = {},
                    onCollectSingleSource = {},
                    onCollectAllEnabled = {},
                    onCancelBatchCollection = {},
                    onRestoreDefaultSources = {},
                    onImportText = {},
                    onPreviewQrPayload = {},
                    onConfirmQrPreview = {},
                    onDismissQrPreview = {},
                    onPickFile = {},
                    onPickQrImage = {},
                    onCheckTelegramProxy = {},
                    onCopyTelegramProxy = {},
                    onOpenTelegramProxy = {},
                    onDeleteTelegramProxy = {},
                    onSetUseAllRepositories = { useAllVal = it },
                    onSetRepoSelected = { k, _ -> toggledRepoKey = k },
                    onCollectRepository = { syncRepoClicked = it }
                )
            }
        }

        composeRule.onNodeWithTag("repo_use_all_switch").performClick()
        assertEquals(true, useAllVal)
        composeRule.onNodeWithTag("sources_list").performScrollToNode(hasTestTag("repo_card_tgproto"))
        composeRule.onNodeWithTag("repo_card_tgproto").assertIsDisplayed()
        composeRule.onNodeWithTag("sources_list").performScrollToNode(hasTestTag("repo_card_barryfar"))
        composeRule.onNodeWithTag("repo_card_barryfar").assertIsDisplayed()
        composeRule.onNodeWithTag("sources_list").performScrollToNode(hasTestTag("repo_card_igareck"))
        composeRule.onNodeWithTag("repo_card_igareck").assertIsDisplayed()
        composeRule.onNodeWithTag("repo_toggle_igareck").performScrollTo().performClick()
        assertEquals(BuiltInRepoId.IGARECK.key, toggledRepoKey)
        composeRule.onNodeWithTag("repo_sync_igareck").performScrollTo().performClick()
        assertEquals(BuiltInRepoId.IGARECK, syncRepoClicked)

        composeRule.onNodeWithTag("sources_list").performScrollToNode(hasTestTag("source_card_5"))
        composeRule.onNodeWithTag("source_card_5").assertIsDisplayed()
        composeRule.onNodeWithTag("sources_list").performScrollToNode(hasTestTag("source_card_6"))
        composeRule.onNodeWithTag("source_card_6").assertIsDisplayed()
        composeRule.onNodeWithTag("sources_list").performScrollToNode(hasTestTag("sources_add_button"))
        composeRule.onNodeWithTag("sources_add_button").performClick()
        composeRule.onNodeWithTag("sources_dialog_location_input").assertIsDisplayed()
    }

    @Test
    fun `servers screen add-config tab renders all 8 import actions, validation result, and isolated telegram proxies`() {
        val tgProxy = TelegramProxy(
            id = 11L,
            normalizedHash = "tg-11",
            server = "198.51.100.10",
            port = 443,
            secret = "dd00000000000000000000000000000000",
            sourceName = "TGProto",
            rawUri = "tg://proxy?server=198.51.100.10&port=443&secret=dd00000000000000000000000000000000"
        )
        var qrImageClicked = false

        composeRule.setContent {
            ProxyPulseTheme(dynamicColor = false) {
                ServersScreen(
                    uiState = ServersUiState(
                        telegramProxies = listOf(tgProxy),
                        lastManualImportOutcome = ManualImportOutcome(
                            configs = emptyList(),
                            totalCandidates = 3,
                            newlyAddedCount = 2,
                            duplicateCount = 1,
                            failedCount = 0
                        )
                    ),
                    selectedTab = ServersSectionTab.ADD_CONFIG,
                    onSelectTab = {},
                    pendingQrPreview = null,
                    language = AppLanguage.EN,
                    numeralsMode = NumeralsMode.AUTO,
                    snackbarHostState = SnackbarHostState(),
                    onSearchQueryChange = {},
                    onSortByChange = {},
                    onHealthFilterChange = {},
                    onProtocolFilterChange = {},
                    onCountryFilterChange = {},
                    onMaxPingChange = {},
                    onClearAllFilters = {},
                    onActivateServer = {},
                    onTestSingle = {},
                    onStartTestAll = {},
                    onStartTestVisible = {},
                    onStartTestUntested = {},
                    onPauseTests = {},
                    onResumeTests = {},
                    onStopTests = {},
                    onToggleSpeedTest = {},
                    onSelectPreferred = {},
                    onToggleFavorite = {},
                    onSetEnabled = { _, _ -> },
                    onUpdateRemark = { _, _ -> },
                    onDeleteConfig = {},
                    onDeleteDeadConfigs = {},
                    onResolveMissingCountries = {},
                    onOpenServerDetail = {},
                    onCopyUri = {},
                    onAddTelegramSource = { _, _, _, _ -> },
                    onAddUrlSource = { _, _, _ -> },
                    onUpdateTelegramSettings = { _, _, _, _ -> },
                    onUpdateUrlSourceDetails = { _, _, _ -> },
                    onSetSourceEnabled = { _, _ -> },
                    onDeleteSource = {},
                    onCollectSingleSource = {},
                    onCollectAllEnabled = {},
                    onCancelBatchCollection = {},
                    onRestoreDefaultSources = {},
                    onImportText = {},
                    onPreviewQrPayload = {},
                    onConfirmQrPreview = {},
                    onDismissQrPreview = {},
                    onPickFile = {},
                    onPickQrImage = { qrImageClicked = true },
                    onCheckTelegramProxy = {},
                    onCopyTelegramProxy = {},
                    onOpenTelegramProxy = {},
                    onDeleteTelegramProxy = {}
                )
            }
        }

        composeRule.onNodeWithTag("add_config_repository_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("add_config_subscription_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("add_config_single_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("sources_import_manual_button").assertIsDisplayed()
        composeRule.onNodeWithTag("add_config_clipboard_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("add_config_file").assertIsDisplayed()
        composeRule.onNodeWithTag("sources_qr_camera_quick").assertIsDisplayed()
        composeRule.onNodeWithTag("sources_qr_image_quick").performClick()
        assertTrue(qrImageClicked)
        composeRule.onNodeWithTag("add_config_tab_list").performScrollToNode(hasTestTag("add_config_validation_card"))
        composeRule.onNodeWithTag("add_config_validation_card").assertIsDisplayed()
        composeRule.onNodeWithTag("add_config_tab_list").performScrollToNode(hasTestTag("tg_proxy_card_11"))
        composeRule.onNodeWithTag("tg_proxy_card_11").assertIsDisplayed()
    }

    @Test
    fun `servers screen testing tab renders batch controls, individual tests, metrics, and dead configs cleanup`() {
        val cfg = sampleConfig(id = 1L, remark = "Alpha").copy(consecutiveFailures = 2, isFavorite = false)
        var testSelectedClicked = false
        var testSingleClicked = false
        var clearDeadClicked = false

        composeRule.setContent {
            ProxyPulseTheme(dynamicColor = false) {
                ServersScreen(
                    uiState = ServersUiState(
                        allConfigs = listOf(cfg),
                        filteredConfigs = listOf(cfg),
                        selectedConfigId = 1L,
                        untestedCount = 1,
                        testProgress = TestProgress.Completed(
                            com.example.domain.testing.TestRunSummary(
                                baselineNetworkPassed = true,
                                coreAvailable = true,
                                totalCandidates = 1,
                                stage1PassedCount = 1,
                                stage2PassedCount = 1,
                                stage3TestedCount = 1,
                                failedCount = 0,
                                autoRemovedCount = 0,
                                durationMs = 2400L
                            )
                        )
                    ),
                    selectedTab = ServersSectionTab.TESTING,
                    onSelectTab = {},
                    pendingQrPreview = null,
                    language = AppLanguage.EN,
                    numeralsMode = NumeralsMode.AUTO,
                    snackbarHostState = SnackbarHostState(),
                    onSearchQueryChange = {},
                    onSortByChange = {},
                    onHealthFilterChange = {},
                    onProtocolFilterChange = {},
                    onCountryFilterChange = {},
                    onMaxPingChange = {},
                    onClearAllFilters = {},
                    onActivateServer = {},
                    onTestSingle = { testSingleClicked = true },
                    onStartTestAll = {},
                    onStartTestSelected = { testSelectedClicked = true },
                    onStartTestVisible = {},
                    onStartTestUntested = {},
                    onPauseTests = {},
                    onResumeTests = {},
                    onStopTests = {},
                    onToggleSpeedTest = {},
                    onSelectPreferred = {},
                    onToggleFavorite = {},
                    onSetEnabled = { _, _ -> },
                    onUpdateRemark = { _, _ -> },
                    onDeleteConfig = {},
                    onDeleteDeadConfigs = { clearDeadClicked = true },
                    onResolveMissingCountries = {},
                    onOpenServerDetail = {},
                    onCopyUri = {},
                    onAddTelegramSource = { _, _, _, _ -> },
                    onAddUrlSource = { _, _, _ -> },
                    onUpdateTelegramSettings = { _, _, _, _ -> },
                    onUpdateUrlSourceDetails = { _, _, _ -> },
                    onSetSourceEnabled = { _, _ -> },
                    onDeleteSource = {},
                    onCollectSingleSource = {},
                    onCollectAllEnabled = {},
                    onCancelBatchCollection = {},
                    onRestoreDefaultSources = {},
                    onImportText = {},
                    onPreviewQrPayload = {},
                    onConfirmQrPreview = {},
                    onDismissQrPreview = {},
                    onPickFile = {},
                    onPickQrImage = {},
                    onCheckTelegramProxy = {},
                    onCopyTelegramProxy = {},
                    onOpenTelegramProxy = {},
                    onDeleteTelegramProxy = {}
                )
            }
        }

        composeRule.onNodeWithTag("servers_test_all").assertIsDisplayed()
        composeRule.onNodeWithTag("servers_test_selected").performClick()
        assertTrue(testSelectedClicked)
        composeRule.onNodeWithTag("servers_test_untested").assertIsDisplayed()
        composeRule.onNodeWithTag("testing_start_visible_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("testing_tab_list").performScrollToNode(hasTestTag("testing_metrics_card"))
        composeRule.onNodeWithTag("testing_metrics_card").assertIsDisplayed()
        composeRule.onNodeWithTag("testing_tab_list").performScrollToNode(hasTestTag("testing_individual_btn_1"))
        composeRule.onNodeWithTag("testing_individual_btn_1").performClick()
        assertTrue(testSingleClicked)
        composeRule.onNodeWithTag("testing_tab_list").performScrollToNode(hasTestTag("testing_clear_failed_btn"))
        composeRule.onNodeWithTag("testing_clear_failed_btn").performClick()
        assertTrue(clearDeadClicked)
    }

    @Test
    fun `server detail screen shows metadata and failed history reason`() {
        val cfg = sampleConfig(id = 9L, remark = "Detail Endpoint")
        var backClicked = false
        val history = listOf(
            TestResult(
                id = 10L,
                configId = 9L,
                testedAtMs = 1_700_000_000_000L,
                stage = TestStage.STAGE2_REAL_HTTP,
                success = false,
                errorCode = TestErrorReason.TLS_HANDSHAKE_FAILED.code,
                outcome = TestOutcomeStatus.CONFIG_DEAD
            )
        )

        composeRule.setContent {
            ProxyPulseTheme(dynamicColor = false) {
                ServerDetailScreen(
                    uiState = ServerDetailUiState(
                        isLoading = false,
                        config = cfg,
                        history = history
                    ),
                    settings = UserSettings(language = AppLanguage.EN),
                    snackbarHostState = SnackbarHostState(),
                    onNavigateBack = { backClicked = true },
                    onActivateOrDisconnect = {},
                    onToggleFavorite = {},
                    onSetEnabled = {},
                    onUpdateRemark = {},
                    onDeleteAndClose = {}
                )
            }
        }

        composeRule.onNodeWithText("Detail Endpoint").assertIsDisplayed()
        composeRule.onNodeWithTag("server_detail_list").performScrollToNode(hasText("TLS handshake failed"))
        composeRule.onNodeWithText("TLS handshake failed").assertIsDisplayed()
        composeRule.onNodeWithTag("server_detail_back_button").performClick()
        assertTrue(backClicked)
    }

    @Test
    fun `settings screen toggles automation, auto-connect, kill switch and opens language selector`() {
        var killSwitchVal: Boolean? = null
        var autoSyncLaunchVal: Boolean? = null

        composeRule.setContent {
            ProxyPulseTheme(dynamicColor = false) {
                SettingsScreen(
                    uiState = SettingsUiState(
                        settings = UserSettings(
                            language = AppLanguage.EN,
                            splitTunnelMode = SplitTunnelMode.EXCLUDE_SELECTED,
                            splitTunnelPackages = setOf("com.android.chrome")
                        ),
                        dataSummary = SettingsDataSummary(
                            totalConfigsCount = 5,
                            failedConfigsCount = 1,
                            historyCount = 12,
                            singBoxCacheBytes = 4096L
                        ),
                        supportsTlsFragment = false,
                        coreName = "sing-box 1.11.4",
                        isCoreAvailable = true
                    ),
                    installedApps = emptyList(),
                    notificationsGranted = true,
                    snackbarHostState = SnackbarHostState(),
                    onRequestNotificationPermission = {},
                    onOpenSystemNotificationSettings = {},
                    onSetLanguage = {},
                    onSetNumerals = {},
                    onSetCalendar = {},
                    onSetTheme = {},
                    onSetDynamicColor = {},
                    onSetReduceAnimations = {},
                    onSetKillSwitch = { killSwitchVal = it },
                    onSetAutoSwitch = {},
                    onSaveDns = { _, _, _, _ -> },
                    onLoadInstalledApps = {},
                    onSaveSplitTunnel = { _, _ -> },
                    onSetAutoUpdate = { _, _ -> },
                    onSetConcurrency = {},
                    onSetSpeedTestTopN = {},
                    onSetSkipMetered = {},
                    onSetAutoRemoveThreshold = {},
                    onSaveTelegramMirror = {},
                    onSaveBaselineUrls = {},
                    onClearDeadConfigs = {},
                    onClearTestHistory = {},
                    onClearCache = {},
                    onClearTombstones = {},
                    onSetAutomationPreferences = { autoSync, _, _, _, _ -> autoSyncLaunchVal = autoSync }
                )
            }
        }

        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_auto_sync_launch_toggle"))
        composeRule.onNodeWithTag("settings_auto_sync_launch_toggle").performClick()
        assertEquals(false, autoSyncLaunchVal)

        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_kill_switch_toggle"))
        composeRule.onNodeWithTag("settings_kill_switch_toggle").performClick()
        assertEquals(true, killSwitchVal)

        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_language_row"))
        composeRule.onNodeWithTag("settings_language_row").performClick()
        composeRule.onNodeWithText("فارسی").assertIsDisplayed()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w720dp-h900dp")
class ProxyPulseTabletNavigationRobolectricTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun `tablet viewport switches from bottom navigation bar to navigation rail`() {
        composeRule.onNodeWithTag("navigation_rail").assertIsDisplayed()
        composeRule.onNodeWithTag("bottom_navigation_bar").assertDoesNotExist()
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class ProxyPulseServersScreenshotRobolectricTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun renderAndSave(tab: ServersSectionTab, fileName: String) {
        val configs = listOf(
            ProxyConfig(
                id = 1L,
                normalizedHash = "h1",
                protocol = ProxyProtocol.VLESS,
                server = "de-fra.example.net",
                port = 443,
                credential = "11111111-1111-1111-1111-111111111111",
                transport = TransportType.WS,
                security = SecurityType.TLS,
                sni = "cdn.example.net",
                remark = "Germany Frankfurt",
                countryCode = "DE",
                countryFlag = "🇩🇪",
                hostCountryCode = "DE",
                hostCountryFlag = "🇩🇪",
                sourceName = "Igareck BLACK VLESS Mobile",
                rawUri = "vless://uuid@de-fra.example.net:443",
                lastTestedAtMs = System.currentTimeMillis() - 120_000L,
                lastLatencyMs = 78,
                lastDownloadSpeedMbps = 48.2,
                lastUploadSpeedMbps = 18.4,
                verificationStatus = VerificationStatus.FULLY_TESTED,
                healthScore = 94,
                isFavorite = true,
                isEnabled = true
            ),
            ProxyConfig(
                id = 2L,
                normalizedHash = "h2",
                protocol = ProxyProtocol.TROJAN,
                server = "nl-ams.example.net",
                port = 443,
                credential = "pass",
                transport = TransportType.TCP,
                security = SecurityType.TLS,
                remark = "Netherlands Amsterdam",
                countryCode = "NL",
                countryFlag = "🇳🇱",
                hostCountryCode = "NL",
                hostCountryFlag = "🇳🇱",
                sourceName = "Barry-far Sub1",
                rawUri = "trojan://pass@nl-ams.example.net:443",
                lastTestedAtMs = System.currentTimeMillis() - 180_000L,
                lastLatencyMs = 112,
                verificationStatus = VerificationStatus.VPN_CONNECTABLE,
                healthScore = 82,
                isEnabled = true
            )
        )
        val sources = listOf(
            ConfigSource(
                id = 1L,
                name = "TGProto Tested",
                type = SourceType.RAW_URL,
                location = "https://raw.githubusercontent.com/Surfboardv2ray/TGProto/main/proxies-tested.txt",
                isBuiltIn = true,
                builtInGroup = SourceRepository.GROUP_TGPROTO,
                lastFoundCount = 24,
                lastUpdatedAtMs = System.currentTimeMillis() - 300_000L
            ),
            ConfigSource(
                id = 2L,
                name = "Barry-far Sub1",
                type = SourceType.RAW_URL,
                location = "https://raw.githubusercontent.com/barry-far/V2ray-config/main/Sub1.txt",
                isBuiltIn = true,
                builtInGroup = SourceRepository.GROUP_BARRYFAR,
                lastFoundCount = 120,
                lastUpdatedAtMs = System.currentTimeMillis() - 300_000L
            ),
            ConfigSource(
                id = 3L,
                name = "Igareck BLACK VLESS Mobile",
                type = SourceType.RAW_URL,
                location = "https://raw.githubusercontent.com/igareck/vpn-configs-for-russia/refs/heads/main/BLACK_VLESS_RUS_mobile.txt",
                isBuiltIn = true,
                builtInGroup = SourceRepository.GROUP_IGARECK,
                lastFoundCount = 86,
                lastUpdatedAtMs = System.currentTimeMillis() - 300_000L
            )
        )
        val tgProxy = TelegramProxy(
            id = 11L,
            normalizedHash = "tg-11",
            server = "198.51.100.10",
            port = 443,
            secret = "dd00000000000000000000000000000000",
            sourceName = "TGProto",
            rawUri = "tg://proxy?server=198.51.100.10&port=443&secret=dd00000000000000000000000000000000",
            isReachable = true,
            lastLatencyMs = 64
        )

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            ProxyPulseTheme(darkTheme = false, dynamicColor = false) {
                ServersScreen(
                    uiState = ServersUiState(
                        allConfigs = configs,
                        filteredConfigs = configs,
                        selectedConfigId = 1L,
                        sources = sources,
                        configCountsBySourceId = mapOf(1L to 24, 2L to 120, 3L to 86),
                        telegramProxies = listOf(tgProxy),
                        totalCount = 2,
                        workingCount = 2,
                        failedCount = 0,
                        untestedCount = 0,
                        settings = UserSettings(
                            useAllRepositories = false,
                            selectedBuiltInRepos = setOf(BuiltInRepoId.TGPROTO.key, BuiltInRepoId.IGARECK.key)
                        ),
                        lastManualImportOutcome = ManualImportOutcome(
                            configs = emptyList(),
                            totalCandidates = 4,
                            newlyAddedCount = 3,
                            duplicateCount = 1,
                            failedCount = 0
                        ),
                        testProgress = TestProgress.Running(
                            stage = TestStage.STAGE2_REAL_HTTP,
                            completedInStage = 1,
                            totalInStage = 2,
                            passedCount = 1,
                            failedCount = 0,
                            currentRemark = "Germany Frankfurt"
                        ),
                        testStartedAtMs = System.currentTimeMillis() - 8_000L
                    ),
                    selectedTab = tab,
                    onSelectTab = {},
                    pendingQrPreview = null,
                    language = AppLanguage.EN,
                    numeralsMode = NumeralsMode.AUTO,
                    snackbarHostState = SnackbarHostState(),
                    onSearchQueryChange = {},
                    onSortByChange = {},
                    onHealthFilterChange = {},
                    onProtocolFilterChange = {},
                    onCountryFilterChange = {},
                    onMaxPingChange = {},
                    onClearAllFilters = {},
                    onActivateServer = {},
                    onTestSingle = {},
                    onStartTestAll = {},
                    onStartTestVisible = {},
                    onStartTestUntested = {},
                    onPauseTests = {},
                    onResumeTests = {},
                    onStopTests = {},
                    onToggleSpeedTest = {},
                    onSelectPreferred = {},
                    onToggleFavorite = {},
                    onSetEnabled = { _, _ -> },
                    onUpdateRemark = { _, _ -> },
                    onDeleteConfig = {},
                    onDeleteDeadConfigs = {},
                    onResolveMissingCountries = {},
                    onOpenServerDetail = {},
                    onCopyUri = {},
                    onAddTelegramSource = { _, _, _, _ -> },
                    onAddUrlSource = { _, _, _ -> },
                    onUpdateTelegramSettings = { _, _, _, _ -> },
                    onUpdateUrlSourceDetails = { _, _, _ -> },
                    onSetSourceEnabled = { _, _ -> },
                    onDeleteSource = {},
                    onCollectSingleSource = {},
                    onCollectAllEnabled = {},
                    onCancelBatchCollection = {},
                    onRestoreDefaultSources = {},
                    onImportText = {},
                    onPreviewQrPayload = {},
                    onConfirmQrPreview = {},
                    onDismissQrPreview = {},
                    onPickFile = {},
                    onPickQrImage = {},
                    onCheckTelegramProxy = {},
                    onCopyTelegramProxy = {},
                    onOpenTelegramProxy = {},
                    onDeleteTelegramProxy = {}
                )
            }
        }

        composeRule.mainClock.advanceTimeBy(120L)
        lateinit var bitmap: Bitmap
        composeRule.runOnUiThread {
            val root = composeRule.activity.window.decorView
            val w = root.width.coerceAtLeast(824)
            val h = root.height.coerceAtLeast(1830)
            bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.WHITE)
            root.draw(canvas)
        }
        assertTrue(bitmap.width > 0 && bitmap.height > 0)
        val outDir = File("build/reports/ui-screenshots").apply { mkdirs() }
        FileOutputStream(File(outDir, fileName)).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
    }

    @Test
    fun `render screenshot for servers subtab`() {
        renderAndSave(ServersSectionTab.SERVERS, "servers_tab_servers.png")
    }

    @Test
    fun `render screenshot for repositories subtab`() {
        renderAndSave(ServersSectionTab.REPOSITORIES, "servers_tab_repositories.png")
    }

    @Test
    fun `render screenshot for add config subtab`() {
        renderAndSave(ServersSectionTab.ADD_CONFIG, "servers_tab_add_config.png")
    }

    @Test
    fun `render screenshot for testing subtab`() {
        renderAndSave(ServersSectionTab.TESTING, "servers_tab_testing.png")
    }
}
