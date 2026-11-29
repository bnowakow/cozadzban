// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 https://bnowakowski.pl

package pl.bnowakowski.cozadzban.facebookimport

import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.doNothing
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.spy
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import pl.bnowakowski.cozadzban.article.Article
import pl.bnowakowski.cozadzban.article.ArticleInput
import pl.bnowakowski.cozadzban.article.ArticleService
import pl.bnowakowski.cozadzban.user.AppUser
import pl.bnowakowski.cozadzban.user.AppUserRepository
import pl.bnowakowski.cozadzban.user.Role
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.nio.file.Files
import java.nio.file.Path
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.time.Duration
import java.time.Instant
import java.util.Collections
import java.util.Properties
import org.openqa.selenium.By
import org.openqa.selenium.Cookie
import org.openqa.selenium.NoSuchWindowException
import org.openqa.selenium.TimeoutException
import org.openqa.selenium.WebDriver
import org.openqa.selenium.WebElement
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.client.ResourceAccessException
import org.springframework.web.client.RestClientException
import java.nio.charset.StandardCharsets

class FacebookProfileArticleImporterJobTest {

    private val articleService: ArticleService = mock()
    private val appUserRepository: AppUserRepository = mock()
    private val proposalClient: FacebookImportProposalClient = mock()

    @Test
    fun `startImport launches a background job and reuses the opened driver`() {
        val importer = spy(
            FacebookProfileArticleImporter(
                FacebookImportProperties(
                    enabled = true,
                    username = "admin@example.com",
                    password = "secret",
                    scrolls = 0,
                    waitAfterPageOpen = Duration.ZERO,
                    waitAfterLogin = Duration.ZERO,
                    waitAfterScroll = Duration.ZERO,
                    manualLoginTimeout = Duration.ofSeconds(1),
                ),
                appUserRepository,
                articleService,
            ),
        )
        val driver = mock<WebDriver>()
        val options = mock<WebDriver.Options>()

        whenever(appUserRepository.findByEmail("admin@example.com")).thenReturn(
            AppUser(1L, "admin@example.com", Role.ADMIN),
        )
        whenever(driver.manage()).thenReturn(options)
        whenever(options.getCookieNamed("c_user")).thenReturn(Cookie("c_user", "123"))
        whenever(options.getCookieNamed("xs")).thenReturn(Cookie("xs", "abc"))
        whenever(driver.currentUrl).thenReturn("https://www.facebook.com/admin.example")
        whenever(driver.windowHandles).thenReturn(setOf("main"))
        whenever(driver.windowHandle).thenReturn("main")
        doNothing().whenever(driver).get(any())
        whenever(driver.findElements(any())).thenReturn(emptyList())
        doReturn(driver).whenever(importer).openDriver()

        importer.startImport()

        waitUntil("facebook import to finish") { !importer.isImportRunning() }

        assertDoesNotThrow { importer.startImport() }
        waitUntil("second facebook import to finish") { !importer.isImportRunning() }
        verify(importer).openDriver()
    }

    @Test
    fun `startImport replaces a cached reusable firefox driver without quitting it when the current window is gone`() {
        val importer = spy(
            FacebookProfileArticleImporter(
                FacebookImportProperties(
                    enabled = true,
                    username = "admin@example.com",
                    password = "secret",
                    scrolls = 0,
                    waitAfterPageOpen = Duration.ZERO,
                    waitAfterScroll = Duration.ZERO,
                    manualLoginTimeout = Duration.ofSeconds(1),
                ),
                appUserRepository,
                articleService,
            ),
        )
        val firstDriver = mock<WebDriver>()
        val firstOptions = mock<WebDriver.Options>()
        val secondDriver = mock<WebDriver>()
        val secondOptions = mock<WebDriver.Options>()

        whenever(appUserRepository.findByEmail("admin@example.com")).thenReturn(
            AppUser(1L, "admin@example.com", Role.ADMIN),
        )
        whenever(firstDriver.manage()).thenReturn(firstOptions)
        whenever(firstOptions.getCookieNamed("c_user")).thenReturn(Cookie("c_user", "123"))
        whenever(firstOptions.getCookieNamed("xs")).thenReturn(Cookie("xs", "abc"))
        whenever(firstDriver.currentUrl).thenReturn("https://www.facebook.com/admin.example")
        whenever(firstDriver.windowHandles).thenReturn(emptySet())
        doNothing().whenever(firstDriver).get(any())
        whenever(secondDriver.manage()).thenReturn(secondOptions)
        whenever(secondOptions.getCookieNamed("c_user")).thenReturn(Cookie("c_user", "123"))
        whenever(secondOptions.getCookieNamed("xs")).thenReturn(Cookie("xs", "abc"))
        whenever(secondDriver.currentUrl).thenReturn("https://www.facebook.com/admin.example")
        doNothing().whenever(secondDriver).get(any())
        doReturn(firstDriver, secondDriver).whenever(importer).openDriver()

        importer.startImport()
        waitUntil("first facebook import to finish") { !importer.isImportRunning() }
        importer.startImport()
        waitUntil("second facebook import to finish") { !importer.isImportRunning() }

        verify(importer, times(2)).openDriver()
        verify(firstDriver, never()).quit()
    }

    @Test
    fun `startImport quits a cached driver when browser reuse is disabled and the current window is gone`() {
        val importer = spy(
            FacebookProfileArticleImporter(
                FacebookImportProperties(
                    enabled = true,
                    username = "admin@example.com",
                    password = "secret",
                    scrolls = 0,
                    waitAfterPageOpen = Duration.ZERO,
                    waitAfterScroll = Duration.ZERO,
                    manualLoginTimeout = Duration.ofSeconds(1),
                    reuseBrowserAcrossRestarts = false,
                ),
                appUserRepository,
                articleService,
            ),
        )
        val firstDriver = mock<WebDriver>()
        val firstOptions = mock<WebDriver.Options>()
        val secondDriver = mock<WebDriver>()
        val secondOptions = mock<WebDriver.Options>()

        whenever(appUserRepository.findByEmail("admin@example.com")).thenReturn(
            AppUser(1L, "admin@example.com", Role.ADMIN),
        )
        whenever(firstDriver.manage()).thenReturn(firstOptions)
        whenever(firstOptions.getCookieNamed("c_user")).thenReturn(Cookie("c_user", "123"))
        whenever(firstOptions.getCookieNamed("xs")).thenReturn(Cookie("xs", "abc"))
        whenever(firstDriver.currentUrl).thenReturn("https://www.facebook.com/admin.example")
        whenever(firstDriver.windowHandles).thenReturn(emptySet())
        doNothing().whenever(firstDriver).get(any())
        whenever(secondDriver.manage()).thenReturn(secondOptions)
        whenever(secondOptions.getCookieNamed("c_user")).thenReturn(Cookie("c_user", "123"))
        whenever(secondOptions.getCookieNamed("xs")).thenReturn(Cookie("xs", "abc"))
        whenever(secondDriver.currentUrl).thenReturn("https://www.facebook.com/admin.example")
        doNothing().whenever(secondDriver).get(any())
        doReturn(firstDriver, secondDriver).whenever(importer).openDriver()

        importer.startImport()
        waitUntil("first facebook import to finish") { !importer.isImportRunning() }
        importer.startImport()
        waitUntil("second facebook import to finish") { !importer.isImportRunning() }

        verify(importer, times(2)).openDriver()
        verify(firstDriver).quit()
    }

    @Test
    fun `startImport clears the cached driver when the browser window is discarded during navigation`() {
        val importer = spy(
            FacebookProfileArticleImporter(
                FacebookImportProperties(
                    enabled = true,
                    username = "admin@example.com",
                    password = "secret",
                    scrolls = 0,
                    waitAfterPageOpen = Duration.ZERO,
                    waitAfterScroll = Duration.ZERO,
                    manualLoginTimeout = Duration.ofSeconds(1),
                ),
                appUserRepository,
                articleService,
            ),
        )
        val firstDriver = mock<WebDriver>()
        val secondDriver = mock<WebDriver>()
        val secondOptions = mock<WebDriver.Options>()

        whenever(appUserRepository.findByEmail("admin@example.com")).thenReturn(
            AppUser(1L, "admin@example.com", Role.ADMIN),
        )
        whenever(firstDriver.windowHandles).thenReturn(setOf("main"))
        whenever(firstDriver.windowHandle).thenReturn("main")
        doThrow(NoSuchWindowException("Browsing context has been discarded"))
            .whenever(firstDriver)
            .get(any())
        whenever(secondDriver.manage()).thenReturn(secondOptions)
        whenever(secondOptions.getCookieNamed("c_user")).thenReturn(Cookie("c_user", "123"))
        whenever(secondOptions.getCookieNamed("xs")).thenReturn(Cookie("xs", "abc"))
        whenever(secondDriver.currentUrl).thenReturn("https://www.facebook.com/admin.example")
        doNothing().whenever(secondDriver).get(any())
        doReturn(firstDriver, secondDriver).whenever(importer).openDriver()

        importer.startImport()
        waitUntil("discarded-window facebook import to finish") { !importer.isImportRunning() }
        importer.startImport()
        waitUntil("second facebook import to finish") { !importer.isImportRunning() }

        verify(importer, times(2)).openDriver()
    }

    @Test
    fun `terminateImport cancels the active job without closing the browser`() {
        val importer = spy(
            FacebookProfileArticleImporter(
                FacebookImportProperties(
                    enabled = true,
                    username = "admin@example.com",
                    password = "",
                    scrolls = 0,
                    waitAfterPageOpen = Duration.ZERO,
                    waitAfterScroll = Duration.ZERO,
                    manualLoginTimeout = Duration.ofSeconds(10),
                ),
                appUserRepository,
                articleService,
            ),
        )
        val driver = mock<WebDriver>()
        val options = mock<WebDriver.Options>()

        whenever(appUserRepository.findByEmail("admin@example.com")).thenReturn(
            AppUser(1L, "admin@example.com", Role.ADMIN),
        )
        whenever(driver.manage()).thenReturn(options)
        whenever(options.getCookieNamed("c_user")).thenReturn(null)
        whenever(options.getCookieNamed("xs")).thenReturn(null)
        whenever(driver.currentUrl).thenReturn("https://www.facebook.com/login")
        whenever(driver.windowHandles).thenReturn(setOf("main"))
        doNothing().whenever(driver).get(any())
        doReturn(driver).whenever(importer).openDriver()

        importer.startImport()
        waitUntil("facebook import to start") { importer.isImportRunning() }

        importer.terminateImport()
        waitUntil("facebook import to stop") { !importer.isImportRunning() }

        verify(importer).openDriver()
        verify(driver, never()).quit()
    }

    @Test
    fun `shutdown detaches reusable firefox driver without quitting the browser`() {
        val importer = spy(
            FacebookProfileArticleImporter(
                FacebookImportProperties(
                    enabled = true,
                    username = "admin@example.com",
                    password = "secret",
                    scrolls = 0,
                    waitAfterPageOpen = Duration.ZERO,
                    waitAfterLogin = Duration.ZERO,
                    waitAfterScroll = Duration.ZERO,
                    manualLoginTimeout = Duration.ofSeconds(1),
                    browser = FacebookImportProperties.Browser.FIREFOX,
                    headless = false,
                    reuseBrowserAcrossRestarts = true,
                ),
                appUserRepository,
                articleService,
            ),
        )
        val driver = mock<WebDriver>()
        val options = mock<WebDriver.Options>()

        whenever(appUserRepository.findByEmail("admin@example.com")).thenReturn(
            AppUser(1L, "admin@example.com", Role.ADMIN),
        )
        whenever(driver.manage()).thenReturn(options)
        whenever(options.getCookieNamed("c_user")).thenReturn(Cookie("c_user", "123"))
        whenever(options.getCookieNamed("xs")).thenReturn(Cookie("xs", "abc"))
        whenever(driver.currentUrl).thenReturn("https://www.facebook.com/admin.example")
        whenever(driver.windowHandles).thenReturn(setOf("main"))
        whenever(driver.windowHandle).thenReturn("main")
        doNothing().whenever(driver).get(any())
        whenever(driver.findElements(any())).thenReturn(emptyList())
        doReturn(driver).whenever(importer).openDriver()

        importer.runImport("run-shutdown")
        importer.shutdown()

        verify(driver, never()).quit()
    }

    @Test
    fun `openDriver reuses saved firefox session when its window is alive`(@TempDir tempDir: Path) {
        val sessionId = "existing-session"
        val requests = Collections.synchronizedList(mutableListOf<String>())
        val server = HttpServer.create(InetSocketAddress(0), 0)
        server.createContext("/") { exchange ->
            requests += "${exchange.requestMethod} ${exchange.requestURI.path}"
            when (exchange.requestURI.path) {
                "/session/$sessionId/window/handles" -> exchange.respondJson("""{"value":["main"]}""")
                "/session/$sessionId/window" -> exchange.respondJson("""{"value":"main"}""")
                "/session/$sessionId/url" -> exchange.respondJson("""{"value":"https://www.facebook.com/profile"}""")
                else -> exchange.sendResponseHeaders(404, -1)
            }
        }
        server.start()
        try {
            val sessionFile = tempDir.resolve("firefox-session.properties")
            Properties().apply {
                setProperty("browser", FacebookImportProperties.Browser.FIREFOX.name)
                setProperty("serverUrl", "http://127.0.0.1:${server.address.port}")
                setProperty("sessionId", sessionId)
            }.let { values ->
                Files.newOutputStream(sessionFile).use { output -> values.store(output, "test") }
            }
            val importer = FacebookProfileArticleImporter(
                FacebookImportProperties(
                    browser = FacebookImportProperties.Browser.FIREFOX,
                    headless = false,
                    reuseBrowserAcrossRestarts = true,
                    driverSessionFile = sessionFile.toString(),
                ),
                appUserRepository,
                articleService,
            )

            val driver = importer.openDriver()

            assertEquals("https://www.facebook.com/profile", driver.currentUrl)
            assertTrue(requests.contains("GET /session/$sessionId/window/handles"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `startImport rejects a second run while the first is still active`() {
        val importer = spy(
            FacebookProfileArticleImporter(
                FacebookImportProperties(
                    enabled = true,
                    username = "admin@example.com",
                    password = "",
                    scrolls = 0,
                    waitAfterPageOpen = Duration.ZERO,
                    waitAfterScroll = Duration.ZERO,
                    manualLoginTimeout = Duration.ofSeconds(10),
                ),
                appUserRepository,
                articleService,
            ),
        )
        val driver = mock<WebDriver>()
        val options = mock<WebDriver.Options>()

        whenever(appUserRepository.findByEmail("admin@example.com")).thenReturn(
            AppUser(1L, "admin@example.com", Role.ADMIN),
        )
        whenever(driver.manage()).thenReturn(options)
        whenever(options.getCookieNamed("c_user")).thenReturn(null)
        whenever(options.getCookieNamed("xs")).thenReturn(null)
        whenever(driver.currentUrl).thenReturn("https://www.facebook.com/login")
        whenever(driver.windowHandles).thenReturn(setOf("main"))
        doNothing().whenever(driver).get(any())
        doReturn(driver).whenever(importer).openDriver()

        importer.startImport()
        waitUntil("facebook import to start") { importer.isImportRunning() }

        assertTrue(
            runCatching { importer.startImport() }
                .exceptionOrNull() is FacebookImportAlreadyRunningException,
        )

        importer.terminateImport()
        waitUntil("facebook import to stop") { !importer.isImportRunning() }
    }

    @Test
    fun `login required event is emitted and manual login timeout records failed run`() {
        val eventPublisher: ApplicationEventPublisher = mock()
        val importer = spy(
            FacebookProfileArticleImporter(
                FacebookImportProperties(
                    enabled = true,
                    username = "",
                    password = "",
                    scrolls = 0,
                    waitAfterPageOpen = Duration.ZERO,
                    waitAfterScroll = Duration.ZERO,
                    manualLoginTimeout = Duration.ZERO,
                ),
                appUserRepository,
                articleService,
                proposalClient,
                eventPublisher,
            ),
        )
        val driver = mock<WebDriver>()
        val options = mock<WebDriver.Options>()

        whenever(driver.manage()).thenReturn(options)
        whenever(options.getCookieNamed("c_user")).thenReturn(null)
        whenever(options.getCookieNamed("xs")).thenReturn(null)
        whenever(driver.currentUrl).thenReturn("https://www.facebook.com/login")
        whenever(driver.windowHandles).thenReturn(setOf("main"))
        whenever(driver.windowHandle).thenReturn("main")
        doNothing().whenever(driver).get(any())
        doReturn(driver).whenever(importer).openDriver()

        assertThrows(Exception::class.java) {
            importer.runImport("run-login", FacebookImportTrigger.SCHEDULED)
        }

        val loginRequiredCaptor = argumentCaptor<FacebookImportLoginRequiredRequest>()
        verify(proposalClient, times(2)).recordLoginRequired(eq("run-login"), loginRequiredCaptor.capture())
        assertEquals(FacebookImportTrigger.SCHEDULED, loginRequiredCaptor.firstValue.trigger)
        assertFalse(loginRequiredCaptor.firstValue.timedOut)
        assertEquals(FacebookImportTrigger.SCHEDULED, loginRequiredCaptor.secondValue.trigger)
        assertTrue(loginRequiredCaptor.secondValue.timedOut)
        assertTrue(loginRequiredCaptor.secondValue.timeoutMessage?.endsWith("within PT0S") == true)

        val completionCaptor = argumentCaptor<FacebookImportRunCompletionRequest>()
        verify(proposalClient).completeRun(eq("run-login"), completionCaptor.capture())
        assertEquals(FacebookImportRunStatus.FAILED, completionCaptor.firstValue.status)
        assertEquals(0, completionCaptor.firstValue.discoveredCount)
        assertEquals(0, completionCaptor.firstValue.submittedCount)
        assertEquals(0, completionCaptor.firstValue.skippedExistingCount)
        assertEquals(0, completionCaptor.firstValue.failedCount)
    }

    @Test
    fun `manual login completion lets the batch import continue`() {
        val eventPublisher: ApplicationEventPublisher = mock()
        val importer = spy(
            FacebookProfileArticleImporter(
                FacebookImportProperties(
                    enabled = true,
                    username = "",
                    password = "",
                    scrolls = 0,
                    waitAfterPageOpen = Duration.ZERO,
                    waitAfterScroll = Duration.ZERO,
                    manualLoginTimeout = Duration.ofSeconds(1),
                ),
                appUserRepository,
                articleService,
                proposalClient,
                eventPublisher,
            ),
        )
        val driver = mock<WebDriver>()
        val options = mock<WebDriver.Options>()
        val emailField = mock<WebElement>()
        val passwordField = mock<WebElement>()

        whenever(driver.manage()).thenReturn(options)
        whenever(options.getCookieNamed("c_user")).thenReturn(null, Cookie("c_user", "123"))
        whenever(options.getCookieNamed("xs")).thenReturn(Cookie("xs", "abc"))
        whenever(driver.currentUrl).thenReturn("https://www.facebook.com/home")
        whenever(driver.pageSource).thenReturn("")
        whenever(driver.windowHandles).thenReturn(setOf("main"))
        whenever(driver.windowHandle).thenReturn("main")
        doNothing().whenever(driver).get(any())
        whenever(driver.findElement(any())).thenReturn(emailField, passwordField)
        doReturn(driver).whenever(importer).openDriver()

        importer.runImport("run-manual-login", FacebookImportTrigger.MANUAL)

        val loginRequiredCaptor = argumentCaptor<FacebookImportLoginRequiredRequest>()
        verify(proposalClient).recordLoginRequired(eq("run-manual-login"), loginRequiredCaptor.capture())
        assertEquals(FacebookImportTrigger.MANUAL, loginRequiredCaptor.firstValue.trigger)

        val completionCaptor = argumentCaptor<FacebookImportRunCompletionRequest>()
        verify(proposalClient).completeRun(eq("run-manual-login"), completionCaptor.capture())
        assertEquals(FacebookImportRunStatus.FINISHED, completionCaptor.firstValue.status)
    }

    @Test
    fun `startImport submits discovered candidates as proposals instead of creating articles`() {
        val importer = spy(
            FacebookProfileArticleImporter(
                FacebookImportProperties(
                    enabled = true,
                    username = "admin@example.com",
                    password = "secret",
                    scrolls = 2,
                    waitAfterPageOpen = Duration.ZERO,
                    waitAfterScroll = Duration.ZERO,
                    manualLoginTimeout = Duration.ofSeconds(1),
                ),
                appUserRepository,
                articleService,
                proposalClient,
            ),
        )
        val driver = mock<WebDriver>()
        val options = mock<WebDriver.Options>()
        val body = mock<WebElement>()
        val post = mock<WebElement>()
        val selectedUrl = "https://www.facebook.com/reel/2758125771253657/"

        whenever(driver.manage()).thenReturn(options)
        whenever(options.getCookieNamed("c_user")).thenReturn(Cookie("c_user", "123"))
        whenever(options.getCookieNamed("xs")).thenReturn(Cookie("xs", "abc"))
        whenever(driver.currentUrl).thenReturn("https://www.facebook.com/admin.example")
        whenever(driver.windowHandles).thenReturn(setOf("main"))
        whenever(driver.windowHandle).thenReturn("main")
        doNothing().whenever(driver).get(any())
        whenever(driver.findElement(any())).thenReturn(body)
        whenever(driver.findElements(any())).thenAnswer { invocation ->
            val selector = invocation.arguments.first().toString()
            if (selector.contains("See original")) emptyList<WebElement>() else listOf(post)
        }
        whenever(post.text).thenReturn("Co za dzban żółć $selectedUrl")
        whenever(post.findElements(any())).thenReturn(emptyList())
        doReturn(driver).whenever(importer).openDriver()
        whenever(proposalClient.existsByArticleUrl(selectedUrl)).thenReturn(false)
        whenever(proposalClient.submitBatch(any())).thenReturn(
            FacebookProposalBatchResponse("run-1", submitted = 1, skippedExisting = 0),
        )

        importer.startImport()
        waitUntil("facebook import to finish") { !importer.isImportRunning() }

        val requestCaptor = argumentCaptor<FacebookProposalBatchRequest>()
        verify(proposalClient).submitBatch(requestCaptor.capture())
        assertEquals(1, requestCaptor.firstValue.proposals.size)
        assertEquals(selectedUrl, requestCaptor.firstValue.proposals.single().articleUrl)
        assertEquals("pl", requestCaptor.firstValue.proposals.single().language)
        val batchLogs = requestCaptor.firstValue.logs.orEmpty()
        assertTrue(batchLogs.contains("action=proposal-submit"))
        assertTrue(batchLogs.contains("selectedUrl=$selectedUrl"))
        assertTrue(batchLogs.contains("candidateText:"))
        val progressCaptor = argumentCaptor<FacebookImportProgressRequest>()
        verify(proposalClient, atLeastOnce()).recordProgress(any(), progressCaptor.capture())
        assertTrue(
            progressCaptor.allValues.any {
                it.detail?.matches(Regex("""Facebook discovery post \d+/\d+:""")) == true
            },
        )
        assertTrue(
            progressCaptor.allValues.any {
                it.detail?.matches(Regex("""Facebook import discovery pass \d+/\d+ scroll \d+/\d+""")) == true
            },
        )
        val completionCaptor = argumentCaptor<FacebookImportRunCompletionRequest>()
        verify(proposalClient).completeRun(any(), completionCaptor.capture())
        val completionLogs = completionCaptor.firstValue.logs.orEmpty()
        assertTrue(completionLogs.contains("action=proposal-submit"))
        assertTrue(completionLogs.contains("selectedUrl=$selectedUrl"))
        assertTrue(completionLogs.contains("Facebook import finished: 1 discovered, 1 submitted"))
        verify(articleService, never()).create(any(), any())
    }

    @Test
    fun `expandSeeOriginalLinks clicks a stable matching control only once`() {
        val importer = FacebookProfileArticleImporter(
            FacebookImportProperties(waitAfterScroll = Duration.ZERO),
            appUserRepository,
            articleService,
        )
        val driver = mock<WebDriver>()
        val seeOriginalControl = mock<WebElement>()

        whenever(driver.findElements(any())).thenReturn(listOf(seeOriginalControl))

        FacebookProfileArticleImporter::class.java
            .getDeclaredMethod("expandSeeOriginalLinks", WebDriver::class.java)
            .apply { isAccessible = true }
            .invoke(importer, driver)

        verify(driver, times(1)).findElements(any())
        verify(seeOriginalControl, times(1)).click()
    }

    @Test
    fun `post container collection continues when one facebook selector times out`() {
        val importer = FacebookProfileArticleImporter(
            FacebookImportProperties(waitAfterScroll = Duration.ZERO),
            appUserRepository,
            articleService,
        )
        val driver = mock<WebDriver>()
        val post = mock<WebElement>()

        whenever(driver.findElements(any())).thenAnswer { invocation ->
            val selector = invocation.arguments.first() as By
            if (selector.toString().contains("FeedUnit_")) {
                throw TimeoutException("java.util.concurrent.TimeoutException")
            }
            if (selector.toString().contains("role='article'")) listOf(post) else emptyList()
        }

        val posts = FacebookProfileArticleImporter::class.java
            .getDeclaredMethod("collectPostContainers", WebDriver::class.java)
            .apply { isAccessible = true }
            .invoke(importer, driver) as List<*>

        assertEquals(listOf(post), posts)
    }

    @Test
    fun `article creation retries only transient facebook enrichment failures`() {
        val importer = FacebookProfileArticleImporter(
            FacebookImportProperties(),
            appUserRepository,
            articleService,
        )
        val method = importer.javaClass.getDeclaredMethod(
            "retryDelayForArticleCreateFailure",
            org.springframework.web.client.RestClientResponseException::class.java,
            Int::class.javaPrimitiveType,
        )
        method.isAccessible = true
        val transientFailure = HttpClientErrorException.create(
            HttpStatus.UNPROCESSABLE_ENTITY,
            "Unprocessable Content",
            HttpHeaders.EMPTY,
            """{"detail":"URL enrichment failed: target returned HTTP 400 for 'https://www.facebook.com/photo/?fbid=1'"}"""
                .toByteArray(StandardCharsets.UTF_8),
            StandardCharsets.UTF_8,
        )
        val permanentFailure = HttpClientErrorException.create(
            HttpStatus.UNPROCESSABLE_ENTITY,
            "Unprocessable Content",
            HttpHeaders.EMPTY,
            """{"detail":"URL enrichment failed: target returned HTTP 404 for 'https://example.com/missing'"}"""
                .toByteArray(StandardCharsets.UTF_8),
            StandardCharsets.UTF_8,
        )

        assertEquals(Duration.ofSeconds(10), method.invoke(importer, transientFailure, 1))
        assertEquals(Duration.ofSeconds(60), method.invoke(importer, transientFailure, 2))
        assertNull(method.invoke(importer, transientFailure, 3))
        assertNull(method.invoke(importer, permanentFailure, 1))
    }

    @Test
    fun `article creation retries transient remote transport failures`() {
        val importer = FacebookProfileArticleImporter(
            FacebookImportProperties(),
            appUserRepository,
            articleService,
        )
        val method = importer.javaClass.getDeclaredMethod(
            "retryDelayForArticleCreateFailure",
            RestClientException::class.java,
            Int::class.javaPrimitiveType,
        )
        method.isAccessible = true
        val timeoutFailure = ResourceAccessException("I/O error on POST request: Request cancelled")

        assertEquals(Duration.ofSeconds(10), method.invoke(importer, timeoutFailure, 1))
        assertEquals(Duration.ofSeconds(60), method.invoke(importer, timeoutFailure, 2))
        assertNull(method.invoke(importer, timeoutFailure, 3))
    }

    @Test
    fun `import failure reason includes remote problem detail`() {
        val importer = FacebookProfileArticleImporter(
            FacebookImportProperties(),
            appUserRepository,
            articleService,
        )
        val method = importer.javaClass.getDeclaredMethod("importFailureReason", Exception::class.java)
        method.isAccessible = true
        val failure = HttpClientErrorException.create(
            HttpStatus.UNPROCESSABLE_ENTITY,
            "Unprocessable Content",
            HttpHeaders.EMPTY,
            """{"detail":"URL enrichment failed: target returned HTTP 400 for 'https://www.facebook.com/photo/?fbid=1'"}"""
                .toByteArray(StandardCharsets.UTF_8),
            StandardCharsets.UTF_8,
        )

        assertEquals(
            "remote API returned HTTP 422 - URL enrichment failed: target returned HTTP 400 for 'https://www.facebook.com/photo/?fbid=1'",
            method.invoke(importer, failure),
        )
    }

    @Test
    fun `facebook import sends the dzban name without using the marker as a quote`() {
        val importer = FacebookProfileArticleImporter(
            FacebookImportProperties(markerPhrase = "co za dzban", language = "pl"),
            appUserRepository,
            articleService,
        )
        whenever(articleService.create(any(), any())).thenReturn(
            Article(
                id = 41L,
                url = "https://example.com/article",
                language = "pl",
                createdByUserId = 7L,
            ),
        )
        val candidateClass = Class.forName(
            "pl.bnowakowski.cozadzban.facebookimport.FacebookProfileArticleImporter\$FacebookPostCandidate",
        )
        val constructor = candidateClass.getDeclaredConstructor(
            String::class.java,
            String::class.java,
            String::class.java,
            String::class.java,
            String::class.java,
        )
        constructor.isAccessible = true
        val candidate = constructor.newInstance(
            "https://example.com/article",
            "co za dzban=Jan Kowalski",
            "https://www.facebook.com/source/posts/123",
            "pl",
            "Jan Kowalski",
        )
        val method = importer.javaClass.getDeclaredMethod("createArticle", candidateClass, Long::class.javaPrimitiveType)
        method.isAccessible = true

        method.invoke(importer, candidate, 7L)

        val inputCaptor = argumentCaptor<ArticleInput>()
        verify(articleService).create(inputCaptor.capture(), org.mockito.kotlin.eq(7L))
        assertNull(inputCaptor.firstValue.quote)
        assertEquals("Jan Kowalski", inputCaptor.firstValue.dzban)
    }

    @Test
    fun `facebook marker phrase is not sent to remote article api for linked article`() {
        var requestBody = ""
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/articles") { exchange ->
            requestBody = exchange.requestBody.readBytes().toString(StandardCharsets.UTF_8)
            assertEquals("test-machine-key", exchange.requestHeaders.getFirst("X-CoZaDzban-M2M-Key"))
            exchange.respondJson(
                """
                {
                  "id": 42,
                  "url": "https://tvn24.pl/biznes/ze-swiata/donald-trump-pytany-o-tajwan-powiedzialem-ze-nie-rozmawiam-o-tym-st9050825",
                  "language": "pl",
                  "title": "TVN24 article",
                  "thumbnail": null,
                  "favicon": null,
                  "lead": null,
                  "quote": null,
                  "aiSummary": null,
                  "publishedAt": null,
                  "createdAt": null,
                  "createdBy": null
                }
                """.trimIndent(),
            )
        }
        server.start()
        try {
            val importer = FacebookProfileArticleImporter(
                FacebookImportProperties(
                    markerPhrase = "co za dzban",
                    translatedMarkerPhrase = "what a pitcher",
                    language = "pl",
                    targetApiBaseUrl = "http://127.0.0.1:${server.address.port}",
                    targetApiKey = "test-machine-key",
                ),
                appUserRepository,
                articleService,
            )
            val candidateClass = Class.forName(
                "pl.bnowakowski.cozadzban.facebookimport.FacebookProfileArticleImporter\$FacebookPostCandidate",
            )
            val constructor = candidateClass.getDeclaredConstructor(
                String::class.java,
                String::class.java,
                String::class.java,
                String::class.java,
                String::class.java,
            )
            constructor.isAccessible = true
            val candidate = constructor.newInstance(
                "https://tvn24.pl/biznes/ze-swiata/donald-trump-pytany-o-tajwan-powiedzialem-ze-nie-rozmawiam-o-tym-st9050825",
                "Co za dzban What a pitcher https://tvn24.pl/biznes/ze-swiata/donald-trump-pytany-o-tajwan-powiedzialem-ze-nie-rozmawiam-o-tym-st9050825",
                "https://www.facebook.com/source/posts/123",
                "pl",
                null,
            )
            val method = importer.javaClass.getDeclaredMethod("createArticle", candidateClass, Long::class.javaPrimitiveType)
            method.isAccessible = true

            method.invoke(importer, candidate, 7L)

            assertFalse(requestBody.contains("co za dzban", ignoreCase = true))
            assertFalse(requestBody.contains("what a pitcher", ignoreCase = true))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `remote article api read timeout is configurable`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/articles") { exchange ->
            Thread.sleep(1_000)
            runCatching {
                exchange.respondJson(
                    """
                    {
                      "id": 43,
                      "url": "https://example.com/slow",
                      "language": "pl",
                      "title": "Slow article",
                      "thumbnail": null,
                      "favicon": null,
                      "lead": null,
                      "quote": null,
                      "aiSummary": null,
                      "publishedAt": null,
                      "createdAt": null,
                      "createdBy": null
                    }
                    """.trimIndent(),
                )
            }
        }
        server.start()
        try {
            val importer = FacebookProfileArticleImporter(
                FacebookImportProperties(
                    language = "pl",
                    targetApiBaseUrl = "http://127.0.0.1:${server.address.port}",
                    targetApiKey = "test-machine-key",
                    targetApiReadTimeout = Duration.ofMillis(100),
                ),
                appUserRepository,
                articleService,
            )
            val candidateClass = Class.forName(
                "pl.bnowakowski.cozadzban.facebookimport.FacebookProfileArticleImporter\$FacebookPostCandidate",
            )
            val constructor = candidateClass.getDeclaredConstructor(
                String::class.java,
                String::class.java,
                String::class.java,
                String::class.java,
                String::class.java,
            )
            constructor.isAccessible = true
            val candidate = constructor.newInstance(
                "https://example.com/slow",
                "Co za dzban What a pitcher https://example.com/slow",
                "https://www.facebook.com/source/posts/123",
                "pl",
                null,
            )
            val method = importer.javaClass.getDeclaredMethod("createArticle", candidateClass, Long::class.javaPrimitiveType)
            method.isAccessible = true

            val exception = runCatching { method.invoke(importer, candidate, 7L) }.exceptionOrNull()

            assertTrue(exception?.cause is ResourceAccessException)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `failed url summary prints unique urls on separate lines`() {
        val importer = FacebookProfileArticleImporter(
            FacebookImportProperties(),
            appUserRepository,
            articleService,
        )
        val method = importer.javaClass.getDeclaredMethod("formatFailedUrls", List::class.java)
        method.isAccessible = true

        assertEquals(
            "https://example.com/a\nhttps://example.com/b",
            method.invoke(
                importer,
                listOf(
                    "https://example.com/a",
                    "https://example.com/b",
                    "https://example.com/a",
                ),
            ),
        )
    }

    @Test
    fun `rejected artifact filename contains timestamp import id and candidate id`() {
        val importer = FacebookProfileArticleImporter(
            FacebookImportProperties(),
            appUserRepository,
            articleService,
        )
        val method = importer.javaClass.getDeclaredMethod(
            "rejectedCandidateArtifactFilename",
            Instant::class.java,
            String::class.java,
            String::class.java,
        )
        method.isAccessible = true

        val filename = method.invoke(
            importer,
            Instant.parse("2026-05-15T19:42:31.123Z"),
            "facebook-import-20260515T194231Z-7",
            "facebook-import-candidate-42",
        ) as String

        // 19:42:31.123 UTC is 21:42:31.123 in Warsaw (CEST, +0200).
        assertTrue(filename.startsWith("20260515T214231123+0200_"))
        assertTrue(filename.contains("facebook-import-20260515T194231Z-7"))
        assertTrue(filename.contains("facebook-import-candidate-42"))
        assertTrue(filename.endsWith("_rejected-url.json"))
        assertFalse(filename.contains(":"))
        assertFalse(filename.contains("/"))
    }

    @Test
    fun `rejected candidate writes one debug artifact`(@TempDir tempDir: Path) {
        val importer = FacebookProfileArticleImporter(
            FacebookImportProperties(rejectionArtifactDir = tempDir.toString()),
            appUserRepository,
            articleService,
        )
        val candidateClass = Class.forName(
            "pl.bnowakowski.cozadzban.facebookimport.FacebookProfileArticleImporter\$FacebookPostCandidate",
        )
        val constructor = candidateClass.getDeclaredConstructor(
            String::class.java,
            String::class.java,
            String::class.java,
        )
        constructor.isAccessible = true
        val candidate = constructor.newInstance(
            "https://example.com/rejected",
            "full candidate text\nwith useful diagnostics",
            "https://www.facebook.com/source/posts/123",
        )
        val entry = candidateApprovalEntry(candidate, 3, "facebook-import-candidate-42")
        val method = importer.javaClass.getDeclaredMethod(
            "writeRejectedCandidateArtifact",
            String::class.java,
            Instant::class.java,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Class.forName(
                "pl.bnowakowski.cozadzban.facebookimport.FacebookProfileArticleImporter\$CandidateApprovalEntry",
            ),
        )
        method.isAccessible = true

        method.invoke(
            importer,
            "facebook-import-20260515T194231Z-7",
            Instant.parse("2026-05-15T19:42:31.123Z"),
            2,
            4,
            3,
            5,
            entry,
        )

        val artifacts = Files.list(tempDir).use { stream -> stream.toList() }
        assertEquals(1, artifacts.size)
        val artifact = artifacts.single()
        assertTrue(artifact.fileName.toString().contains("facebook-import-20260515T194231Z-7"))
        assertTrue(artifact.fileName.toString().contains("facebook-import-candidate-42"))
        val json = Files.readString(artifact)
        assertTrue(json.contains("\"facebookImportId\": \"facebook-import-20260515T194231Z-7\""))
        assertTrue(json.contains("\"candidateId\": \"facebook-import-candidate-42\""))
        assertTrue(json.contains("\"url\": \"https://example.com/rejected\""))
        assertTrue(json.contains("\"sourcePostUrl\": \"https://www.facebook.com/source/posts/123\""))
        assertTrue(json.contains("\"candidateText\": \"full candidate text\\nwith useful diagnostics\""))
        assertTrue(json.contains("\"reason\": \"USER_REJECTED\""))
        assertTrue(json.contains("\"discoveryPass\": 2"))
        assertTrue(json.contains("\"discoveryIndex\": 3"))
    }

    @Test
    fun `accepted candidate filtering does not write rejection artifacts`(@TempDir tempDir: Path) {
        val importer = FacebookProfileArticleImporter(
            FacebookImportProperties(rejectionArtifactDir = tempDir.toString()),
            appUserRepository,
            articleService,
        )
        val candidateClass = Class.forName(
            "pl.bnowakowski.cozadzban.facebookimport.FacebookProfileArticleImporter\$FacebookPostCandidate",
        )
        val constructor = candidateClass.getDeclaredConstructor(String::class.java, String::class.java)
        constructor.isAccessible = true
        val candidate = constructor.newInstance("https://example.com/a", "accepted text")
        val entries = listOf(candidateApprovalEntry(candidate, 1, "facebook-import-candidate-1"))
        val method = importer.javaClass.getDeclaredMethod(
            "approveCandidates",
            List::class.java,
            FacebookCandidateApprovalHandler::class.java,
        )
        method.isAccessible = true

        val approved = method.invoke(
            importer,
            entries,
            FacebookCandidateApprovalHandler { approvals -> approvals },
        ) as List<*>

        assertEquals(1, approved.size)
        assertEquals(0L, Files.list(tempDir).use { stream -> stream.count() })
    }

    @Test
    fun `rejected artifact write failure does not throw`(@TempDir tempDir: Path) {
        val notDirectory = tempDir.resolve("not-directory")
        Files.writeString(notDirectory, "blocks directory creation")
        val importer = FacebookProfileArticleImporter(
            FacebookImportProperties(rejectionArtifactDir = notDirectory.toString()),
            appUserRepository,
            articleService,
        )
        val candidateClass = Class.forName(
            "pl.bnowakowski.cozadzban.facebookimport.FacebookProfileArticleImporter\$FacebookPostCandidate",
        )
        val constructor = candidateClass.getDeclaredConstructor(String::class.java, String::class.java)
        constructor.isAccessible = true
        val candidate = constructor.newInstance("https://example.com/rejected", "candidate text")
        val entry = candidateApprovalEntry(candidate, 1, "facebook-import-candidate-1")
        val method = importer.javaClass.getDeclaredMethod(
            "writeRejectedCandidateArtifact",
            String::class.java,
            Instant::class.java,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Class.forName(
                "pl.bnowakowski.cozadzban.facebookimport.FacebookProfileArticleImporter\$CandidateApprovalEntry",
            ),
        )
        method.isAccessible = true

        assertDoesNotThrow {
            method.invoke(
                importer,
                "facebook-import-20260515T194231Z-7",
                Instant.parse("2026-05-15T19:42:31.123Z"),
                1,
                1,
                1,
                1,
                entry,
            )
        }
    }

    @Test
    fun `candidate approval rejects candidates before import`() {
        val importer = FacebookProfileArticleImporter(
            FacebookImportProperties(language = "pl"),
            appUserRepository,
            articleService,
        )
        val candidateClass = Class.forName(
            "pl.bnowakowski.cozadzban.facebookimport.FacebookProfileArticleImporter\$FacebookPostCandidate",
        )
        val constructor = candidateClass.getDeclaredConstructor(String::class.java, String::class.java)
        constructor.isAccessible = true
        val accepted = constructor.newInstance("https://example.com/a", "accepted text")
        val rejected = constructor.newInstance("https://example.com/b", "rejected text")
        val entries = listOf(
            candidateApprovalEntry(accepted, 1, "facebook-import-candidate-1"),
            candidateApprovalEntry(rejected, 2, "facebook-import-candidate-2"),
        )
        val method = importer.javaClass.getDeclaredMethod(
            "approveCandidates",
            List::class.java,
            FacebookCandidateApprovalHandler::class.java,
        )
        method.isAccessible = true

        val approved = method.invoke(
            importer,
            entries,
            FacebookCandidateApprovalHandler { approvals ->
                approvals.map { approval ->
                    if (approval.url == "https://example.com/b") {
                        approval.copy(decision = FacebookCandidateApprovalDecision.REJECT)
                    } else {
                        approval
                    }
                }
            },
        ) as List<*>

        assertEquals(1, approved.size)
        assertEquals("https://example.com/a", candidateUrl(approved.single()!!))
    }

    @Test
    fun `candidate approval carries changed language into approved candidate`() {
        val importer = FacebookProfileArticleImporter(
            FacebookImportProperties(language = "pl"),
            appUserRepository,
            articleService,
        )
        val candidateClass = Class.forName(
            "pl.bnowakowski.cozadzban.facebookimport.FacebookProfileArticleImporter\$FacebookPostCandidate",
        )
        val constructor = candidateClass.getDeclaredConstructor(String::class.java, String::class.java)
        constructor.isAccessible = true
        val candidate = constructor.newInstance("https://example.com/a", "accepted text")
        val entries = listOf(candidateApprovalEntry(candidate, 1, "facebook-import-candidate-1"))
        val method = importer.javaClass.getDeclaredMethod(
            "approveCandidates",
            List::class.java,
            FacebookCandidateApprovalHandler::class.java,
        )
        method.isAccessible = true

        val approved = method.invoke(
            importer,
            entries,
            FacebookCandidateApprovalHandler { approvals ->
                approvals.map { approval -> approval.copy(language = "en") }
            },
        ) as List<*>

        assertEquals("en", candidateLanguage(approved.single()!!))
    }


    @Test
    fun `candidate duplicate precheck uses article service`() {
        val importer = FacebookProfileArticleImporter(
            FacebookImportProperties(language = "pl"),
            appUserRepository,
            articleService,
        )
        val method = importer.javaClass.getDeclaredMethod("isAlreadyImportedCandidateUrl", String::class.java)
        method.isAccessible = true
        whenever(articleService.existsByUrl("https://example.com/existing")).thenReturn(true)

        assertTrue(method.invoke(importer, "https://example.com/existing") as Boolean)
    }

    @Test
    fun `candidate duplicate precheck uses remote article api when configured`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/articles") { exchange ->
            val url = queryParameters(exchange).getValue("existsUrl")
            assertEquals("https://www.facebook.com/photo/?fbid=1440551624785854&set=a.653758993465125", url)
            assertEquals("test-machine-key", exchange.requestHeaders.getFirst("X-CoZaDzban-M2M-Key"))
            exchange.respondJson("""{"exists":true}""")
        }
        server.start()
        try {
            val importer = FacebookProfileArticleImporter(
                FacebookImportProperties(
                    language = "pl",
                    targetApiBaseUrl = "http://127.0.0.1:${server.address.port}",
                    targetApiKey = "test-machine-key",
                ),
                appUserRepository,
                articleService,
            )
            val method = importer.javaClass.getDeclaredMethod("isAlreadyImportedCandidateUrl", String::class.java)
            method.isAccessible = true

            assertTrue(
                method.invoke(
                    importer,
                    "https://www.facebook.com/photo/?fbid=1440551624785854&set=a.653758993465125",
                ) as Boolean,
            )
            verify(articleService, never()).existsByUrl(any())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `remote candidate duplicate precheck sends canonical url without tracking parameters`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/articles") { exchange ->
            val url = queryParameters(exchange).getValue("existsUrl")
            assertEquals(
                "https://www.donald.pl/artykuly/xpjri33n/usa-odmawia-informacji-jak-i-dlaczego-przyjely-zbigniewa-ziobro",
                url,
            )
            assertEquals("test-machine-key", exchange.requestHeaders.getFirst("X-CoZaDzban-M2M-Key"))
            exchange.respondJson("""{"exists":true}""")
        }
        server.start()
        try {
            val importer = FacebookProfileArticleImporter(
                FacebookImportProperties(
                    language = "pl",
                    targetApiBaseUrl = "http://127.0.0.1:${server.address.port}",
                    targetApiKey = "test-machine-key",
                ),
                appUserRepository,
                articleService,
            )
            val method = importer.javaClass.getDeclaredMethod("isAlreadyImportedCandidateUrl", String::class.java)
            method.isAccessible = true

            assertTrue(
                method.invoke(
                    importer,
                    "https://www.donald.pl/artykuly/xpjri33n/usa-odmawia-informacji-jak-i-dlaczego-przyjely-zbigniewa-ziobro?fbclid=IwZXh0bgNhZW0CMTAAc3J0YwZhcHBfaWQQMjIyMDM5MTc4ODIwMDg5MgABHgL5Eaw80yWFXwfZKY3WWjuT8169l1VqXaCS4Wp048S_0jfZ2pB01LP_iIcP_aem_XIYeUC7az_DQbcwioeCioQ",
                ) as Boolean,
            )
            verify(articleService, never()).existsByUrl(any())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `remote candidate duplicate precheck fails closed when server check fails`() {
        val importer = FacebookProfileArticleImporter(
            FacebookImportProperties(
                language = "pl",
                targetApiBaseUrl = "http://127.0.0.1:1",
                targetApiKey = "test-machine-key",
            ),
            appUserRepository,
            articleService,
        )
        val method = importer.javaClass.getDeclaredMethod("isAlreadyImportedCandidateUrl", String::class.java)
        method.isAccessible = true

        assertTrue(method.invoke(importer, "https://www.donald.pl/artykuly/existing?fbclid=ignored") as Boolean)
        verify(articleService, never()).existsByUrl(any())
    }

    private fun queryParameters(exchange: HttpExchange): Map<String, String> =
        exchange.requestURI.rawQuery
            .orEmpty()
            .split("&")
            .filter { it.isNotBlank() }
            .associate { parameter ->
                val parts = parameter.split("=", limit = 2)
                val name = URLDecoder.decode(parts[0], StandardCharsets.UTF_8)
                val value = URLDecoder.decode(parts.getOrElse(1) { "" }, StandardCharsets.UTF_8)
                name to value
            }

    private fun HttpExchange.respondJson(body: String) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        responseHeaders.add("Content-Type", "application/json")
        sendResponseHeaders(200, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }

    private fun candidateApprovalEntry(candidate: Any, discoveryIndex: Int, candidateId: String): Any {
        val entryClass = Class.forName(
            "pl.bnowakowski.cozadzban.facebookimport.FacebookProfileArticleImporter\$CandidateApprovalEntry",
        )
        val constructor = entryClass.getDeclaredConstructor(
            Class.forName("pl.bnowakowski.cozadzban.facebookimport.FacebookProfileArticleImporter\$FacebookPostCandidate"),
            Int::class.javaPrimitiveType,
            FacebookCandidateApproval::class.java,
        )
        constructor.isAccessible = true
        return constructor.newInstance(
            candidate,
            discoveryIndex,
            FacebookCandidateApproval(
                url = candidateUrl(candidate),
                language = "pl",
                candidateId = candidateId,
                sourcePostUrl = candidateSourcePostUrl(candidate),
            ),
        )
    }

    private fun candidateUrl(candidate: Any): String {
        val getter = candidate.javaClass.getDeclaredMethod("getUrl")
        getter.isAccessible = true
        return getter.invoke(candidate) as String
    }

    private fun candidateLanguage(candidate: Any): String {
        val getter = candidate.javaClass.getDeclaredMethod("getLanguage")
        getter.isAccessible = true
        return getter.invoke(candidate) as String
    }

    private fun candidateSourcePostUrl(candidate: Any): String? {
        val getter = candidate.javaClass.getDeclaredMethod("getSourcePostUrl")
        getter.isAccessible = true
        return getter.invoke(candidate) as String?
    }

    private fun waitUntil(label: String, predicate: () -> Boolean) {
        val deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos()
        while (System.nanoTime() < deadline) {
            if (predicate()) return
            Thread.sleep(25)
        }
        throw AssertionError("Timed out waiting for $label")
    }
}
