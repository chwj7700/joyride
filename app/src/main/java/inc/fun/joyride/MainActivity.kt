package inc.`fun`.joyride

import android.Manifest
import android.animation.ValueAnimator
import android.app.AlertDialog
import android.app.StatusBarManager
import android.content.*
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.Icon
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.*
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.animation.DecelerateInterpolator
import android.widget.*
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.activity.ComponentActivity
import androidx.browser.auth.AuthTabIntent
import androidx.browser.customtabs.CustomTabsClient
import inc.`fun`.joyride.art.*
import inc.`fun`.joyride.skydive.SkydiveForeground
import inc.`fun`.joyride.skydive.CheckpointStore
import inc.`fun`.joyride.skydive.TaskArchive
import inc.`fun`.joyride.skydive.SessionMemory
import inc.`fun`.joyride.skydive.compactText
import inc.`fun`.joyride.skydive.SkydiveWindows
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import java.net.UnknownHostException

class MainActivity : ComponentActivity() {
    // Only the state-checked loopback request can authenticate the user.
    private val authTab = AuthTabIntent.registerActivityResultLauncher(this) { result ->
        if (result.resultCode == AuthTabIntent.RESULT_CANCELED) cancelCallback?.invoke()
    }
    private enum class Page { WELCOME, SIGN_IN, ACCESS, HOME }
    private val login by lazy { ChatLogin(applicationContext) }
    private val setup by lazy { getSharedPreferences("setup", MODE_PRIVATE) }
    private val live get() = SkydiveForeground.active != null
    private val connected get() = SkydiveWindows.instance != null
    private val controls by lazy { ComponentName(this, SkydiveWindows::class.java) }
    private val accessGuide = AccessGuide.current()
    // A service can still be enabled while Android is rebinding it after an update.
    private val controlsEnabled get() = connected || isServiceEnabled(contentResolver, controls)
    private val controlsWait = ControlsWait()
    private val main = Handler(Looper.getMainLooper())
    private val reconnectTimeout = Runnable { refresh() }
    private val back = OnBackInvokedCallback { goBack() }
    private lateinit var container: ScrollView
    private lateinit var pages: FrameLayout
    private val current get() = pages.getChildAt(pages.childCount - 1)
    private lateinit var page: Page
    private var unwrapped = false
    private var awaitingLogin = false
    private enum class AccessStep { INTRO, GUIDE, RETRY }
    private var accessStep = AccessStep.INTRO
    private var accessDenied = false
    private var widgetStart = false
    private var offerWidget = false
    private var pendingStart = false
    private var pendingTask = ""
    private var pendingRepeat = false
    private var pendingMemory = false
    private var pendingSave = false
    private var pendingResume: String? = null
    private var saveChoice: CheckBox? = null
    private val previewScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var preview: Job? = null
    private var memoryChoice: CheckBox? = null
    private var memorySession: String? = null
    private var beforeCompact: String? = null
    private var repeatChoice: CheckBox? = null
    private var editor: EditText? = null
    private var editingSession: String? = null
    private var followUpRequested: String? = null
    // A tile or widget start returns to the app underneath instead of the home screen.
    private var quickStart = false
    private var popup: PopupMenu? = null
    private var dialog: AlertDialog? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        container = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            setOnApplyWindowInsetsListener { v, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or
                    WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                val pad = ((windowManager.currentWindowMetrics.bounds.width() - safe.left - safe.right - dp(520)) / 2).coerceAtLeast(0)
                v.setPadding(safe.left + pad, safe.top, safe.right + pad, safe.bottom)
                insets
            }
        }
        pages = FrameLayout(this)
        container.addView(pages, MATCH_PARENT, MATCH_PARENT)
        setContentView(container)
        unwrapped = state?.getBoolean("unwrapped") == true
        awaitingLogin = state?.getBoolean("awaitingLogin") ?: signing
        accessStep = state?.getString("accessStep")?.let(AccessStep::valueOf) ?: AccessStep.INTRO
        pendingStart = state?.getBoolean("pendingStart") == true
        pendingTask = state?.getString("pendingTask").orEmpty()
        pendingRepeat = state?.getBoolean("pendingRepeat") == true
        pendingMemory = state?.getBoolean("pendingMemory") == true
        pendingSave = state?.getBoolean("pendingSave") == true
        pendingResume = state?.getString("pendingResume")
        quickStart = state?.getBoolean("quickStart") == true
        controlsWait.deadline = state?.getLong("controlsDeadline") ?: 0L
        accessDenied = state?.getBoolean("accessDenied") == true
        widgetStart = state?.getBoolean("widgetStart") ?: isWidgetStart(intent)
        val saved = state?.getString("page")?.let(Page::valueOf)
        show(when {
            live -> Page.HOME
            saved != null -> saved
            !setup.getBoolean("welcomed", false) -> Page.WELCOME
            !login.signedIn -> Page.SIGN_IN
            !setup.getBoolean("finished", false) -> Page.ACCESS
            else -> Page.HOME
        })
        if (state == null) followUpRequested = followUpId(intent)
        state?.getString("draft")?.let {
            if (state.getString("editingSession") == SkydiveForeground.active?.sessionId) {
                beforeCompact = state.getString("beforeCompact")
                composeCommand(quickStart, it, state.getBoolean("draftRepeat"), state.getBoolean("draftMemory"),
                    state.getBoolean("draftSave"))
            }
        }
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putString("page", page.name)
        out.putBoolean("unwrapped", (current as? WelcomeView)?.unwrapped ?: unwrapped)
        out.putBoolean("awaitingLogin", awaitingLogin)
        out.putString("accessStep", accessStep.name)
        out.putBoolean("accessDenied", accessDenied)
        out.putBoolean("widgetStart", widgetStart)
        out.putString("editingSession", editingSession)
        out.putBoolean("pendingStart", pendingStart)
        if (pendingStart) out.putString("pendingTask", pendingTask)
        out.putBoolean("pendingRepeat", pendingStart && pendingRepeat)
        out.putBoolean("pendingMemory", pendingStart && pendingMemory)
        out.putBoolean("pendingSave", pendingStart && pendingSave)
        if (pendingStart) out.putString("pendingResume", pendingResume)
        out.putBoolean("draftSave", saveChoice?.isChecked == true)
        out.putBoolean("draftMemory", memoryChoice?.isChecked == true)
        out.putBoolean("draftRepeat", repeatChoice?.isChecked == true)
        editor?.takeIf { it.length() <= MAX_DRAFT_LENGTH }?.let {
            out.putString("draft", it.text.toString())
            out.putString("beforeCompact", beforeCompact)
        }
        out.putBoolean("quickStart", quickStart)
        out.putLong("controlsDeadline", controlsWait.deadline)
    }

    private fun show(next: Page, rebuild: Boolean = false) {
        if (::page.isInitialized && page == next && !rebuild) return
        offerWidget = false
        page = next
        val intro = (current as? WelcomeView)?.takeIf {
            next == Page.SIGN_IN && it.width > 0 && ValueAnimator.areAnimatorsEnabled()
        }
        if (intro == null) pages.removeAllViews()
        val screen = when (next) {
            Page.WELCOME -> WelcomeView(this, unwrapped) {
                unwrapped = true
                setup.edit().putBoolean("welcomed", true).apply()
                show(Page.SIGN_IN)
            }
            Page.SIGN_IN -> SetupView(this, false, ::goBack, ::signIn) {}
            Page.ACCESS -> SetupView(this, true, ::goBack, ::enableAccess, ::skip)
            Page.HOME -> HomeView(this, {
                if (live) SkydiveForeground.active?.end() else startSession()
            }, { composeCommand() }, ::options) { browse(Uri.parse("https://discord.gg/qYBbGmwBhr")) }
        }
        pages.addView(screen, MATCH_PARENT, MATCH_PARENT)
        if (intro != null) {
            // Cover the greeting in place. Joy stays at his final pose until the new page passes.
            intro.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            screen.setBackgroundColor(Color.BLACK)
            screen.translationX = intro.width.toFloat()
            screen.animate().translationX(0f).setDuration(300).setInterpolator(DecelerateInterpolator())
                .withEndAction { pages.removeView(intro) }.start()
        }
        container.scrollTo(0, 0)
        onBackInvokedDispatcher.unregisterOnBackInvokedCallback(back)
        if (next == Page.SIGN_IN || next == Page.ACCESS)
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, back)
        refresh()
    }

    private fun goBack() {
        when (page) {
            Page.SIGN_IN -> { unwrapped = true; show(Page.WELCOME) }
            Page.ACCESS -> {
                if (accessStep != AccessStep.INTRO && controlsEnabled) return finishSetup()
                when (accessStep) {
                    AccessStep.RETRY -> showAccessGuide()
                    AccessStep.GUIDE -> {
                        accessStep = AccessStep.INTRO
                        show(Page.ACCESS, rebuild = true)
                    }
                    AccessStep.INTRO -> if (pendingStart) skip() else show(Page.SIGN_IN)
                }
            }
            else -> Unit
        }
    }

    private fun refresh() {
        if (memorySession != null && memorySession != SkydiveForeground.active?.sessionId) dialog?.dismiss()
        if (editor != null && editingSession != SkydiveForeground.active?.sessionId) dialog?.dismiss()
        if (page == Page.HOME && denialPending && !live) {
            denialPending = false
            accessDenied = true
            widgetStart = false
            pendingStart = false
            pendingTask = ""
            controlsWait.deadline = 0L
            awaitingLogin = false
            signInError = null
            offerWidget = false
        }
        if (page == Page.SIGN_IN && awaitingLogin && login.signedIn) {
            awaitingLogin = false
            return show(Page.ACCESS)
        }
        if ((page == Page.ACCESS || page == Page.HOME) && !login.signedIn && !live) {
            pendingStart = false
            pendingTask = ""
            controlsWait.deadline = 0L
            return show(Page.SIGN_IN)
        }
        if (page == Page.ACCESS && (accessStep != AccessStep.INTRO || pendingStart) && controlsEnabled) return finishSetup()
        when (val view = current) {
            is SetupView -> if (page == Page.SIGN_IN) {
                val title = "I'm powered by ChatGPT"
                if (finishingLogin) view.show(title, getString(R.string.sharing_notice), "Finishing sign-in…", busy = true)
                else if (signing) view.show(title, "Finish sign-in in your browser, then return here.",
                    if (browserUrl == null) "Opening sign-in…" else "Continue sign-in", busy = browserUrl == null)
                else view.show(title,
                    signInError ?: getString(R.string.sharing_notice),
                    if (login.signedIn) "Continue" else "Sign in with ChatGPT")
            } else {
                val title = "I can use any app you ask me to"
                val controls = getString(R.string.controls_name)
                if (controlsEnabled) view.show(title, "You can turn off $controls in Accessibility at any time.", "Continue")
                else if (accessStep != AccessStep.INTRO)
                    view.showAccessHelp(accessStep == AccessStep.RETRY, ::openAppInfo, ::showAccessGuide, accessGuide)
                else view.show(title, getString(R.string.enable_controls, controls),
                    "Enable app access", canSkip = true)
            }
            is HomeView -> {
                if ((accessDenied || awaitingLogin) && !live) {
                    if (signing || (accessDenied && (!awaitingLogin || signInError != null))) {
                        return view.showAccount(signing, finishingLogin, browserUrl != null, signInError, ::signIn)
                    }
                    message = signInError.orEmpty()
                    awaitingLogin = false
                    accessDenied = false
                }
                if (controlsWait.deadline != 0L && visible.value === this) {
                    main.removeCallbacks(reconnectTimeout)
                    when (controlsWait.advance(SystemClock.uptimeMillis(), connected, controlsEnabled)) {
                        ControlsWait.Result.ENABLE -> return show(Page.ACCESS)
                        ControlsWait.Result.WAIT -> main.postAtTime(reconnectTimeout, controlsWait.deadline)
                        ControlsWait.Result.READY -> requestSessionPermissions()
                        ControlsWait.Result.TIMEOUT -> {
                            pendingStart = false
                            pendingTask = ""
                            message = getString(R.string.controls_timeout)
                        }
                        ControlsWait.Result.IDLE -> Unit
                    }
                }
                if (!widgetStart && !live && !pendingStart && message.isEmpty() && visible.value === this) {
                    offerWidget = offerWidget || StartWidget.takeOffer(this, setup)
                }
                val status = when {
                    controlsWait.deadline != 0L -> getString(R.string.controls_wait)
                    CheckpointStore.saveFailed && message.isEmpty() -> getString(R.string.checkpoint_failed)
                    else -> message
                }
                view.show(live, pendingStart, status, if (offerWidget) ::addWidget else null,
                    cancelRepeat = SkydiveForeground.active?.takeIf { it.repeating }?.let { it::cancelRepeat },
                    resumeTask = if (!live && !pendingStart && CheckpointStore.exists(this)) ::reviewTask else null)
            }
        }
    }

    private fun browse(uri: Uri) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "A web browser is required.", Toast.LENGTH_LONG).show()
        }
    }

    private fun openSignIn(uri: Uri): Boolean {
        val browser = CustomTabsClient.getPackageName(this, null)
        if (browser != null && CustomTabsClient.isAuthTabSupported(this, browser)) {
            val tab = AuthTabIntent.Builder().build()
            tab.intent.setPackage(browser)
            try {
                tab.launch(authTab, uri, ChatLogin.RETURN_SCHEME)
                return true
            } catch (_: ActivityNotFoundException) {
                // The browser may have changed since the capability check.
            }
        }
        startActivity(Intent(Intent.ACTION_VIEW, uri))
        return false
    }

    private fun signIn() {
        val switching = page == Page.HOME
        if (!switching && login.signedIn) return show(Page.ACCESS)
        awaitingLogin = true
        if (signing) {
            try {
                browserUrl?.let { openSignIn(it) }
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(this, "A web browser is required.", Toast.LENGTH_LONG).show()
            }
            return
        }
        signing = true
        signInError = null
        refresh()
        val auth = login
        val app = applicationContext
        val service = Intent(app, SignInService::class.java)
        fun finishCallback() {
            if (cancelCallback == null) return
            cancelCallback = null
            browserUrl = null
            app.stopService(service)
        }
        loginScope.launch {
            val failure = runCatching {
                auth.login(switching = switching, openBrowser = { uri, cancel ->
                    withContext(Dispatchers.Main) {
                        val activity = awaitActivity()
                        activity.startForegroundService(service)
                        cancelCallback = cancel
                        browserUrl = uri
                        activity.openSignIn(uri)
                    }
                }, awaitReturn = {
                    withContext(Dispatchers.Main) {
                        finishCallback()
                        finishingLogin = true
                        visible.value?.refresh()
                        awaitActivity()
                        Unit
                    }
                })
            }.exceptionOrNull()
            withContext(Dispatchers.Main) {
                finishCallback()
                signing = false
                finishingLogin = false
                signInError = when (failure) {
                    null -> null
                    is ActivityNotFoundException -> "A web browser is required."
                    is ChatLogin.Denied -> "Sign-in didn’t complete. Try again."
                    is UnknownHostException -> "Couldn’t reach OpenAI. Check your connection and try again."
                    is TimeoutCancellationException, is java.net.SocketTimeoutException -> "Sign-in timed out. Try again."
                    is ChatLogin.ExchangeFailed -> "OpenAI couldn’t complete sign-in (HTTP ${failure.status}). Try again."
                    else -> "Sign-in didn’t finish. Check your browser and try again."
                }
                if (failure != null) android.util.Log.w("Joyride", "Sign-in failed: " + failure.javaClass.simpleName)
                visible.value?.refresh()
            }
        }
    }

    private fun showAccessGuide() {
        accessStep = AccessStep.GUIDE
        refresh()
    }

    private fun openAppInfo() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            accessStep = AccessStep.RETRY
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "Touch and hold Joyride, then tap App info.", Toast.LENGTH_LONG).show()
        }
    }

    private fun enableAccess() {
        if (controlsEnabled) return finishSetup()
        try {
            // Stock Settings scrolls to and highlights this preference. Other Settings apps can ignore it.
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                .putExtra(":settings:fragment_args_key", controls.flattenToString()))
            accessStep = AccessStep.GUIDE
            val hint = if (accessGuide == AccessGuide.ANDROID) R.string.controls_hint else R.string.galaxy_hint
            Toast.makeText(this, getString(hint, getString(R.string.controls_name)),
                Toast.LENGTH_LONG).show()
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "Open Accessibility in Android Settings.", Toast.LENGTH_LONG).show()
        }
    }

    private fun skip() {
        pendingStart = false
        pendingTask = ""
        finishSetup()
    }

    private fun finishSetup() {
        accessStep = AccessStep.INTRO
        setup.edit().putBoolean("finished", true).apply()
        val resumeStart = pendingStart
        pendingStart = false
        show(Page.HOME)
        if (resumeStart) startSession(pendingTask, quickStart, pendingRepeat, pendingMemory, pendingSave, pendingResume)
    }

    private fun addWidget() {
        offerWidget = false
        refresh()
        if (!StartWidget.requestPin(this, setup)) {
            dialog = AlertDialog.Builder(this).setTitle(R.string.add_widget).setMessage(R.string.manual_widget)
                .setPositiveButton(android.R.string.ok, null).show()
        }
    }

    private fun addTile() {
        val manager = getSystemService(StatusBarManager::class.java)
        if (manager == null) {
            Toast.makeText(this, R.string.manual_tile, Toast.LENGTH_LONG).show()
            return
        }
        manager.requestAddTileService(
            ComponentName(this, StartTile::class.java),
            getString(R.string.app_name),
            Icon.createWithResource(this, R.drawable.notification_cursor),
            mainExecutor
        ) { result ->
            when (result) {
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED,
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> Unit
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED ->
                    Toast.makeText(this, R.string.tile_already_added, Toast.LENGTH_SHORT).show()
                else -> Toast.makeText(this, R.string.manual_tile, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun chooseSessionLimit() {
        val limit = SessionLimit(this)
        val labels = limit.choices.map {
            resources.getQuantityString(R.plurals.session_minutes, it, it)
        }.toTypedArray()
        dialog = AlertDialog.Builder(this)
            .setTitle(R.string.session_limit)
            .setSingleChoiceItems(labels, limit.choices.indexOf(limit.minutes)) { picker, index ->
                limit.minutes = limit.choices[index]
                picker.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun options(anchor: View) {
        if (pendingStart || signing || popup != null) return
        val options = PopupMenu(this, anchor, Gravity.END, 0, R.style.InstantPopupMenu)
        val session = SkydiveForeground.active
        if (session != null) {
            options.menu.add(R.string.session_memory).setOnMenuItemClickListener {
                if (SkydiveForeground.active === session) {
                    memorySession = session.sessionId
                    dialog = memoryDialog(session) {
                        if (dialog === it) {
                            memorySession = null
                            dialog = null
                        }
                    }
                }
                true
            }
            val current = session.muted
            if (current != null) options.menu.add(if (current) R.string.unmute_microphone else R.string.mute_microphone).setOnMenuItemClickListener {
                session.setMicrophoneMuted(!current)
                true
            }
            options.setOnDismissListener { popup = null }
            popup = options
            return options.show()
        }
        options.menu.add(R.string.session_limit).setOnMenuItemClickListener {
            chooseSessionLimit()
            true
        }
        options.menu.add(R.string.add_widget).setOnMenuItemClickListener {
            addWidget()
            true
        }
        options.menu.add(R.string.add_tile).setOnMenuItemClickListener {
            addTile()
            true
        }
        options.menu.add(R.string.text_shortcuts).apply {
            isCheckable = true
            isChecked = StartWidget.usesText(this@MainActivity)
            setOnMenuItemClickListener {
                setup.edit().putBoolean(TEXT_SHORTCUTS, !it.isChecked).apply()
                StartWidget.refresh(this@MainActivity)
                true
            }
        }
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            options.menu.add(R.string.replay_setup).setOnMenuItemClickListener {
                unwrapped = false
                show(Page.WELCOME)
                true
            }
        }
        if (!accessDenied) options.menu.add(R.string.switch_account).setOnMenuItemClickListener {
            signIn()
            true
        }
        options.menu.add(R.string.sign_out).setOnMenuItemClickListener {
            accessDenied = false
            awaitingLogin = false
            login.signOut()
            setup.edit().remove("finished").apply()
            message = ""
            show(Page.SIGN_IN)
            true
        }
        options.setOnDismissListener { popup = null }
        popup = options
        options.show()
    }

    private fun reviewTask() {
        fun available() = page == Page.HOME && login.signedIn && !live && !pendingStart &&
            !accessDenied && !signing && visible.value === this && dialog?.isShowing != true
        if (!available() || preview?.isActive == true) return
        val archive = TaskArchive(this)
        preview = previewScope.launch {
            val saved = withContext(Dispatchers.IO) { archive.read() }
            if (!available()) return@launch
            dialog = resumeDialog(saved, remove = {
                dialog = AlertDialog.Builder(this@MainActivity).setMessage(R.string.resume_delete_confirm)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.resume_delete) { _, _ ->
                        if (!live && !pendingStart && !signing) {
                            CheckpointStore.clear(applicationContext)
                            refresh()
                        }
                    }.show()
            }, resume = { revision, task ->
                if (available()) startSession(task, quick = true, remember = true, persist = true, resume = revision)
            })
            dialog?.setOnDismissListener { if (dialog === it) dialog = null }
        }
    }

    private fun composeCommand(quick: Boolean = false, draft: String = "", draftRepeat: Boolean = false,
                               draftMemory: Boolean = false, draftSave: Boolean = false) {
        if (page != Page.HOME || accessDenied || signing || pendingStart || editor != null) return
        val session = SkydiveForeground.active
        editingSession = session?.sessionId
        quickStart = quick
        val input = EditText(this).apply {
            hint = getString(R.string.command_hint)
            minLines = 2
            maxLines = 5
            gravity = Gravity.TOP or Gravity.START
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            setText(draft)
            setSelection(length())
        }
        editor = input
        val repeat = CheckBox(this).apply {
            setText(R.string.repeat_request)
            isChecked = draftRepeat
            filterTouchesWhenObscured = true
        }
        repeatChoice = repeat
        val remember = CheckBox(this).apply {
            setText(R.string.remember_requests)
            isChecked = draftMemory
            filterTouchesWhenObscured = true
            visibility = if (session == null) View.VISIBLE else View.GONE
        }
        memoryChoice = remember
        val save = saveChoice(remember, draftSave)
        saveChoice = save
        val compactStatus = TextView(this).apply {
            visibility = if (beforeCompact == null) View.GONE else View.VISIBLE
            setText(R.string.compact_review)
        }
        val warning = TextView(this).apply {
            setText(R.string.repeat_warning)
            visibility = if (draftRepeat) View.VISIBLE else View.GONE
        }
        repeat.setOnCheckedChangeListener { _, enabled -> warning.visibility = if (enabled) View.VISIBLE else View.GONE }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input, MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            addView(compactStatus, MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            addView(remember, MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            if (session == null) {
                addView(save, MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                saveExplanation(save, remember, CheckpointStore.exists(context))
            }
            addView(repeat, MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            addView(warning, MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val prompt = AlertDialog.Builder(this)
            .setTitle(if (session == null) R.string.type_command else R.string.follow_up)
            .setMessage(if (session == null) R.string.command_notice else R.string.follow_notice)
            .setView(ScrollView(this).apply { addView(panel) })
            .setNeutralButton(if (beforeCompact == null) R.string.compact_draft else R.string.restore_draft, null)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(if (session == null) R.string.send_command else R.string.send_follow, null)
            .setOnDismissListener {
                if (memoryChoice === remember) {
                    memoryChoice = null
                    saveChoice = null
                    beforeCompact = null
                }
                if (repeatChoice === repeat) repeatChoice = null
                if (editor === input) editor = null
                if (dialog === it) dialog = null
            }
            .create()
        dialog = prompt
        if (session != null) prompt.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        prompt.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        input.requestFocus()
        prompt.show()
        prompt.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { button ->
            val original = beforeCompact
            if (original != null) {
                input.setText(original)
                beforeCompact = null
                compactStatus.visibility = View.GONE
                (button as Button).setText(R.string.compact_draft)
            } else {
                val full = input.text.toString()
                if (full.length > MAX_DRAFT_LENGTH) {
                    input.error = getString(R.string.draft_too_long)
                    return@setOnClickListener
                }
                if (full.trim().length < 128) {
                    input.error = getString(R.string.draft_short)
                    return@setOnClickListener
                }
                beforeCompact = full
                input.setText(compactText(full, minOf(6144, full.trim().length / 2)))
                compactStatus.visibility = View.VISIBLE
                (button as Button).setText(R.string.restore_draft)
            }
            input.setSelection(0)
        }
        prompt.getButton(AlertDialog.BUTTON_POSITIVE).apply {
            filterTouchesWhenObscured = true
            setOnClickListener {
                val task = input.text.toString().trim { it.isWhitespace() || it == '\uFEFF' }
                when {
                    task.isEmpty() -> input.error = getString(R.string.command_empty)
                    task.length > MAX_COMMAND_LENGTH -> input.error = getString(R.string.command_long)
                    session !== SkydiveForeground.active -> prompt.dismiss()
                    session != null && !session.submit(task, repeat.isChecked) -> input.error = getString(R.string.follow_wait)
                    else -> {
                        editor = null
                        prompt.dismiss()
                        if (session == null) startSession(task, quick, repeat.isChecked, remember.isChecked, save.isChecked)
                        else moveTaskToBack(true)
                    }
                }
            }
        }
    }

    private fun startSession(task: String = "", quick: Boolean = false, repeat: Boolean = false,
                             remember: Boolean = false, persist: Boolean = false, resume: String? = null) {
        if (page != Page.HOME || accessDenied || signing || live || pendingStart) return
        quickStart = quick
        offerWidget = false
        message = ""
        if (!login.signedIn) return show(Page.SIGN_IN)
        pendingTask = task
        pendingRepeat = repeat
        pendingMemory = remember
        pendingSave = persist
        pendingResume = resume
        pendingStart = true
        controlsWait.begin(SystemClock.uptimeMillis())
        refresh()
    }

    private fun requestSessionPermissions() {
        if (!setup.getBoolean("notification_asked", false) &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            setup.edit().putBoolean("notification_asked", true).apply()
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), NOTIFICATIONS)
        } else if (pendingTask.isEmpty()) requestVoicePermissions() else share()
    }

    private fun requestVoicePermissions() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MICROPHONE)
        else share()
    }

    private fun share() {
        val manager = getSystemService(MediaProjectionManager::class.java)!!
        val prompt = if (Build.VERSION.SDK_INT >= 34) {
            manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            manager.createScreenCaptureIntent()
        }
        startActivityForResult(prompt, SCREEN)
    }

    override fun onRequestPermissionsResult(code: Int, names: Array<String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, names, grants)
        if (code == NOTIFICATIONS && pendingStart) return requestSessionPermissions()
        if (code != MICROPHONE || !pendingStart) return
        if (grants.firstOrNull() == PackageManager.PERMISSION_GRANTED) share()
        else {
            pendingStart = false
            message = "Allow microphone access to start a voice session."
            refresh()
        }
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        if (code != SCREEN || !pendingStart) return
        pendingStart = false
        if (result == RESULT_OK && data != null && login.signedIn && !live) {
            if (!connected) message = getString(R.string.controls_timeout)
            else {
                startForegroundService(Intent(this, SkydiveForeground::class.java)
                    .putExtra("projection", data).putExtra("task", pendingTask).putExtra("repeat", pendingRepeat)
                    .putExtra("remember", pendingMemory)
                    .putExtra("persist", pendingSave).putExtra("resume", pendingResume)
                    .putExtra("home", !quickStart))
                if (quickStart) moveTaskToBack(true)
            }
        }
        pendingTask = ""
        quickStart = false
        refresh()
    }

    // Only the private widget alias may request Start. Recents and ordinary launches just open the UI.
    private fun isWidgetStart(source: Intent) = source.component?.className == "$packageName.WidgetStart" &&
        source.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0

    private fun followUpId(source: Intent) = source.identifier?.takeIf {
        source.component?.className == "$packageName.FollowUp" &&
            source.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0
    }

    override fun onNewIntent(intent: Intent) {
        followUpRequested = followUpId(intent)
        super.onNewIntent(intent)
        widgetStart = isWidgetStart(intent)
    }

    override fun onResume() {
        super.onResume()
        visible.value = this
        refresh()
        followUpRequested?.let { id ->
            followUpRequested = null
            if (id == SkydiveForeground.active?.sessionId && editor == null) {
                dialog?.dismiss()
                composeCommand(quick = true)
            }
        }
        if (widgetStart) {
            widgetStart = false
            if (page == Page.HOME && !live && !pendingStart) {
                dialog?.dismiss()
                if (StartWidget.usesText(this)) composeCommand(quick = true)
                else startSession(quick = true)
            }
        }
    }

    override fun onPause() {
        main.removeCallbacks(reconnectTimeout)
        popup?.dismiss()
        offerWidget = false
        visible.compareAndSet(this, null)
        super.onPause()
    }

    override fun onDestroy() {
        previewScope.cancel()
        dialog?.dismiss()
        super.onDestroy()
    }

    companion object {
        private const val MAX_COMMAND_LENGTH = SessionMemory.INPUT_LIMIT
        private const val MAX_DRAFT_LENGTH = 65536
        internal const val TEXT_SHORTCUTS = "text_shortcuts"
        internal fun isServiceEnabled(resolver: ContentResolver, service: ComponentName): Boolean {
            val enabled = Settings.Secure.getString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            return enabled?.split(':')?.any { ComponentName.unflattenFromString(it) == service } == true
        }

        private const val MICROPHONE = 1
        private const val SCREEN = 2
        private const val NOTIFICATIONS = 3
        private val visible = MutableStateFlow<MainActivity?>(null)
        private val loginScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineName("ChatGPT sign-in"))
        private const val RETURN_TIMEOUT_MS = 180_000L
        private suspend fun awaitActivity() = withTimeout(RETURN_TIMEOUT_MS) { visible.filterNotNull().first() }

        private var finishingLogin = false
        private var signing = false
        private var browserUrl: Uri? = null
        private var cancelCallback: (() -> Unit)? = null
        private var signInError: String? = null
        private var message = ""
        private var denialPending = false

        internal fun skydiveDenied() {
            denialPending = true
            update("")
        }

        fun update(text: String? = null) {
            if (text != null) message = text
            visible.value?.refresh()
        }
    }
}
