package com.debianchroot.term;

import static com.debianchroot.term.AppI18n.tr;
import static com.debianchroot.term.AppI18n.trf;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.ContextMenu;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.termux.terminal.KeyHandler;
import com.termux.terminal.SixelDecoder;
import com.termux.terminal.TerminalColors;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalSessionClient;
import com.termux.view.TerminalView;
import com.termux.view.TerminalViewClient;
import com.termux.x11.CmdEntryPoint;
import com.termux.x11.ICmdEntryInterface;
import com.termux.x11.LorieView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Main activity featuring:
 * 1) Startup Debian 12 (Bookworm) Requirements, Graphical/CLI Selector & Two-Path Installer Dashboard
 * 2) Patched Termux TerminalView with synchronized output (DECSET 2026) and soft-keyboard anti-rewind pan
 * 3) Integrated RFB VNC Desktop Canvas + optional Termux:X11 launcher
 */
public final class MainActivity extends Activity implements TerminalViewClient, TerminalSessionClient {

    private static final String LOG_TAG = "DebianTerm";
    private static final String APP_GITHUB_URL = "https://github.com/thesergio9-spec/DebianTerm";
    private static final String APP_ISSUES_URL = "https://github.com/thesergio9-spec/DebianTerm/issues";
    private static final String APP_KOFI_URL = "https://ko-fi.com/teykercol";

    private static final int CTX_COPY_URL = 101;
    private static final int CTX_SHARE_TEXT = 102;
    private static final int CTX_PASTE = 103;
    private static final int CTX_RESET_TERM = 104;
    private static final int CTX_COPY_VISIBLE = 105;
    private static final int CTX_COPY_ALL = 106;
    private static final String PERM_POST_NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS";
    private static final int REQ_POST_NOTIFICATIONS = 2001;
    private static final int REQ_STORAGE_PERMISSION = 2002;
    private static final int REQ_PICK_FONT = 2004;
    private static final int REQ_PICK_BACKUP = 2005;
    private static final String CUSTOM_FONT_FILE_NAME = "custom_font.ttf";

    private final ExecutorService mBgExecutor = Executors.newSingleThreadExecutor();

    private TerminalSettings mSettings;
    private FrameLayout mRootFrame;
    private View mSplashOverlay;
    private View[] mSplashPixelBlocks;
    private TextView mSplashStatusTv;
    private final Handler mSplashHandler = new Handler(Looper.getMainLooper());
    private long mSplashStartMs = 0L;
    private boolean mSplashDismissed = false;
    private int mSplashAnimStep = 0;
    private static final long SPLASH_MIN_DURATION_MS = 700L;
    private static final long SPLASH_MAX_DURATION_MS = 2200L;
    private final Runnable mSplashTickRunnable = new Runnable() {
        @Override
        public void run() {
            if (mSplashDismissed || mSplashOverlay == null || mSplashPixelBlocks == null) return;
            int n = mSplashPixelBlocks.length;
            int active = mSplashAnimStep % (n + 2);
            for (int i = 0; i < n; i++) {
                int color;
                if (i == active || i == active - 1) {
                    color = Color.parseColor("#FF5C93");
                } else if (i < active) {
                    color = Color.parseColor("#D70A53");
                } else {
                    color = Color.parseColor("#21262D");
                }
                mSplashPixelBlocks[i].setBackgroundColor(color);
            }
            mSplashAnimStep++;
            mSplashHandler.postDelayed(this, 90L);
        }
    };
    private final Runnable mSplashSafetyTimeout = () -> dismissSplashSmooth();
    private SlideDrawerLayout mDrawerLayout;
    private ScrollView mDashboardView;
    private LinearLayout mDesktopView;
    private TerminalView mTerminalView;
    private ExtraKeysBarView mExtraKeys;

    // Terminal view controls
    private LinearLayout mTopBar;
    private TextView mMenuBtn;
    private TextView mTitleView;
    private TextView mChrootPill;
    private TextView mDrawerChrootSummary;
    private LinearLayout mDrawerSpacesContainer;
    private LinearLayout mDrawerSessionsContainer;
    private Button mDrawerDesktopBtn;
    private Button mDrawerWakeLockBtn;

    // Terminal search & Gboard text input dock
    private LinearLayout mSearchBar;
    private EditText mSearchInput;
    private TextView mSearchCountTv;
    private TextView mSearchCaseBtn;
    private List<TerminalSearch.Match> mSearchMatches = Collections.emptyList();
    private int mSearchMatchIndex = -1;
    private boolean mSearchCaseSensitive = false;
    private LinearLayout mBottomExtraRow;
    private TextView mToggleTextInputBtn;
    private LinearLayout mTextInputBar;
    private EditText mTextInputEdit;
    private boolean mTextInputMode = false;
    private int mLastExtraRowHeightPx = 0;

    // Integrated VNC & Native X11 Desktop controls
    private VncCanvasView mVncCanvas;
    private LorieView mLorieView;
    private LinearLayout mDesktopOverlay;
    private TextView mDesktopOverlayText;
    private TextView mDesktopTouchToggleBtn;
    private TextView mDesktopOrientBtn;
    private RfbClient mRfbClient;
    private ICmdEntryInterface mX11Service;
    private boolean mActiveDesktopIsX11 = false;
    private boolean mActivityStarted = false;
    private BroadcastReceiver mX11Receiver;
    private final Handler mX11Handler = new Handler(Looper.getMainLooper());
    private int mX11ConnectAttempt = 0;
    private final Runnable mX11ConnectRunnable = new Runnable() {
        @Override
        public void run() {
            stepX11Connect();
        }
    };
    private TerminalSession mActiveDesktopSession;

    private final Runnable mVncResizeRunnable = new Runnable() {
        @Override
        public void run() {
            applyVncDynamicResize();
        }
    };

    private void scheduleVncResize(long delayMs) {
        mX11Handler.removeCallbacks(mVncResizeRunnable);
        mX11Handler.postDelayed(mVncResizeRunnable, Math.max(0L, delayMs));
    }

    /** Resizes Xtigervnc live so its geometry always matches the (possibly rotated) canvas. */
    private void applyVncDynamicResize() {
        if (mActiveDesktopIsX11 || mRfbClient == null || mVncCanvas == null || mSettings == null) return;
        int cw = mVncCanvas.getWidth();
        int ch = mVncCanvas.getHeight();
        int[] target;
        if (cw > 0 && ch > 0) {
            String orient = cw < ch
                ? TerminalSettings.GUI_ORIENTATION_PORTRAIT
                : TerminalSettings.GUI_ORIENTATION_LANDSCAPE;
            target = DesktopManager.resolveDesktopResolution(mSettings.getGuiResolution(), orient, cw, ch);
        } else {
            target = resolveConfiguredDesktopSize();
        }
        mRfbClient.requestDesktopResize(target[0], target[1]);
    }

    /** Applies the persisted resolution/orientation settings to the active X11/VNC desktop. */
    private void syncActiveDesktopDisplayConfig() {
        if (mSettings == null) return;
        if (mActiveDesktopIsX11) {
            if (mLorieView == null) return;
            mLorieView.setPreferredOrientation(mSettings.getGuiOrientation());
            if (TerminalSettings.GUI_RESOLUTION_FIT.equals(mSettings.getGuiResolution())) {
                mLorieView.setFitToScreen(true);
            } else {
                int[] res = resolveConfiguredDesktopSize();
                mLorieView.setTargetResolution(res[0], res[1]);
            }
            mLorieView.triggerCallback();
        } else if (mRfbClient != null) {
            scheduleVncResize(120L);
        }
    }

    private void syncRunningDesktopFromSettings() {
        if (mActiveDesktopSession != null && mActiveDesktopSession.isRunning()) {
            syncActiveDesktopDisplayConfig();
        }
    }

    private void updateDesktopPowerState() {
        boolean desktopActiveAndVisible = mActivityStarted && isDesktopVisible();
        if (mLorieView != null) {
            mLorieView.setHostPaused(!desktopActiveAndVisible || !mActiveDesktopIsX11);
        }
        if (mRfbClient != null) {
            mRfbClient.setPaused(!desktopActiveAndVisible || mActiveDesktopIsX11);
        }
    }

    /** Re-attaches the UI to an already running desktop session after the Activity was recreated. */
    private boolean adoptRunningDesktopSession(List<TerminalSession> sessions, TerminalSession target) {
        if (mService == null || target == null) return false;
        DebianTermService.SessionKind kind = mService.getSessionKind(target);
        if (!target.isRunning()
            || (kind != DebianTermService.SessionKind.DESKTOP_X11
                && kind != DebianTermService.SessionKind.DESKTOP_VNC)) {
            return false;
        }
        mActiveDesktopSession = target;
        mActiveDesktopIsX11 = (kind == DebianTermService.SessionKind.DESKTOP_X11);
        if (mActiveDesktopIsX11) {
            if (mVncCanvas != null) mVncCanvas.setVisibility(View.GONE);
            if (mLorieView != null) {
                mLorieView.setVisibility(View.VISIBLE);
                mLorieView.setTouchpadMode(true);
            }
        } else {
            if (mLorieView != null) mLorieView.setVisibility(View.GONE);
            if (mVncCanvas != null) {
                mVncCanvas.setVisibility(View.VISIBLE);
                mVncCanvas.setTouchpadMode(true);
            }
        }
        updateTouchToggleButton(true);
        switchToSession(target);
        showDesktopView();
        mDesktopOverlay.setVisibility(View.VISIBLE);
        mDesktopOverlayText.setText("Reconectando con el escritorio activo...");
        if (mActiveDesktopIsX11) {
            scheduleX11Connect(0);
        } else {
            connectVncClient();
        }
        return true;
    }

    // Dashboard controls (minimalist unified spaces UI)
    private TextView mDashSubtitleTv;
    private TextView mDashAlertPill;
    private LinearLayout mDashResumeContainer;
    private Button mDashResumeBtn;
    private Button mDashResumeGuiBtn;
    private ProgressBar mDashCheckSpinner;
    private Button mModeCliPill;
    private Button mModeGuiPill;
    private LinearLayout mDashGuiPanel;
    private LinearLayout mDashSpacesContainer;

    // Graphical Mode Panel controls (collapsed unless Escritorio mode is active)
    private RadioButton mBackendVncRb;
    private RadioButton mBackendX11Rb;
    private LinearLayout mX11NoticeBox;
    private TextView mX11NoticeText;
    private Button mX11DownloadBtn;
    private RadioButton mDeskXfceRb;
    private RadioButton mDeskLxdeRb;
    private RadioGroup mResGroup;
    private RadioGroup mOrientGroup;
    private RadioButton mOrientAutoRb;
    private RadioButton mOrientPortraitRb;
    private RadioButton mOrientLandscapeRb;
    private TextView mGuiDesktopStatusTv;
    private Button mInstallDesktopBtn;

    private Switch mDashAutoEnterSwitch;

    // Cached runtime status snapshots for unified spaces (Root + PRoot)
    private java.util.Map<String, RootContainerManager.ContainerRuntimeStatus> mCachedRootSpaces = Collections.emptyMap();
    private java.util.Map<String, ProotManager.ProotStatus> mCachedProotSpaces = Collections.emptyMap();

    private DebianTermService mService;
    private boolean mBound = false;
    private TerminalSession mCurrentSession;
    private boolean mInitialCheckDone = false;
    private boolean mPendingDesktopInstallRefresh = false;
    private boolean mCheckInFlight = false;
    private boolean mNotifPromptedThisRun = false;
    private SystemRequirements.Report mLastReport = new SystemRequirements.Report(Collections.emptyList());
    private String mPendingContextUrl = null;
    private int mActiveAccentColor = Color.parseColor("#D70A53");
    private boolean mExitingApp = false;

    private final ServiceConnection mServiceConnection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            DebianTermService.LocalBinder localBinder = (DebianTermService.LocalBinder) binder;
            mService = localBinder.getService();
            mBound = true;
            mService.setClientVisible(true);
            mService.setEventListener(new DebianTermService.ServiceEventListener() {
                @Override
                public void onServiceStopAllRequested() {
                    runOnUiThread(() -> exitAppSafely(false));
                }

                @Override
                public void onWakeLockStateChanged(boolean held) {
                    runOnUiThread(MainActivity.this::updateWakeLockUi);
                }
            });
            mService.pruneCleanlyFinishedSessions();

            List<TerminalSession> sessions = mService.getSessions();
            for (TerminalSession s : sessions) {
                s.updateTerminalSessionClient(MainActivity.this);
            }

            if (!sessions.isEmpty()) {
                dismissSplashImmediate();
                TerminalSession target = mService.hasSession(mCurrentSession) ? mCurrentSession : null;
                if (target == null) {
                    for (int i = sessions.size() - 1; i >= 0; i--) {
                        if (sessions.get(i).isRunning()) {
                            target = sessions.get(i);
                            break;
                        }
                    }
                    if (target == null) {
                        target = sessions.get(sessions.size() - 1);
                    }
                }
                if (!adoptRunningDesktopSession(sessions, target)) {
                    showTerminalView();
                    switchToSession(target);
                }
                if (!mInitialCheckDone) {
                    mInitialCheckDone = true;
                    runRequirementsCheckAsync(false, false);
                }
            } else {
                mCurrentSession = null;
                showDashboardView(false);
                if (!mInitialCheckDone) {
                    mInitialCheckDone = true;
                    runRequirementsCheckAsync(true, true);
                } else {
                    runRequirementsCheckAsync(false, false);
                }
            }
            refreshDrawerSessions();
            updatePathButtonsForMode();
            updateWakeLockUi();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            mBound = false;
            mService = null;
        }
    };

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(AppI18n.wrapContext(newBase));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        setTheme(R.style.AppTheme);
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);

        mSettings = new TerminalSettings(this);
        String nativeDir = getApplicationInfo() != null ? getApplicationInfo().nativeLibraryDir : null;
        if (nativeDir != null && !nativeDir.isEmpty()) {
            ChrootManager.setRuntimeHelperPath(new File(nativeDir, "libdebianterm_rt.so").getAbsolutePath());
        }
        mSplashStartMs = SystemClock.uptimeMillis();
        setContentView(buildRootLayout());
        startSplashPixelAnimation();

        mTerminalView.setTerminalViewClient(this);
        mTerminalView.setSoftKeyboardPansMainScreen(mSettings.isSoftKeyboardPanMainScreen());
        mTerminalView.setTextSize(mSettings.getFontSizePx());
        applyTerminalFont();
        registerForContextMenu(mTerminalView);

        mExtraKeys.setCustomSpec(mSettings.getCustomExtraKeysSpec());
        applyColorScheme(mSettings.getColorSchemeId());
        applyExtraKeysMode(mSettings.getExtraKeysMode(), false);
        mExtraKeys.setHapticEnabled(mSettings.isHapticEnabled());

        registerExportedX11Receiver();

        Intent svcIntent = new Intent(this, DebianTermService.class);
        bindService(svcIntent, mServiceConnection, Context.BIND_AUTO_CREATE);
    }

    @Override
    protected void onStart() {
        super.onStart();
        mActivityStarted = true;
        if (mBound && mService != null) {
            mService.setClientVisible(true);
            mService.pruneCleanlyFinishedSessions();
            if (mCurrentSession != null && !mService.hasSession(mCurrentSession)) {
                List<TerminalSession> rem = mService.getSessions();
                if (!rem.isEmpty()) {
                    switchToSession(rem.get(rem.size() - 1));
                } else {
                    mCurrentSession = null;
                    mTitleView.setText("DebianTerm");
                    if (isTerminalVisible()) {
                        showDashboardView(false);
                    }
                }
            }
            refreshDrawerSessions();
            updatePathButtonsForMode();
            updateWakeLockUi();
        }
        if (!isTerminalVisible() && !isDesktopVisible() && mInitialCheckDone) {
            runRequirementsCheckAsync(false);
        }
        if (ProotManager.hasSharedStorageAccess(this)) {
            mBgExecutor.execute(() -> {
                File rootfs = ProotManager.getRootfsDir(MainActivity.this);
                if (rootfs.isDirectory() && !new File(rootfs, "root/storage/shared").exists()) {
                    try {
                        ProotManager.setupStorageLinks(rootfs);
                        ProotManager.installLauncherScript(MainActivity.this, mSettings.isProotDisableSeccomp());
                    } catch (IOException ignored) {
                    }
                }
            });
        }
        if (mTerminalView != null && isTerminalVisible()) {
            mTerminalView.setTerminalCursorBlinkerRate(500);
            mTerminalView.setTerminalCursorBlinkerState(true, true);
        }
        updateDesktopPowerState();
        if (isDesktopVisible()) {
            if (mActiveDesktopIsX11 && mLorieView != null && !mLorieView.connected()
                    && mActiveDesktopSession != null && mActiveDesktopSession.isRunning()) {
                scheduleX11Connect(0);
            } else if (!mActiveDesktopIsX11 && mVncCanvas != null) {
                mVncCanvas.postInvalidate();
            }
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (isDesktopVisible()) {
            if (mActiveDesktopIsX11 && mLorieView != null) {
                mLorieView.post(() -> {
                    if (mLorieView != null && isDesktopVisible()) {
                        syncActiveDesktopDisplayConfig();
                    }
                });
            } else if (mVncCanvas != null) {
                mVncCanvas.post(() -> {
                    if (mVncCanvas != null) {
                        mVncCanvas.resetZoom();
                        scheduleVncResize(150L);
                    }
                });
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateWakeLockUi();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            updateWakeLockUi();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_POST_NOTIFICATIONS) {
            if (mService != null) {
                mService.onSessionStateChanged();
            }
            updateWakeLockUi();
            runRequirementsCheckAsync(false);
        } else if (requestCode == REQ_STORAGE_PERMISSION) {
            if (ProotManager.hasSharedStorageAccess(this)) {
                runSetupStorageFlow();
            } else {
                Toast.makeText(this, tr("Permiso de almacenamiento denegado.", "Storage permission denied."), Toast.LENGTH_LONG).show();
                runRequirementsCheckAsync(false);
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        final Uri uri = data.getData();
        if (requestCode == REQ_PICK_FONT) {
            handleCustomFontPicked(uri);
        } else if (requestCode == REQ_PICK_BACKUP) {
            showRestoreTargetChooser(null, uri);
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        mActivityStarted = false;
        mX11Handler.removeCallbacks(mX11ConnectRunnable);
        updateDesktopPowerState();
        if (mTerminalView != null) {
            mTerminalView.stopTextSelectionMode(true);
            mTerminalView.setTerminalCursorBlinkerState(false, true);
        }
        if (mBound && mService != null) {
            mService.setClientVisible(false);
        }
    }

    @Override
    protected void onDestroy() {
        mSplashHandler.removeCallbacksAndMessages(null);
        disconnectDesktopBackends();
        unregisterX11Receiver();
        if (mBound) {
            unbindService(mServiceConnection);
            mBound = false;
        }
        mBgExecutor.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (isDesktopVisible()) {
            showDashboardView();
            return;
        }
        if (isTerminalVisible() && mDrawerLayout != null && mDrawerLayout.isDrawerOpen()) {
            mDrawerLayout.closeDrawer();
            return;
        }
        if (isTerminalVisible() && isSearchBarVisible()) {
            hideSearchBar();
            return;
        }
        if (isTerminalVisible() && isTextInputVisible()) {
            setTextInputMode(false);
            return;
        }
        if (isTerminalVisible() && mTerminalView != null && mTerminalView.isSelectingText()) {
            mTerminalView.stopTextSelectionMode(true);
            return;
        }
        super.onBackPressed();
    }

    // -------------------------------------------------------------------------
    // Root Layout & View Switching (Dashboard <-> Terminal <-> Desktop GUI)
    // -------------------------------------------------------------------------

    private View buildRootLayout() {
        mRootFrame = new FrameLayout(this);
        mRootFrame.setBackgroundColor(Color.parseColor("#0D1117"));

        mDrawerLayout = buildTerminalDrawerLayout();
        mDashboardView = buildDashboardView();
        mDesktopView = buildDesktopView();

        mDrawerLayout.setVisibility(View.GONE);
        mDesktopView.setVisibility(View.GONE);
        mDashboardView.setVisibility(View.VISIBLE);

        mRootFrame.addView(mDrawerLayout, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        mRootFrame.addView(mDesktopView, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        mRootFrame.addView(mDashboardView, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        mSplashOverlay = buildSplashOverlayView();
        mRootFrame.addView(mSplashOverlay, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        return mRootFrame;
    }

    private View buildSplashOverlayView() {
        LinearLayout overlay = new LinearLayout(this);
        overlay.setOrientation(LinearLayout.VERTICAL);
        overlay.setGravity(Gravity.CENTER);
        overlay.setBackgroundColor(Color.parseColor("#0D1117"));
        overlay.setPadding(dp(28), dp(28), dp(28), dp(28));
        overlay.setClickable(true);
        overlay.setFocusable(true);

        ImageView pixelLogo = new ImageView(this);
        pixelLogo.setImageResource(R.drawable.ic_splash_pixel);
        pixelLogo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        pixelLogo.setAlpha(0.35f);
        pixelLogo.setScaleX(0.90f);
        pixelLogo.setScaleY(0.90f);
        pixelLogo.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(260L)
            .start();
        overlay.addView(pixelLogo, new LinearLayout.LayoutParams(dp(136), dp(136)));

        TextView title = new TextView(this);
        title.setText("DEBIANTERM");
        title.setTextColor(Color.parseColor("#E6EDF3"));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 23f);
        title.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        title.setLetterSpacing(0.16f);
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.topMargin = dp(18);
        overlay.addView(title, tLp);

        TextView sub = new TextView(this);
        sub.setText("[ RUST HYBRID • DEBIAN ]");
        sub.setTextColor(Color.parseColor("#FF5C93"));
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        sub.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        sub.setLetterSpacing(0.08f);
        sub.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.topMargin = dp(6);
        overlay.addView(sub, sLp);

        // Pixel-art stepped progress bar (8 crisp square pixel blocks inside a 1dp pixel frame)
        LinearLayout barFrame = new LinearLayout(this);
        barFrame.setOrientation(LinearLayout.HORIZONTAL);
        barFrame.setGravity(Gravity.CENTER);
        barFrame.setPadding(dp(5), dp(5), dp(5), dp(5));
        GradientDrawable frameBg = new GradientDrawable();
        frameBg.setColor(Color.parseColor("#161B22"));
        frameBg.setStroke(dp(1), Color.parseColor("#30363D"));
        barFrame.setBackground(frameBg);

        int blockCount = 8;
        mSplashPixelBlocks = new View[blockCount];
        for (int i = 0; i < blockCount; i++) {
            View block = new View(this);
            block.setBackgroundColor(Color.parseColor("#21262D"));
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(dp(10), dp(10));
            if (i > 0) bLp.leftMargin = dp(5);
            barFrame.addView(block, bLp);
            mSplashPixelBlocks[i] = block;
        }
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        barLp.topMargin = dp(24);
        overlay.addView(barFrame, barLp);

        mSplashStatusTv = new TextView(this);
        mSplashStatusTv.setText(tr("Iniciando espacios Debian...", "Starting Debian spaces..."));
        mSplashStatusTv.setTextColor(Color.parseColor("#6E7681"));
        mSplashStatusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        mSplashStatusTv.setTypeface(Typeface.MONOSPACE);
        mSplashStatusTv.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stLp.topMargin = dp(12);
        overlay.addView(mSplashStatusTv, stLp);

        return overlay;
    }

    private void startSplashPixelAnimation() {
        mSplashDismissed = false;
        mSplashAnimStep = 0;
        mSplashHandler.removeCallbacks(mSplashTickRunnable);
        mSplashHandler.removeCallbacks(mSplashSafetyTimeout);
        mSplashHandler.post(mSplashTickRunnable);
        mSplashHandler.postDelayed(mSplashSafetyTimeout, SPLASH_MAX_DURATION_MS);
    }

    private void scheduleSplashDismiss() {
        if (mSplashDismissed || mSplashOverlay == null) return;
        long elapsed = SystemClock.uptimeMillis() - mSplashStartMs;
        long remain = Math.max(0L, SPLASH_MIN_DURATION_MS - elapsed);
        mSplashHandler.removeCallbacks(mSplashSafetyTimeout);
        if (remain == 0L) {
            dismissSplashSmooth();
        } else {
            mSplashHandler.postDelayed(this::dismissSplashSmooth, remain);
        }
    }

    private void dismissSplashSmooth() {
        if (mSplashDismissed || mSplashOverlay == null) return;
        mSplashDismissed = true;
        mSplashHandler.removeCallbacks(mSplashTickRunnable);
        mSplashHandler.removeCallbacks(mSplashSafetyTimeout);
        if (mSplashPixelBlocks != null) {
            for (View b : mSplashPixelBlocks) {
                b.setBackgroundColor(Color.parseColor("#D70A53"));
            }
        }
        final View overlay = mSplashOverlay;
        overlay.animate()
            .alpha(0f)
            .setDuration(240L)
            .withEndAction(() -> overlay.setVisibility(View.GONE))
            .start();
    }

    private void dismissSplashImmediate() {
        if (mSplashDismissed || mSplashOverlay == null) return;
        mSplashDismissed = true;
        mSplashHandler.removeCallbacks(mSplashTickRunnable);
        mSplashHandler.removeCallbacks(mSplashSafetyTimeout);
        mSplashOverlay.animate().cancel();
        mSplashOverlay.setVisibility(View.GONE);
    }

    private boolean isTerminalVisible() {
        return mDrawerLayout != null && mDrawerLayout.getVisibility() == View.VISIBLE;
    }

    private boolean isDesktopVisible() {
        return mDesktopView != null && mDesktopView.getVisibility() == View.VISIBLE;
    }

    private void showDashboardView() {
        showDashboardView(true);
    }

    private void applyDesktopOrientationPreference() {
        String orient = mSettings.getGuiOrientation();
        if (TerminalSettings.GUI_ORIENTATION_PORTRAIT.equals(orient)) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        } else if (TerminalSettings.GUI_ORIENTATION_LANDSCAPE.equals(orient)) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        } else {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR);
        }
        updateDesktopOrientButton();
    }

    private void restoreDefaultOrientation() {
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        getWindow().setSoftInputMode(
            android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
    }

    private void showDashboardView(boolean triggerCheck) {
        hideSoftKeyboard();
        restoreDefaultOrientation();
        if (mDrawerLayout != null && mDrawerLayout.isDrawerOpen()) {
            mDrawerLayout.closeDrawer();
        }
        if (mDrawerLayout != null) mDrawerLayout.setVisibility(View.GONE);
        if (mDesktopView != null) mDesktopView.setVisibility(View.GONE);
        if (mTerminalView != null) {
            mTerminalView.stopTextSelectionMode(true);
            mTerminalView.setTerminalCursorBlinkerState(false, true);
        }
        if (mDashboardView != null) mDashboardView.setVisibility(View.VISIBLE);
        updateDesktopPowerState();
        if (mService != null) {
            mService.pruneCleanlyFinishedSessions();
            if (mCurrentSession != null && !mService.hasSession(mCurrentSession)) {
                mCurrentSession = null;
            }
        }
        updateDashboardResumeBar();
        updatePathButtonsForMode();
        if (triggerCheck) {
            boolean force = mPendingDesktopInstallRefresh;
            mPendingDesktopInstallRefresh = false;
            runRequirementsCheckAsync(false, force);
        }
    }

    private void showTerminalView() {
        dismissSplashImmediate();
        restoreDefaultOrientation();
        if (mDashboardView != null) mDashboardView.setVisibility(View.GONE);
        if (mDesktopView != null) mDesktopView.setVisibility(View.GONE);
        if (mDrawerLayout != null) mDrawerLayout.setVisibility(View.VISIBLE);
        updateDesktopPowerState();
        if (mTerminalView != null) {
            mTerminalView.requestFocus();
            mTerminalView.setTerminalCursorBlinkerRate(500);
            mTerminalView.setTerminalCursorBlinkerState(true, true);
        }
    }

    private void showDesktopView() {
        if (mDashboardView != null) mDashboardView.setVisibility(View.GONE);
        if (mDrawerLayout != null) {
            if (mDrawerLayout.isDrawerOpen()) mDrawerLayout.closeDrawer();
            mDrawerLayout.setVisibility(View.GONE);
        }
        if (mTerminalView != null) {
            mTerminalView.stopTextSelectionMode(true);
            mTerminalView.setTerminalCursorBlinkerState(false, true);
        }
        if (mDesktopView != null) mDesktopView.setVisibility(View.VISIBLE);
        updateDesktopPowerState();
        getWindow().setSoftInputMode(
            android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
                | android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        applyDesktopOrientationPreference();
        syncActiveDesktopDisplayConfig();
        if (mActiveDesktopIsX11 && mLorieView != null) {
            mLorieView.requestFocus();
            mLorieView.sendSurface();
            mLorieView.triggerCallback();
        } else if (mVncCanvas != null) {
            mVncCanvas.requestFocus();
        }
    }

    // -------------------------------------------------------------------------
    // Integrated VNC & Native X11 Desktop View UI
    // -------------------------------------------------------------------------

    private LinearLayout buildDesktopView() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#0D1117"));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(Color.parseColor("#161B22"));
        bar.setPadding(dp(4), dp(2), dp(4), dp(2));

        HorizontalScrollView actionsScroll = new HorizontalScrollView(this);
        actionsScroll.setHorizontalScrollBarEnabled(false);

        LinearLayout actionsRow = new LinearLayout(this);
        actionsRow.setOrientation(LinearLayout.HORIZONTAL);
        actionsRow.setGravity(Gravity.CENTER_VERTICAL);

        actionsRow.addView(makeDesktopBarButton(tr("⌂ Inicio", "⌂ Home"), "#21262D", v -> showDashboardView()));
        actionsRow.addView(makeDesktopBarButton(">_ Term", "#21262D", v -> showTerminalView()));
        mDesktopTouchToggleBtn = makeDesktopBarButton("🖱 Touch", "#1F6FEB", v -> toggleDesktopPointerMode());
        actionsRow.addView(mDesktopTouchToggleBtn);
        mDesktopOrientBtn = makeDesktopBarButton("⟳ Auto", "#21262D", v -> cycleDesktopOrientation());
        actionsRow.addView(mDesktopOrientBtn);
        updateDesktopOrientButton();
        actionsRow.addView(makeDesktopBarButton(tr("Clic Der.", "Right Click"), "#21262D", v -> {
            if (mActiveDesktopIsX11 && mLorieView != null) {
                mLorieView.sendRightClickAtCursor();
            } else if (mVncCanvas != null) {
                mVncCanvas.sendRightClickAtCursor();
            }
        }));
        actionsRow.addView(makeDesktopBarButton("⌨", "#21262D", v -> toggleDesktopKeyboard()));

        actionsScroll.addView(actionsRow, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        bar.addView(actionsScroll, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        bar.addView(makeDesktopBarButton(tr("✕ Detener", "✕ Stop"), "#B62324", v -> stopActiveDesktop()));
        root.addView(bar, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(40)));

        FrameLayout canvasWrap = new FrameLayout(this);
        mVncCanvas = new VncCanvasView(this);
        mVncCanvas.setSizeChangeListener((w, h) -> {
            if (!mActiveDesktopIsX11 && mRfbClient != null) {
                scheduleVncResize(100L);
            }
        });
        canvasWrap.addView(mVncCanvas, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        mLorieView = new LorieView(this, new com.termux.x11.MainActivity.BridgeCallbacks() {
            @Override
            public void onWindowSurfaceChanged(Surface surface) {
                if (mActiveDesktopIsX11 && mX11Service != null) {
                    try {
                        mX11Service.windowChanged(surface);
                    } catch (Exception ignored) {
                    }
                }
            }

            @Override
            public void onCursorSurfaceChanged(Surface surface) {
                if (mActiveDesktopIsX11 && mX11Service != null) {
                    try {
                        mX11Service.cursorWindowChanged(surface);
                    } catch (Exception ignored) {
                    }
                }
            }

            @Override
            public void onClientConnectedStateChanged() {
                if (mActiveDesktopIsX11 && mLorieView != null && !mLorieView.connected() && isDesktopVisible()) {
                    mDesktopOverlay.setVisibility(View.VISIBLE);
                    mDesktopOverlayText.setText(tr("Sesión X11 finalizada", "X11 session ended"));
                }
            }

            @Override
            public void onSoftKeyboardRequested(boolean toggle) {
                toggleDesktopKeyboard();
            }
        });
        mLorieView.setVisibility(View.GONE);
        canvasWrap.addView(mLorieView, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        mDesktopOverlay = new LinearLayout(this);
        mDesktopOverlay.setOrientation(LinearLayout.VERTICAL);
        mDesktopOverlay.setGravity(Gravity.CENTER);
        mDesktopOverlay.setBackgroundColor(Color.parseColor("#CC0D1117"));
        mDesktopOverlay.setPadding(dp(24), dp(24), dp(24), dp(24));

        ProgressBar pb = new ProgressBar(this);
        mDesktopOverlay.addView(pb);

        mDesktopOverlayText = new TextView(this);
        mDesktopOverlayText.setText(tr("Conectando al escritorio Debian 12...", "Connecting to Debian 12 desktop..."));
        mDesktopOverlayText.setTextColor(Color.parseColor("#E6EDF3"));
        mDesktopOverlayText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        mDesktopOverlayText.setGravity(Gravity.CENTER);
        mDesktopOverlayText.setPadding(0, dp(12), 0, dp(12));
        mDesktopOverlay.addView(mDesktopOverlayText);

        Button viewLogBtn = makeActionButton(tr("Ver consola del servidor", "View server console"), "#30363D", v -> showTerminalView());
        mDesktopOverlay.addView(viewLogBtn, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        canvasWrap.addView(mDesktopOverlay, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        root.addView(canvasWrap, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return root;
    }

    private TextView makeDesktopBarButton(String label, String bgHex, View.OnClickListener listener) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(8), dp(5), dp(8), dp(5));
        tv.setBackground(makePillBg(bgHex));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(2), 0, dp(2), 0);
        tv.setLayoutParams(lp);
        tv.setOnClickListener(listener);
        return tv;
    }

    private void updateTouchToggleButton(boolean touchpad) {
        if (mDesktopTouchToggleBtn == null) return;
        mDesktopTouchToggleBtn.setText(touchpad ? "🖱 Touch" : tr("👆 Táctil", "👆 Direct"));
        mDesktopTouchToggleBtn.setBackground(makePillBg(touchpad ? "#1F6FEB" : "#238636"));
    }

    private void toggleDesktopPointerMode() {
        if (mDesktopTouchToggleBtn == null) return;
        boolean nextTouchpad;
        if (mActiveDesktopIsX11 && mLorieView != null) {
            nextTouchpad = !mLorieView.isTouchpadMode();
            mLorieView.setTouchpadMode(nextTouchpad);
        } else if (mVncCanvas != null) {
            nextTouchpad = !mVncCanvas.isTouchpadMode();
            mVncCanvas.setTouchpadMode(nextTouchpad);
        } else {
            return;
        }
        updateTouchToggleButton(nextTouchpad);
        Toast.makeText(this,
            nextTouchpad ? tr("Modo Touchpad (arrastra cursor, 2 dedos clic der./scroll)", "Touchpad mode (drag cursor, 2-finger right click/scroll)")
                         : tr("Modo Táctil directo (toca y arrastra directo en pantalla)", "Direct touch mode (tap and drag directly on screen)"),
            Toast.LENGTH_SHORT).show();
    }

    private void updateDesktopOrientButton() {
        if (mDesktopOrientBtn == null) return;
        String orient = mSettings.getGuiOrientation();
        if (TerminalSettings.GUI_ORIENTATION_PORTRAIT.equals(orient)) {
            mDesktopOrientBtn.setText(tr("↕ Vert", "↕ Port"));
            mDesktopOrientBtn.setBackground(makePillBg("#1F6FEB"));
        } else if (TerminalSettings.GUI_ORIENTATION_LANDSCAPE.equals(orient)) {
            mDesktopOrientBtn.setText(tr("↔ Horiz", "↔ Land"));
            mDesktopOrientBtn.setBackground(makePillBg("#8957E5"));
        } else {
            mDesktopOrientBtn.setText("⟳ Auto");
            mDesktopOrientBtn.setBackground(makePillBg("#21262D"));
        }
    }

    private void syncGuiOrientationRadios() {
        if (mOrientGroup == null) return;
        String orient = mSettings.getGuiOrientation();
        if (TerminalSettings.GUI_ORIENTATION_PORTRAIT.equals(orient)) {
            if (mOrientPortraitRb != null) mOrientPortraitRb.setChecked(true);
        } else if (TerminalSettings.GUI_ORIENTATION_LANDSCAPE.equals(orient)) {
            if (mOrientLandscapeRb != null) mOrientLandscapeRb.setChecked(true);
        } else {
            if (mOrientAutoRb != null) mOrientAutoRb.setChecked(true);
        }
    }

    private void cycleDesktopOrientation() {
        String cur = mSettings.getGuiOrientation();
        String next;
        if (TerminalSettings.GUI_ORIENTATION_AUTO.equals(cur)) {
            next = TerminalSettings.GUI_ORIENTATION_PORTRAIT;
        } else if (TerminalSettings.GUI_ORIENTATION_PORTRAIT.equals(cur)) {
            next = TerminalSettings.GUI_ORIENTATION_LANDSCAPE;
        } else {
            next = TerminalSettings.GUI_ORIENTATION_AUTO;
        }
        mSettings.setGuiOrientation(next);
        applyDesktopOrientationPreference();
        syncGuiOrientationRadios();
        syncActiveDesktopDisplayConfig();

        String label;
        if (TerminalSettings.GUI_ORIENTATION_PORTRAIT.equals(next)) {
            label = tr("Orientación fijada en Vertical", "Orientation locked to Portrait");
        } else if (TerminalSettings.GUI_ORIENTATION_LANDSCAPE.equals(next)) {
            label = tr("Orientación fijada en Horizontal", "Orientation locked to Landscape");
        } else {
            label = tr("Orientación Automática (sensor)", "Auto orientation (sensor)");
        }

        Toast.makeText(this, label, Toast.LENGTH_SHORT).show();
    }

    private void toggleDesktopKeyboard() {
        View target = (mActiveDesktopIsX11 && mLorieView != null) ? mLorieView : mVncCanvas;
        if (target == null) return;
        target.requestFocus();
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.toggleSoftInput(InputMethodManager.SHOW_FORCED, 0);
        }
    }

    // -------------------------------------------------------------------------
    // Startup Requirements, Graphical Selector & Two-Path Installer Dashboard
    // -------------------------------------------------------------------------

    private ScrollView buildDashboardView() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.parseColor("#0D1117"));
        scroll.setFillViewport(true);

        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(dp(14), dp(12), dp(14), dp(22));

        // 1. Clean Header (Title + clickable status line + ↻ Refresh + ⚙ Settings)
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(2), dp(4), dp(2), dp(12));

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setClickable(true);
        titleCol.setOnClickListener(v -> showSystemDiagnosticsDialog());

        TextView titleTv = new TextView(this);
        titleTv.setText("DebianTerm");
        titleTv.setTextColor(Color.parseColor("#E6EDF3"));
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        titleTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        titleCol.addView(titleTv);

        mDashSubtitleTv = new TextView(this);
        mDashSubtitleTv.setText(tr("● Analizando sistema... ›", "● Checking system... ›"));
        mDashSubtitleTv.setTextColor(Color.parseColor("#8B949E"));
        mDashSubtitleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        mDashSubtitleTv.setSingleLine(true);
        mDashSubtitleTv.setEllipsize(TextUtils.TruncateAt.END);
        mDashSubtitleTv.setPadding(0, dp(2), 0, 0);
        titleCol.addView(mDashSubtitleTv);
        header.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        mDashCheckSpinner = new ProgressBar(this, null, android.R.attr.progressBarStyleSmall);
        LinearLayout.LayoutParams spinLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        spinLp.setMargins(dp(4), 0, dp(2), 0);
        header.addView(mDashCheckSpinner, spinLp);

        header.addView(makeHeaderIconButton("↻", v -> runRequirementsCheckAsync(false, true)));
        header.addView(makeHeaderIconButton("⚙", v -> showSettingsDialog()));
        container.addView(header);

        // 2. Smart 1-line System Alert Pill (hidden when healthy)
        mDashAlertPill = new TextView(this);
        mDashAlertPill.setTextColor(Color.parseColor("#E3B341"));
        mDashAlertPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        mDashAlertPill.setTypeface(Typeface.DEFAULT_BOLD);
        mDashAlertPill.setPadding(dp(12), dp(9), dp(12), dp(9));
        mDashAlertPill.setBackground(makeRoundedBg("#1B170A", "#9E6A03", 8));
        mDashAlertPill.setVisibility(View.GONE);
        mDashAlertPill.setOnClickListener(v -> showSystemDiagnosticsDialog());
        LinearLayout.LayoutParams alertLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alertLp.setMargins(0, 0, 0, dp(10));
        container.addView(mDashAlertPill, alertLp);

        // 3. Active Session / Desktop Resume Bars (hidden when idle)
        mDashResumeContainer = new LinearLayout(this);
        mDashResumeContainer.setOrientation(LinearLayout.VERTICAL);
        mDashResumeContainer.setVisibility(View.GONE);
        LinearLayout.LayoutParams resumeWrapLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        resumeWrapLp.setMargins(0, 0, 0, dp(10));
        mDashResumeContainer.setLayoutParams(resumeWrapLp);

        mDashResumeGuiBtn = new Button(this);
        mDashResumeGuiBtn.setAllCaps(false);
        mDashResumeGuiBtn.setTextColor(Color.WHITE);
        mDashResumeGuiBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        mDashResumeGuiBtn.setTypeface(Typeface.DEFAULT_BOLD);
        mDashResumeGuiBtn.setBackground(makeRoundedBg("#1A3524", "#238636", 8));
        mDashResumeGuiBtn.setPadding(dp(14), dp(9), dp(14), dp(9));
        mDashResumeGuiBtn.setText(tr("Volver al Escritorio activo", "Return to active Desktop"));
        mDashResumeGuiBtn.setVisibility(View.GONE);
        mDashResumeGuiBtn.setOnClickListener(v -> showDesktopView());
        LinearLayout.LayoutParams guiResLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        guiResLp.setMargins(0, 0, 0, dp(6));
        mDashResumeContainer.addView(mDashResumeGuiBtn, guiResLp);

        mDashResumeBtn = new Button(this);
        mDashResumeBtn.setAllCaps(false);
        mDashResumeBtn.setTextColor(Color.WHITE);
        mDashResumeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        mDashResumeBtn.setTypeface(Typeface.DEFAULT_BOLD);
        mDashResumeBtn.setBackground(makeRoundedBg("#15253A", "#1F6FEB", 8));
        mDashResumeBtn.setPadding(dp(14), dp(9), dp(14), dp(9));
        mDashResumeBtn.setOnClickListener(v -> showTerminalView());
        mDashResumeContainer.addView(mDashResumeBtn, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        container.addView(mDashResumeContainer);

        // 4. Clean Segmented Mode Switcher: [ Terminal | Escritorio ]
        LinearLayout modeRow = new LinearLayout(this);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        modeRow.setBackground(makeRoundedBg("#161B22", "#30363D", 10));
        modeRow.setPadding(dp(4), dp(4), dp(4), dp(4));
        LinearLayout.LayoutParams modeRowLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        modeRowLp.setMargins(0, 0, 0, dp(12));

        mModeCliPill = new Button(this);
        mModeCliPill.setText(tr("Terminal", "Terminal"));
        mModeCliPill.setAllCaps(false);
        mModeCliPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        mModeCliPill.setTypeface(Typeface.DEFAULT_BOLD);
        mModeCliPill.setMinHeight(0);
        mModeCliPill.setMinimumHeight(dp(34));
        mModeCliPill.setPadding(dp(10), dp(6), dp(10), dp(6));
        mModeCliPill.setOnClickListener(v -> {
            mSettings.setLaunchUiMode(TerminalSettings.UI_MODE_CLI);
            updateModeToggleVisuals();
            updatePathButtonsForMode();
        });

        mModeGuiPill = new Button(this);
        mModeGuiPill.setText(tr("Escritorio", "Desktop"));
        mModeGuiPill.setAllCaps(false);
        mModeGuiPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        mModeGuiPill.setTypeface(Typeface.DEFAULT_BOLD);
        mModeGuiPill.setMinHeight(0);
        mModeGuiPill.setMinimumHeight(dp(34));
        mModeGuiPill.setPadding(dp(10), dp(6), dp(10), dp(6));
        mModeGuiPill.setOnClickListener(v -> {
            mSettings.setLaunchUiMode(TerminalSettings.UI_MODE_GUI);
            updateModeToggleVisuals();
            updatePathButtonsForMode();
        });

        LinearLayout.LayoutParams pillLeft = new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        pillLeft.setMargins(0, 0, dp(3), 0);
        LinearLayout.LayoutParams pillRight = new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        pillRight.setMargins(dp(3), 0, 0, 0);
        modeRow.addView(mModeCliPill, pillLeft);
        modeRow.addView(mModeGuiPill, pillRight);
        container.addView(modeRow, modeRowLp);

        // 5. Collapsible Graphical Options Panel (visible ONLY when Escritorio is chosen)
        mDashGuiPanel = buildGraphicalModeCard();
        container.addView(mDashGuiPanel);
        updateModeToggleVisuals();

        // 6. Hero Section: ESPACIOS + [+ Nuevo]
        LinearLayout spacesHeader = new LinearLayout(this);
        spacesHeader.setOrientation(LinearLayout.HORIZONTAL);
        spacesHeader.setGravity(Gravity.CENTER_VERTICAL);
        spacesHeader.setPadding(dp(2), dp(2), dp(2), dp(8));

        TextView spacesTitle = new TextView(this);
        spacesTitle.setText(tr("ESPACIOS", "SPACES"));
        spacesTitle.setTextColor(Color.parseColor("#8B949E"));
        spacesTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        spacesTitle.setTypeface(Typeface.DEFAULT_BOLD);
        spacesHeader.addView(spacesTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button newSpaceBtn = new Button(this);
        newSpaceBtn.setText(tr("+ Nuevo", "+ New"));
        newSpaceBtn.setAllCaps(false);
        newSpaceBtn.setTextColor(Color.WHITE);
        newSpaceBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        newSpaceBtn.setTypeface(Typeface.DEFAULT_BOLD);
        newSpaceBtn.setMinHeight(0);
        newSpaceBtn.setMinimumHeight(dp(30));
        newSpaceBtn.setPadding(dp(12), dp(4), dp(12), dp(4));
        newSpaceBtn.setBackground(makePillBg("#D70A53"));
        newSpaceBtn.setOnClickListener(v -> showCreateUnifiedSpaceDialog());
        spacesHeader.addView(newSpaceBtn);
        container.addView(spacesHeader);

        mDashSpacesContainer = new LinearLayout(this);
        mDashSpacesContainer.setOrientation(LinearLayout.VERTICAL);
        TextView loadingSpaces = new TextView(this);
        loadingSpaces.setText(tr("Cargando espacios Debian...", "Loading Debian spaces..."));
        loadingSpaces.setTextColor(Color.parseColor("#8B949E"));
        loadingSpaces.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        loadingSpaces.setPadding(dp(8), dp(14), dp(8), dp(14));
        mDashSpacesContainer.addView(loadingSpaces);
        container.addView(mDashSpacesContainer);

        // 7. Minimalist Footer: auto-enter switch + About tap
        LinearLayout footerRow = new LinearLayout(this);
        footerRow.setOrientation(LinearLayout.VERTICAL);
        footerRow.setBackground(makeRoundedBg("#161B22", "#30363D", 10));
        footerRow.setPadding(dp(14), dp(8), dp(14), dp(8));
        LinearLayout.LayoutParams footLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        footLp.setMargins(0, dp(4), 0, 0);

        mDashAutoEnterSwitch = new Switch(this);
        mDashAutoEnterSwitch.setText(tr("Entrar automáticamente al iniciar", "Auto-enter terminal on startup"));
        mDashAutoEnterSwitch.setTextColor(Color.parseColor("#C9D1D9"));
        mDashAutoEnterSwitch.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        mDashAutoEnterSwitch.setChecked(mSettings.isAutoEnterTerminal());
        mDashAutoEnterSwitch.setOnCheckedChangeListener((buttonView, isChecked) ->
            mSettings.setAutoEnterTerminal(isChecked));
        footerRow.addView(mDashAutoEnterSwitch);
        container.addView(footerRow, footLp);

        TextView devFooter = new TextView(this);
        devFooter.setText(tr("DebianTerm • Rust Hybrid • Acerca", "DebianTerm • Rust Hybrid • About"));
        devFooter.setTextColor(Color.parseColor("#6E7681"));
        devFooter.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        devFooter.setGravity(Gravity.CENTER_HORIZONTAL);
        devFooter.setPadding(dp(8), dp(14), dp(8), dp(6));
        devFooter.setOnClickListener(v -> showAboutDialog());
        container.addView(devFooter);

        scroll.addView(container);
        return scroll;
    }

    private void updateModeToggleVisuals() {
        boolean isGui = TerminalSettings.UI_MODE_GUI.equals(mSettings.getLaunchUiMode());
        if (mModeCliPill != null) {
            mModeCliPill.setBackground(!isGui ? makeRoundedBg("#21262D", "#388BFD", 7) : makePillBg("#00000000"));
            mModeCliPill.setTextColor(!isGui ? Color.parseColor("#E6EDF3") : Color.parseColor("#8B949E"));
        }
        if (mModeGuiPill != null) {
            mModeGuiPill.setBackground(isGui ? makeRoundedBg("#1A3524", "#3FB950", 7) : makePillBg("#00000000"));
            mModeGuiPill.setTextColor(isGui ? Color.parseColor("#E6EDF3") : Color.parseColor("#8B949E"));
        }
        if (mDashGuiPanel != null) {
            mDashGuiPanel.setVisibility(isGui ? View.VISIBLE : View.GONE);
        }
    }

    private LinearLayout buildGraphicalModeCard() {
        LinearLayout card = makeCardLayout();

        TextView header = new TextView(this);
        header.setText(tr("OPCIONES DE ESCRITORIO GRÁFICO", "GRAPHICAL DESKTOP OPTIONS"));
        header.setTextColor(Color.parseColor("#8B949E"));
        header.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        header.setTypeface(Typeface.DEFAULT_BOLD);
        card.addView(header);

        // Hybrid backend selector
        TextView backLbl = new TextView(this);
        backLbl.setText(tr("Motor gráfico:", "Graphics backend:"));
        backLbl.setTextColor(Color.parseColor("#C9D1D9"));
        backLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        backLbl.setTypeface(Typeface.DEFAULT_BOLD);
        backLbl.setPadding(0, dp(6), 0, dp(2));
        card.addView(backLbl);

        RadioGroup backendGroup = new RadioGroup(this);
        backendGroup.setOrientation(LinearLayout.HORIZONTAL);
        mBackendX11Rb = new RadioButton(this);
        mBackendX11Rb.setText(tr("⚡ X11 Nativo (60 FPS)", "⚡ Native X11 (60 FPS)"));
        mBackendX11Rb.setTextColor(Color.parseColor("#E6EDF3"));
        mBackendX11Rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        mBackendX11Rb.setId(View.generateViewId());

        mBackendVncRb = new RadioButton(this);
        mBackendVncRb.setText(tr("Visor VNC Integrado", "Built-in VNC Viewer"));
        mBackendVncRb.setTextColor(Color.parseColor("#E6EDF3"));
        mBackendVncRb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        mBackendVncRb.setId(View.generateViewId());

        backendGroup.addView(mBackendX11Rb);
        backendGroup.addView(mBackendVncRb);
        if (DesktopManager.BACKEND_TERMUX_X11.equals(mSettings.getGuiBackend())) {
            mBackendX11Rb.setChecked(true);
        } else {
            mBackendVncRb.setChecked(true);
        }
        mBackendVncRb.setOnClickListener(v -> {
            mSettings.setGuiBackend(DesktopManager.BACKEND_VNC);
            updatePathButtonsForMode();
        });
        mBackendX11Rb.setOnClickListener(v -> {
            mSettings.setGuiBackend(DesktopManager.BACKEND_TERMUX_X11);
            updatePathButtonsForMode();
        });
        card.addView(backendGroup);

        // Built-in X11 status notice (with optional external download fallback only if library missing)
        mX11NoticeBox = new LinearLayout(this);
        mX11NoticeBox.setOrientation(LinearLayout.VERTICAL);
        mX11NoticeBox.setBackground(makeRoundedBg("#0D1117", "#30363D", 6));
        mX11NoticeBox.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams noticeLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        noticeLp.setMargins(0, dp(6), 0, dp(6));
        mX11NoticeBox.setLayoutParams(noticeLp);

        mX11NoticeText = new TextView(this);
        mX11NoticeText.setText(tr("Comprobando motor gráfico X11 Nativo integrado...", "Checking built-in Native X11 engine..."));
        mX11NoticeText.setTextColor(Color.parseColor("#8B949E"));
        mX11NoticeText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        mX11NoticeBox.addView(mX11NoticeText);

        mX11DownloadBtn = makeActionButton(tr("⬇ Descargar Termux:X11 APK (GitHub)", "⬇ Download Termux:X11 APK (GitHub)"), "#1F6FEB", v ->
            DesktopManager.openTermuxX11Download(MainActivity.this));
        mX11DownloadBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        mX11DownloadBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams dlLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlLp.setMargins(0, dp(6), 0, 0);
        mX11NoticeBox.addView(mX11DownloadBtn, dlLp);
        card.addView(mX11NoticeBox);

        // Desktop environment + Resolution
        TextView deskLbl = new TextView(this);
        deskLbl.setText(tr("Escritorio y Resolución:", "Desktop & Resolution:"));
        deskLbl.setTextColor(Color.parseColor("#C9D1D9"));
        deskLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        deskLbl.setTypeface(Typeface.DEFAULT_BOLD);
        deskLbl.setPadding(0, dp(4), 0, dp(2));
        card.addView(deskLbl);

        RadioGroup deskGroup = new RadioGroup(this);
        deskGroup.setOrientation(LinearLayout.HORIZONTAL);
        mDeskXfceRb = new RadioButton(this);
        mDeskXfceRb.setText(tr("XFCE4 (Completo)", "XFCE4 (Full)"));
        mDeskXfceRb.setTextColor(Color.parseColor("#E6EDF3"));
        mDeskXfceRb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        mDeskXfceRb.setId(View.generateViewId());

        mDeskLxdeRb = new RadioButton(this);
        mDeskLxdeRb.setText(tr("LXDE (Ligero)", "LXDE (Lightweight)"));
        mDeskLxdeRb.setTextColor(Color.parseColor("#E6EDF3"));
        mDeskLxdeRb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        mDeskLxdeRb.setId(View.generateViewId());

        deskGroup.addView(mDeskXfceRb);
        deskGroup.addView(mDeskLxdeRb);
        if (DesktopManager.DESKTOP_LXDE.equals(mSettings.getDesktopEnv())) {
            mDeskLxdeRb.setChecked(true);
        } else {
            mDeskXfceRb.setChecked(true);
        }
        mDeskXfceRb.setOnClickListener(v -> {
            mSettings.setDesktopEnv(DesktopManager.DESKTOP_XFCE);
            updateDesktopInstallButton();
        });
        mDeskLxdeRb.setOnClickListener(v -> {
            mSettings.setDesktopEnv(DesktopManager.DESKTOP_LXDE);
            updateDesktopInstallButton();
        });
        card.addView(deskGroup);

        HorizontalScrollView resScroll = new HorizontalScrollView(this);
        resScroll.setHorizontalScrollBarEnabled(false);

        mResGroup = new RadioGroup(this);
        mResGroup.setOrientation(LinearLayout.HORIZONTAL);
        String curRes = mSettings.getGuiResolution();
        for (final String resOpt : TerminalSettings.ALL_GUI_RESOLUTIONS) {
            RadioButton rb = new RadioButton(this);
            rb.setText(TerminalSettings.getGuiResolutionDisplayLabel(resOpt));
            rb.setTextColor(Color.parseColor("#C9D1D9"));
            rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            rb.setId(View.generateViewId());
            mResGroup.addView(rb);
            if (resOpt.equals(curRes)) {
                rb.setChecked(true);
            }
            rb.setOnClickListener(v -> {
                mSettings.setGuiResolution(resOpt);
                syncRunningDesktopFromSettings();
            });
        }
        resScroll.addView(mResGroup, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(resScroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView orientLbl = new TextView(this);
        orientLbl.setText(tr("Orientación de pantalla:", "Screen orientation:"));
        orientLbl.setTextColor(Color.parseColor("#C9D1D9"));
        orientLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        orientLbl.setTypeface(Typeface.DEFAULT_BOLD);
        orientLbl.setPadding(0, dp(4), 0, dp(2));
        card.addView(orientLbl);

        mOrientGroup = new RadioGroup(this);
        mOrientGroup.setOrientation(LinearLayout.HORIZONTAL);

        mOrientAutoRb = new RadioButton(this);
        mOrientAutoRb.setText("Auto");
        mOrientAutoRb.setTextColor(Color.parseColor("#C9D1D9"));
        mOrientAutoRb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        mOrientAutoRb.setId(View.generateViewId());

        mOrientPortraitRb = new RadioButton(this);
        mOrientPortraitRb.setText(tr("Vertical", "Portrait"));
        mOrientPortraitRb.setTextColor(Color.parseColor("#C9D1D9"));
        mOrientPortraitRb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        mOrientPortraitRb.setId(View.generateViewId());

        mOrientLandscapeRb = new RadioButton(this);
        mOrientLandscapeRb.setText(tr("Horizontal", "Landscape"));
        mOrientLandscapeRb.setTextColor(Color.parseColor("#C9D1D9"));
        mOrientLandscapeRb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        mOrientLandscapeRb.setId(View.generateViewId());

        mOrientGroup.addView(mOrientAutoRb);
        mOrientGroup.addView(mOrientPortraitRb);
        mOrientGroup.addView(mOrientLandscapeRb);
        syncGuiOrientationRadios();

        mOrientAutoRb.setOnClickListener(v -> {
            mSettings.setGuiOrientation(TerminalSettings.GUI_ORIENTATION_AUTO);
            updateDesktopOrientButton();
            syncRunningDesktopFromSettings();
        });
        mOrientPortraitRb.setOnClickListener(v -> {
            mSettings.setGuiOrientation(TerminalSettings.GUI_ORIENTATION_PORTRAIT);
            updateDesktopOrientButton();
            syncRunningDesktopFromSettings();
        });
        mOrientLandscapeRb.setOnClickListener(v -> {
            mSettings.setGuiOrientation(TerminalSettings.GUI_ORIENTATION_LANDSCAPE);
            updateDesktopOrientButton();
            syncRunningDesktopFromSettings();
        });
        card.addView(mOrientGroup);

        mGuiDesktopStatusTv = new TextView(this);
        mGuiDesktopStatusTv.setText(tr("Estado escritorio: comprobando...", "Desktop status: checking..."));
        mGuiDesktopStatusTv.setTextColor(Color.parseColor("#8B949E"));
        mGuiDesktopStatusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        mGuiDesktopStatusTv.setTypeface(Typeface.MONOSPACE);
        mGuiDesktopStatusTv.setPadding(0, dp(6), 0, dp(8));
        card.addView(mGuiDesktopStatusTv);

        mInstallDesktopBtn = makeActionButton(tr("⬇ Instalar Escritorio (XFCE4 / LXDE)", "⬇ Install Desktop (XFCE4 / LXDE)"), "#30363D", v ->
            promptInstallDesktopTarget());
        mInstallDesktopBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        card.addView(mInstallDesktopBtn, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        return card;
    }

    private TextView makeHeaderIconButton(String icon, View.OnClickListener listener) {
        TextView tv = new TextView(this);
        tv.setText(icon);
        tv.setTextColor(Color.parseColor("#E6EDF3"));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        tv.setGravity(Gravity.CENTER);
        tv.setMinWidth(dp(38));
        tv.setMinHeight(dp(38));
        tv.setBackground(makeRoundedBg("#161B22", "#30363D", 8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(6), 0, 0, 0);
        tv.setLayoutParams(lp);
        tv.setOnClickListener(listener);
        return tv;
    }

    private LinearLayout makeCardLayout() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(makeRoundedBg("#161B22", "#30363D", 10));
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 0, dp(12));
        card.setLayoutParams(lp);
        return card;
    }

    private TextView makeStatusBadge(String text, String bgHex) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(9), dp(3), dp(9), dp(3));
        tv.setBackground(makePillBg(bgHex));
        return tv;
    }

    private Button makeActionButton(String text, String bgHex, View.OnClickListener listener) {
        Button btn = new Button(this);
        btn.setText(text);
        btn.setAllCaps(false);
        btn.setTextColor(Color.WHITE);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setPadding(dp(12), dp(9), dp(12), dp(9));
        btn.setBackground(makePillBg(bgHex));
        btn.setOnClickListener(listener);
        return btn;
    }

    private GradientDrawable makeRoundedBg(String fillHex, String strokeHex, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.parseColor(fillHex));
        d.setStroke(dp(1), Color.parseColor(strokeHex));
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private View makeStatusDot(String hexColor) {
        View dot = new View(this);
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.OVAL);
        gd.setColor(Color.parseColor(hexColor));
        dot.setBackground(gd);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(8), dp(8));
        lp.rightMargin = dp(8);
        dot.setLayoutParams(lp);
        return dot;
    }

    private TextView makeTonalBadge(String text, String fillHex, String strokeHex, String textHex) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.parseColor(textHex));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(8), dp(2), dp(8), dp(2));
        tv.setBackground(makeRoundedBg(fillHex, strokeHex, 6));
        return tv;
    }

    private Button makeOutlinedActionButton(String text, String textHex, View.OnClickListener listener) {
        Button btn = new Button(this);
        btn.setText(text);
        btn.setAllCaps(false);
        btn.setTextColor(Color.parseColor(textHex));
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setMinHeight(0);
        btn.setMinimumHeight(dp(38));
        btn.setPadding(dp(12), dp(8), dp(12), dp(8));
        btn.setBackground(makeRoundedBg("#21262D", "#30363D", 8));
        btn.setOnClickListener(listener);
        return btn;
    }

    private LinearLayout makeDialogSectionCard(LinearLayout parent, String title) {
        if (title != null && !title.isEmpty()) {
            TextView lbl = new TextView(this);
            lbl.setText(title);
            lbl.setTextColor(Color.parseColor("#8B949E"));
            lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            lbl.setTypeface(Typeface.DEFAULT_BOLD);
            lbl.setPadding(dp(2), dp(8), dp(2), dp(5));
            parent.addView(lbl);
        }
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(makeRoundedBg("#161B22", "#30363D", 10));
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        parent.addView(card, lp);
        return card;
    }

    private LinearLayout makeCleanMenuItemRow(String glyph, String label, String subtitle, Runnable onClick) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(9), dp(14), dp(9));
        row.setClickable(true);
        row.setFocusable(true);
        row.setOnClickListener(v -> {
            if (onClick != null) onClick.run();
        });

        TextView iconTv = new TextView(this);
        iconTv.setText(glyph);
        iconTv.setTextColor(Color.parseColor("#8B949E"));
        iconTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        iconTv.setGravity(Gravity.CENTER);
        iconTv.setMinWidth(dp(22));
        LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(dp(22), ViewGroup.LayoutParams.WRAP_CONTENT);
        iLp.rightMargin = dp(10);
        row.addView(iconTv, iLp);

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        TextView lblTv = new TextView(this);
        lblTv.setText(label);
        lblTv.setTextColor(Color.parseColor("#E6EDF3"));
        lblTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        lblTv.setSingleLine(true);
        lblTv.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(lblTv);

        if (subtitle != null && !subtitle.isEmpty()) {
            TextView subTv = new TextView(this);
            subTv.setText(subtitle);
            subTv.setTextColor(Color.parseColor("#8B949E"));
            subTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            subTv.setSingleLine(true);
            subTv.setEllipsize(TextUtils.TruncateAt.END);
            textCol.addView(subTv);
        }
        row.addView(textCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    // -------------------------------------------------------------------------
    // Terminal Layout & Drawer UI
    // -------------------------------------------------------------------------

    private SlideDrawerLayout buildTerminalDrawerLayout() {
        LinearLayout mainContainer = new LinearLayout(this);
        mainContainer.setOrientation(LinearLayout.VERTICAL);

        // Top clean toolbar (40dp): [ ☰ | Title | ⌂ Pill | ⌨ | ⋮ ]
        mTopBar = new LinearLayout(this);
        mTopBar.setOrientation(LinearLayout.HORIZONTAL);
        mTopBar.setGravity(Gravity.CENTER_VERTICAL);
        mTopBar.setBackgroundColor(Color.parseColor("#161B22"));
        mTopBar.setPadding(dp(6), 0, dp(6), 0);

        mMenuBtn = makeTopButton("☰", v -> mDrawerLayout.toggleDrawer());
        mTopBar.addView(mMenuBtn);

        mTitleView = new TextView(this);
        mTitleView.setText("DebianTerm");
        mTitleView.setTextColor(Color.parseColor("#E6EDF3"));
        mTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        mTitleView.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        mTitleView.setSingleLine(true);
        mTitleView.setEllipsize(TextUtils.TruncateAt.END);
        mTitleView.setPadding(dp(8), 0, dp(6), 0);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        mTopBar.addView(mTitleView, titleLp);

        mChrootPill = new TextView(this);
        mChrootPill.setText(tr("⌂ Inicio", "⌂ Home"));
        mChrootPill.setTextColor(Color.parseColor("#E6EDF3"));
        mChrootPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        mChrootPill.setTypeface(Typeface.DEFAULT_BOLD);
        mChrootPill.setPadding(dp(9), dp(4), dp(9), dp(4));
        mChrootPill.setBackground(makeRoundedBg("#21262D", "#30363D", 6));
        mChrootPill.setOnClickListener(v -> showDashboardView());
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pillLp.setMargins(dp(4), 0, dp(4), 0);
        mTopBar.addView(mChrootPill, pillLp);

        mTopBar.addView(makeTopButton("⌨", v -> toggleSoftKeyboard()));
        mTopBar.addView(makeTopButton("⋮", v -> showTerminalQuickMenu()));

        mainContainer.addView(mTopBar, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(40)));

        mSearchBar = buildSearchBarView();
        mSearchBar.setVisibility(View.GONE);
        mainContainer.addView(mSearchBar, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Terminal view
        mTerminalView = new TerminalView(this, null);
        mTerminalView.setFocusable(true);
        mTerminalView.setFocusableInTouchMode(true);
        mTerminalView.setKeepScreenOn(false);
        mainContainer.addView(mTerminalView, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Extra keys + Text Input toggle dock above IME
        mBottomExtraRow = new LinearLayout(this);
        mBottomExtraRow.setOrientation(LinearLayout.HORIZONTAL);
        mBottomExtraRow.setGravity(Gravity.CENTER_VERTICAL);
        mBottomExtraRow.setBackgroundColor(Color.parseColor("#161B22"));

        mExtraKeys = new ExtraKeysBarView(this);
        mExtraKeys.setListener(new ExtraKeysBarView.Listener() {
            @Override
            public void onKeyButton(String keyCode, boolean ctrl, boolean alt) {
                dispatchExtraKey(keyCode, ctrl, alt);
            }

            @Override
            public void onModifiersChanged() {
                mTerminalView.requestFocus();
            }

            @Override
            public void onSwipeToTextInput() {
                setTextInputMode(true);
            }
        });
        mBottomExtraRow.addView(mExtraKeys, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        mToggleTextInputBtn = new TextView(this);
        mToggleTextInputBtn.setText("📝");
        mToggleTextInputBtn.setTextColor(Color.parseColor("#E6EDF3"));
        mToggleTextInputBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        mToggleTextInputBtn.setGravity(Gravity.CENTER);
        mToggleTextInputBtn.setMinimumWidth(dp(34));
        mToggleTextInputBtn.setPadding(dp(4), 0, dp(4), 0);
        mToggleTextInputBtn.setBackground(makePillBg("#21262D"));
        mToggleTextInputBtn.setOnClickListener(v -> setTextInputMode(true));
        LinearLayout.LayoutParams ttiLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT);
        ttiLp.setMargins(dp(2), dp(2), dp(2), dp(2));
        mBottomExtraRow.addView(mToggleTextInputBtn, ttiLp);

        mainContainer.addView(mBottomExtraRow, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        mTextInputBar = buildTextInputBarView();
        mTextInputBar.setVisibility(View.GONE);
        mainContainer.addView(mTextInputBar, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View drawerContent = buildDrawerContent();
        SlideDrawerLayout drawer = new SlideDrawerLayout(this, mainContainer, drawerContent);
        drawer.setDrawerListener(isOpen -> {
            if (isOpen) {
                if (mTerminalView != null) {
                    mTerminalView.stopTextSelectionMode(true);
                }
                refreshDrawerSessions();
                updateWakeLockUi();
            } else {
                mTerminalView.requestFocus();
            }
        });
        return drawer;
    }

    private View buildDrawerContent() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#161B22"));

        // Compact 1-row Header: Title + Status + quick ⌂ / ⚙ icon buttons
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(Color.parseColor("#0D1117"));
        header.setPadding(dp(14), dp(14), dp(10), dp(12));

        LinearLayout headCol = new LinearLayout(this);
        headCol.setOrientation(LinearLayout.VERTICAL);

        TextView appTitle = new TextView(this);
        appTitle.setText("DebianTerm");
        appTitle.setTextColor(Color.parseColor("#E6EDF3"));
        appTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        appTitle.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        headCol.addView(appTitle);

        mDrawerChrootSummary = new TextView(this);
        mDrawerChrootSummary.setText("Rust Hybrid");
        mDrawerChrootSummary.setTextColor(Color.parseColor("#8B949E"));
        mDrawerChrootSummary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        mDrawerChrootSummary.setSingleLine(true);
        mDrawerChrootSummary.setEllipsize(TextUtils.TruncateAt.END);
        mDrawerChrootSummary.setPadding(0, dp(2), 0, 0);
        headCol.addView(mDrawerChrootSummary);

        header.addView(headCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        header.addView(makeHeaderIconButton("⌂", v -> {
            mDrawerLayout.closeDrawer();
            showDashboardView();
        }));
        header.addView(makeHeaderIconButton("⚙", v -> {
            mDrawerLayout.closeDrawer();
            showSettingsDialog();
        }));
        root.addView(header, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View divider1 = new View(this);
        divider1.setBackgroundColor(Color.parseColor("#30363D"));
        root.addView(divider1, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));

        // Scrollable middle: Active Sessions -> Spaces -> Quick Actions (no nested Tools dialog)
        ScrollView scroll = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(0, dp(6), 0, dp(10));

        LinearLayout sessHead = new LinearLayout(this);
        sessHead.setOrientation(LinearLayout.HORIZONTAL);
        sessHead.setGravity(Gravity.CENTER_VERTICAL);
        sessHead.setPadding(dp(14), dp(6), dp(12), dp(4));

        TextView sessLabel = new TextView(this);
        sessLabel.setText(tr("SESIONES", "SESSIONS"));
        sessLabel.setTextColor(Color.parseColor("#8B949E"));
        sessLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        sessLabel.setTypeface(Typeface.DEFAULT_BOLD);
        sessHead.addView(sessLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView newSessLink = new TextView(this);
        newSessLink.setText(tr("+ Nueva", "+ New"));
        newSessLink.setTextColor(Color.parseColor("#58A6FF"));
        newSessLink.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        newSessLink.setTypeface(Typeface.DEFAULT_BOLD);
        newSessLink.setPadding(dp(6), dp(2), dp(4), dp(2));
        newSessLink.setOnClickListener(v -> showNewSessionChooserDialog());
        sessHead.addView(newSessLink);
        body.addView(sessHead);

        mDrawerSessionsContainer = new LinearLayout(this);
        mDrawerSessionsContainer.setOrientation(LinearLayout.VERTICAL);
        body.addView(mDrawerSessionsContainer);

        View midDiv1 = new View(this);
        midDiv1.setBackgroundColor(Color.parseColor("#21262D"));
        LinearLayout.LayoutParams md1Lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        md1Lp.setMargins(dp(14), dp(8), dp(14), dp(4));
        body.addView(midDiv1, md1Lp);

        LinearLayout spacesHead = new LinearLayout(this);
        spacesHead.setOrientation(LinearLayout.HORIZONTAL);
        spacesHead.setGravity(Gravity.CENTER_VERTICAL);
        spacesHead.setPadding(dp(14), dp(6), dp(12), dp(4));

        TextView spacesLbl = new TextView(this);
        spacesLbl.setText(tr("ESPACIOS", "SPACES"));
        spacesLbl.setTextColor(Color.parseColor("#8B949E"));
        spacesLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        spacesLbl.setTypeface(Typeface.DEFAULT_BOLD);
        spacesHead.addView(spacesLbl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView addSpaceLink = new TextView(this);
        addSpaceLink.setText(tr("+ Nuevo", "+ New"));
        addSpaceLink.setTextColor(Color.parseColor("#58A6FF"));
        addSpaceLink.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        addSpaceLink.setTypeface(Typeface.DEFAULT_BOLD);
        addSpaceLink.setPadding(dp(6), dp(2), dp(4), dp(2));
        addSpaceLink.setOnClickListener(v -> {
            mDrawerLayout.closeDrawer();
            showCreateUnifiedSpaceDialog();
        });
        spacesHead.addView(addSpaceLink);
        body.addView(spacesHead);

        mDrawerSpacesContainer = new LinearLayout(this);
        mDrawerSpacesContainer.setOrientation(LinearLayout.VERTICAL);
        body.addView(mDrawerSpacesContainer);

        View midDiv2 = new View(this);
        midDiv2.setBackgroundColor(Color.parseColor("#21262D"));
        LinearLayout.LayoutParams md2Lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        md2Lp.setMargins(dp(14), dp(8), dp(14), dp(4));
        body.addView(midDiv2, md2Lp);

        TextView quickLbl = new TextView(this);
        quickLbl.setText(tr("ACCESOS", "SHORTCUTS"));
        quickLbl.setTextColor(Color.parseColor("#8B949E"));
        quickLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        quickLbl.setTypeface(Typeface.DEFAULT_BOLD);
        quickLbl.setPadding(dp(14), dp(6), dp(14), dp(2));
        body.addView(quickLbl);

        body.addView(makeCleanMenuItemRow("⚡", tr("Snippets", "Snippets"), null, () -> {
            mDrawerLayout.closeDrawer();
            showSnippetsDialog();
        }));
        body.addView(makeCleanMenuItemRow("▣", tr("Archivos Debian (SAF)", "Debian files (SAF)"), null, () -> {
            mDrawerLayout.closeDrawer();
            openDocumentsProvider();
        }));
        body.addView(makeCleanMenuItemRow("⇪", tr("Respaldo y restauración", "Backup & restore"), null, () -> {
            mDrawerLayout.closeDrawer();
            showBackupRestoreDialog();
        }));
        body.addView(makeCleanMenuItemRow("◎", tr("Diagnóstico del sistema", "System diagnostics"), null, () -> {
            mDrawerLayout.closeDrawer();
            showSystemDiagnosticsDialog();
        }));

        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        View divider2 = new View(this);
        divider2.setBackgroundColor(Color.parseColor("#30363D"));
        root.addView(divider2, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));

        // Minimalist footer: contextual Desktop resume + 1 clean row [ Wake | Shell Android ]
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        actions.setPadding(dp(10), dp(8), dp(10), dp(10));

        mDrawerDesktopBtn = makeDrawerActionButton(tr("Volver al Escritorio", "Return to Desktop"), "#238636", v -> {
            mDrawerLayout.closeDrawer();
            showDesktopView();
        });
        mDrawerDesktopBtn.setGravity(Gravity.CENTER);
        mDrawerDesktopBtn.setVisibility(View.GONE);
        actions.addView(mDrawerDesktopBtn);

        LinearLayout toolsRow = new LinearLayout(this);
        toolsRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        trLp.setMargins(0, dp(2), 0, 0);

        mDrawerWakeLockBtn = makeDrawerCompactButton("Wake: OFF", "#21262D", v ->
            toggleWakeLockFromUi());
        LinearLayout.LayoutParams halfLeft = new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        halfLeft.setMargins(0, 0, dp(3), 0);
        toolsRow.addView(mDrawerWakeLockBtn, halfLeft);

        Button shellBtn = makeDrawerCompactButton(tr("Shell Android", "Android Shell"), "#21262D", v -> {
            mDrawerLayout.closeDrawer();
            if (mLastReport != null && mLastReport.hasRoot) {
                openNewAndroidRootSession();
            } else {
                openNewAndroidShellSession();
            }
        });
        LinearLayout.LayoutParams halfRight = new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        halfRight.setMargins(dp(3), 0, 0, 0);
        toolsRow.addView(shellBtn, halfRight);
        actions.addView(toolsRow, trLp);

        root.addView(actions, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        return root;
    }

    private void showTerminalQuickMenu() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(Color.parseColor("#0D1117"));
        box.setPadding(dp(8), dp(8), dp(8), dp(8));

        final AlertDialog dlg = new AlertDialog.Builder(this)
            .setView(box)
            .create();

        LinearLayout card = makeDialogSectionCard(box, tr("ACCIONES DE TERMINAL", "TERMINAL ACTIONS"));
        card.setPadding(dp(2), dp(4), dp(2), dp(4));

        card.addView(makeCleanMenuItemRow("⎘", tr("Pegar desde portapapeles", "Paste from clipboard"), null, () -> {
            dlg.dismiss();
            pasteFromClipboard();
        }));
        card.addView(makeCleanMenuItemRow("❐", tr("Copiar pantalla visible", "Copy visible screen"), null, () -> {
            dlg.dismiss();
            copyVisibleScreenText();
        }));
        card.addView(makeCleanMenuItemRow("⌕", tr("Buscar en terminal", "Search in terminal"), null, () -> {
            dlg.dismiss();
            toggleSearchBar();
        }));
        card.addView(makeCleanMenuItemRow("⚡", tr("Snippets y comandos", "Snippets & commands"), null, () -> {
            dlg.dismiss();
            showSnippetsDialog();
        }));
        card.addView(makeCleanMenuItemRow("✎",
            mTextInputMode
                ? tr("Volver a barra de teclas extra", "Switch back to extra keys bar")
                : tr("Modo entrada de texto (Gboard)", "Text input bar (Gboard)"),
            null, () -> {
                dlg.dismiss();
                setTextInputMode(!mTextInputMode);
            }));
        card.addView(makeCleanMenuItemRow("+", tr("Nueva terminal", "New terminal"), null, () -> {
            dlg.dismiss();
            showNewSessionChooserDialog();
        }));
        card.addView(makeCleanMenuItemRow("⚙", tr("Ajustes", "Settings"), null, () -> {
            dlg.dismiss();
            showSettingsDialog();
        }));

        dlg.show();
    }

    private TextView makeTopButton(String label, View.OnClickListener clickListener) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(Color.parseColor("#E6EDF3"));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        tv.setGravity(Gravity.CENTER);
        tv.setMinimumWidth(dp(28));
        tv.setMinimumHeight(dp(34));
        tv.setPadding(dp(4), dp(2), dp(4), dp(2));
        tv.setOnClickListener(clickListener);
        return tv;
    }

    private Button makeDrawerActionButton(String text, String bgHex, View.OnClickListener listener) {
        Button btn = new Button(this);
        btn.setText(text);
        btn.setAllCaps(false);
        btn.setTextColor(Color.WHITE);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        btn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        btn.setPadding(dp(12), dp(8), dp(12), dp(8));
        btn.setMinHeight(0);
        btn.setMinimumHeight(dp(38));
        btn.setBackground(makePillBg(bgHex));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(3), 0, dp(3));
        btn.setLayoutParams(lp);
        btn.setOnClickListener(listener);
        return btn;
    }

    private Button makeDrawerCompactButton(String text, String bgHex, View.OnClickListener listener) {
        Button btn = new Button(this);
        btn.setText(text);
        btn.setAllCaps(false);
        btn.setSingleLine(true);
        btn.setEllipsize(TextUtils.TruncateAt.END);
        btn.setTextColor(Color.WHITE);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        btn.setGravity(Gravity.CENTER);
        btn.setPadding(dp(6), dp(7), dp(6), dp(7));
        btn.setMinHeight(0);
        btn.setMinimumHeight(dp(36));
        btn.setBackground(makePillBg(bgHex));
        btn.setOnClickListener(listener);
        return btn;
    }

    private void addChooserDialogButton(LinearLayout parent, String label, String bgHex,
            boolean topMargin, final AlertDialog dlg, final Runnable action) {
        Button btn = makeActionButton(label, bgHex, v -> {
            dlg.dismiss();
            if (action != null) action.run();
        });
        btn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, topMargin ? dp(8) : 0, 0, 0);
        parent.addView(btn, lp);
    }

    private void showNewSessionChooserDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(12), dp(18), dp(10));

        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);

        final AlertDialog dlg = new AlertDialog.Builder(this)
            .setTitle(tr("Nueva terminal", "New terminal"))
            .setView(scroll)
            .setNegativeButton(tr("Cancelar", "Cancel"), null)
            .create();

        boolean hasRoot = mLastReport != null && mLastReport.hasRoot;
        boolean first = true;

        // List all available Root spaces
        if (hasRoot) {
            for (final RootContainerManager.ContainerSpec spec : mSettings.getAllRootContainers()) {
                RootContainerManager.ContainerRuntimeStatus st = mCachedRootSpaces.get(spec.id);
                boolean installed = (st != null && st.exists)
                    || (spec.isDefaultLegacy && mLastReport != null && mLastReport.rootStatus != null && mLastReport.rootStatus.rootfsExists);
                if (!installed) continue;
                String tag = spec.isImageContainer() ? "IMG" : (spec.isDefaultLegacy ? "Root" : "DIR");
                addChooserDialogButton(box, "🐧 " + spec.name + " (" + tag + ")", "#D70A53", !first, dlg, () -> {
                    mDrawerLayout.closeDrawer();
                    openNewRootContainerSession(spec);
                });
                first = false;
            }
        }

        // List all available PRoot spaces
        for (final ProotSpaceManager.ProotSpaceSpec pspec : mSettings.getAllProotSpaces()) {
            ProotManager.ProotStatus pst = mCachedProotSpaces.get(pspec.id);
            boolean installed = (pst != null && pst.rootfsExists)
                || (pspec.isDefaultLegacy && mLastReport != null && mLastReport.prootStatus != null && mLastReport.prootStatus.rootfsExists);
            if (!installed) continue;
            addChooserDialogButton(box, "📦 " + pspec.name + " (PRoot)", "#238636", !first, dlg, () -> {
                mDrawerLayout.closeDrawer();
                openNewProotSpaceSession(pspec);
            });
            first = false;
        }

        addChooserDialogButton(box,
            hasRoot ? tr("⚡ Shell Android (su)", "⚡ Android Shell (su)") : tr("🐚 Shell Android (sh)", "🐚 Android Shell (sh)"), "#21262D", !first, dlg, () -> {
                mDrawerLayout.closeDrawer();
                if (hasRoot) {
                    openNewAndroidRootSession();
                } else {
                    openNewAndroidShellSession();
                }
            });
        addChooserDialogButton(box, tr("+ Crear nuevo espacio Debian...", "+ Create new Debian space..."), "#1F6FEB", true, dlg, () -> {
            mDrawerLayout.closeDrawer();
            showCreateUnifiedSpaceDialog();
        });

        dlg.show();
    }

    private void showDrawerToolsDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(12), dp(18), dp(10));

        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);

        final AlertDialog dlg = new AlertDialog.Builder(this)
            .setTitle(tr("Herramientas", "Tools"))
            .setView(scroll)
            .setNegativeButton(tr("Cerrar", "Close"), null)
            .create();

        boolean storageOk = ProotManager.hasSharedStorageAccess(this);
        boolean bootActive = mSettings.isBootAutostartEnabled();

        addChooserDialogButton(box, tr("⚡ Snippets / Comandos rápidos", "⚡ Snippets / Quick commands"), "#21262D", false, dlg, () -> {
            mDrawerLayout.closeDrawer();
            showSnippetsDialog();
        });
        addChooserDialogButton(box,
            storageOk ? tr("📁 Almacenamiento compartido (/sdcard OK)", "📁 Shared storage (/sdcard OK)") : tr("📁 Configurar almacenamiento (setup-storage)", "📁 Setup shared storage (setup-storage)"),
            storageOk ? "#238636" : "#21262D", true, dlg, () -> {
                mDrawerLayout.closeDrawer();
                runSetupStorageFlow();
            });
        addChooserDialogButton(box, tr("📂 Abrir archivos Debian (SAF)", "📂 Browse Debian files (SAF)"), "#21262D", true, dlg, () -> {
            mDrawerLayout.closeDrawer();
            openDocumentsProvider();
        });
        addChooserDialogButton(box, tr("💾 Respaldo y Restauración (.tar.gz)", "💾 Backup & Restore (.tar.gz)"), "#21262D", true, dlg, () -> {
            mDrawerLayout.closeDrawer();
            showBackupRestoreDialog();
        });
        addChooserDialogButton(box,
            bootActive ? tr("🚀 Autoarranque al iniciar (ACTIVO)", "🚀 Boot autostart (ACTIVE)") : tr("🚀 Autoarranque al iniciar", "🚀 Boot autostart"),
            bootActive ? "#238636" : "#21262D", true, dlg, () -> {
                mDrawerLayout.closeDrawer();
                showBootAutostartDialog();
            });
        addChooserDialogButton(box, tr("🩺 Diagnóstico del sistema", "🩺 System diagnostics"), "#21262D", true, dlg, () -> {
            mDrawerLayout.closeDrawer();
            showSystemDiagnosticsDialog();
        });
        addChooserDialogButton(box, tr("ℹ Acerca de DebianTerm", "ℹ About DebianTerm"), "#21262D", true, dlg, () -> {
            mDrawerLayout.closeDrawer();
            showAboutDialog();
        });

        dlg.show();
    }

    private void showAboutDialog() {
        String ver = "2.4.1";
        try {
            ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {
        }

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(12), dp(18), dp(10));

        TextView info = new TextView(this);
        info.setText(tr(
            "Debian 12 (Bookworm) Chroot & PRoot Terminal para Android con gráficos Sixel y escritorio XFCE4/LXDE.\n\n"
                + "Desarrollado por: TeykerCol (Sergio Romero)\n"
                + "Licencia: GNU GPL v3 (Código Abierto)\n"
                + "Soporte y reportes: GitHub Issues",
            "Debian 12 (Bookworm) Chroot & PRoot Terminal for Android with Sixel graphics and XFCE4/LXDE desktop.\n\n"
                + "Developed by: TeykerCol (Sergio Romero)\n"
                + "License: GNU GPL v3 (Open Source)\n"
                + "Support & bug reports: GitHub Issues"));
        info.setTextColor(Color.parseColor("#E6EDF3"));
        info.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        info.setLineSpacing(0f, 1.15f);
        box.addView(info);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);

        final AlertDialog dlg = new AlertDialog.Builder(this)
            .setTitle("DebianTerm v" + ver)
            .setView(scroll)
            .setPositiveButton(tr("Cerrar", "Close"), null)
            .create();

        addChooserDialogButton(box, tr("☕ Apoyar proyecto en Ko-fi", "☕ Support project on Ko-fi"), "#D9463E", true, dlg,
            () -> openExternalUrl(APP_KOFI_URL));
        addChooserDialogButton(box, tr("💻 Código fuente en GitHub", "💻 Source code on GitHub"), "#1F6FEB", true, dlg,
            () -> openExternalUrl(APP_GITHUB_URL));
        addChooserDialogButton(box, tr("🐛 Reportar fallo (GitHub Issues)", "🐛 Report a bug (GitHub Issues)"), "#21262D", true, dlg,
            () -> openExternalUrl(APP_ISSUES_URL));

        dlg.show();
    }

    private void openExternalUrl(String url) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            startActivity(intent);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, tr("No se encontró navegador para abrir el enlace.", "No browser found to open link."), Toast.LENGTH_LONG).show();
        }
    }

    private GradientDrawable makePillBg(String hex) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.parseColor(hex));
        d.setCornerRadius(dp(6));
        return d;
    }

    // -------------------------------------------------------------------------
    // Session Management (CLI + Graphical Desktop)
    // -------------------------------------------------------------------------

    private void enterOrResumeRootDebianSession() {
        if (mService == null) return;
        mSettings.setInstallMode(TerminalSettings.MODE_ROOT);
        RootContainerManager.ContainerSpec active = mSettings.getActiveRootContainer();
        String spaceKey = SpaceBindMount.spaceKey(
            true,
            (active == null || active.isDefaultLegacy) ? RootContainerManager.DEFAULT_LEGACY_ID : active.id
        );
        TerminalSession existing = mService.findRunningSessionForSpace(spaceKey);
        if (existing != null) {
            showTerminalView();
            switchToSession(existing);
            refreshDrawerSessions();
            updatePathButtonsForMode();
            return;
        }
        mService.pruneFinishedSessions(DebianTermService.SessionKind.DEBIAN_ROOT);
        openNewRootDebianSession();
    }

    private void enterOrResumeProotDebianSession() {
        if (mService == null) return;
        mSettings.setInstallMode(TerminalSettings.MODE_PROOT);
        ProotSpaceManager.ProotSpaceSpec active = mSettings.getActiveProotSpace();
        String spaceKey = SpaceBindMount.spaceKey(
            false,
            (active == null || active.isDefaultLegacy) ? ProotSpaceManager.DEFAULT_LEGACY_ID : active.id
        );
        TerminalSession existing = mService.findRunningSessionForSpace(spaceKey);
        if (existing != null) {
            showTerminalView();
            switchToSession(existing);
            refreshDrawerSessions();
            updatePathButtonsForMode();
            return;
        }
        mService.pruneFinishedSessions(DebianTermService.SessionKind.DEBIAN_PROOT);
        openNewProotDebianSession();
    }

    private void openNewRootDebianSession() {
        openNewRootContainerSession(mSettings.getActiveRootContainer());
    }

    private void openNewRootContainerSession(RootContainerManager.ContainerSpec spec) {
        if (mService == null) return;
        RootContainerManager.ContainerSpec target = (spec != null) ? spec : mSettings.getActiveRootContainer();
        mSettings.setInstallMode(TerminalSettings.MODE_ROOT);
        mSettings.setActiveRootContainerId(target.id);
        showTerminalView();
        TerminalSession session = mService.createRootContainerSession(target, this);
        requestNotificationsPermissionIfNeeded(false);
        switchToSession(session);
        refreshDrawerSessions();
        updateDashboardResumeBar();
        updatePathButtonsForMode();
        updateWakeLockUi();
    }

    private void openNewProotDebianSession() {
        openNewProotSpaceSession(mSettings.getActiveProotSpace());
    }

    private void openNewProotSpaceSession(ProotSpaceManager.ProotSpaceSpec spec) {
        if (mService == null) return;
        ProotSpaceManager.ProotSpaceSpec target = (spec != null) ? spec : mSettings.getActiveProotSpace();
        mSettings.setInstallMode(TerminalSettings.MODE_PROOT);
        mSettings.setActiveProotSpaceId(target.id);
        showTerminalView();
        TerminalSession session = mService.createProotSpaceSession(target, this);
        requestNotificationsPermissionIfNeeded(false);
        switchToSession(session);
        refreshDrawerSessions();
        updateDashboardResumeBar();
        updatePathButtonsForMode();
        updateWakeLockUi();
    }

    private void openNewAndroidRootSession() {
        if (mService == null) return;
        showTerminalView();
        TerminalSession session = mService.createAndroidRootSession(this);
        requestNotificationsPermissionIfNeeded(false);
        switchToSession(session);
        refreshDrawerSessions();
        updateDashboardResumeBar();
        updateWakeLockUi();
    }

    private void openNewAndroidShellSession() {
        if (mService == null) return;
        showTerminalView();
        TerminalSession session = mService.createAndroidShellSession(this);
        requestNotificationsPermissionIfNeeded(false);
        switchToSession(session);
        refreshDrawerSessions();
        updateDashboardResumeBar();
        updateWakeLockUi();
    }

    private String[] resolveActiveSpacePaths(boolean isRootMode) {
        if (isRootMode) {
            RootContainerManager.ContainerSpec activeRoot = mSettings.getActiveRootContainer();
            return new String[]{ activeRoot.rootfsPath, activeRoot.entryScriptPath };
        }
        ProotSpaceManager.ProotSpaceSpec activeProot = mSettings.getActiveProotSpace();
        return new String[]{
            activeProot.getRootfsDir(this).getAbsolutePath(),
            activeProot.getLauncherScript(this).getAbsolutePath()
        };
    }

    private void launchGraphicalSpace(
        final RootContainerManager.ContainerSpec rootSpec,
        final ProotSpaceManager.ProotSpaceSpec prootSpec
    ) {
        if (rootSpec != null) {
            mSettings.setActiveRootContainerId(rootSpec.id);
            mSettings.setInstallMode(TerminalSettings.MODE_ROOT);
            final String desktopId = mSettings.getDesktopEnv();
            final String backend = mSettings.getGuiBackend();
            if (rootSpec.isDefaultLegacy && mLastReport != null && mLastReport.desktopStatus != null) {
                launchGraphicalDebian(true);
                return;
            }
            mBgExecutor.execute(() -> {
                if (rootSpec.isImageContainer()) {
                    RootContainerManager.ensureContainerMounted(rootSpec);
                }
                String qChroot = ChrootManager.shellQuote(rootSpec.rootfsPath);
                String probeCmd =
                    "C=" + qChroot + "; "
                        + "[ -x \"$C/usr/bin/startxfce4\" ] && echo 'XFCE=1'; "
                        + "[ -x \"$C/usr/bin/startlxde\" ] && echo 'LXDE=1'; "
                        + "if [ -x \"$C/usr/bin/Xtigervnc\" ] || [ -x \"$C/usr/bin/Xvnc\" ]; then echo 'VNC=1'; fi";
                String suBin = (mLastReport != null && mLastReport.suPath != null && !mLastReport.suPath.isEmpty())
                    ? mLastReport.suPath : ChrootManager.resolveWorkingSuPath();
                ChrootManager.ExecResult res = ChrootManager.execWithBinary(suBin, true, probeCmd, 5);
                boolean hasXfce = false;
                boolean hasLxde = false;
                boolean hasVnc = false;
                for (String line : res.stdout.split("\\r?\\n")) {
                    String t = line.trim();
                    if ("XFCE=1".equals(t)) hasXfce = true;
                    else if ("LXDE=1".equals(t)) hasLxde = true;
                    else if ("VNC=1".equals(t)) hasVnc = true;
                }
                final boolean hasDesktop = DesktopManager.DESKTOP_LXDE.equals(desktopId) ? hasLxde : hasXfce;
                final boolean vncOk = hasVnc;
                runOnUiThread(() -> launchGraphicalWithAvailability(true, rootSpec.name, desktopId, backend, hasDesktop, vncOk));
            });
            return;
        }
        if (prootSpec != null) {
            mSettings.setActiveProotSpaceId(prootSpec.id);
            mSettings.setInstallMode(TerminalSettings.MODE_PROOT);
            final String desktopId = mSettings.getDesktopEnv();
            final String backend = mSettings.getGuiBackend();
            File rootfs = prootSpec.getRootfsDir(this);
            boolean hasXfce = new File(rootfs, "usr/bin/startxfce4").exists();
            boolean hasLxde = new File(rootfs, "usr/bin/startlxde").exists();
            boolean hasVnc = new File(rootfs, "usr/bin/Xtigervnc").exists()
                || new File(rootfs, "usr/bin/Xvnc").exists();
            boolean hasDesktop = DesktopManager.DESKTOP_LXDE.equals(desktopId) ? hasLxde : hasXfce;
            launchGraphicalWithAvailability(false, prootSpec.name, desktopId, backend, hasDesktop, hasVnc);
        }
    }

    private void launchGraphicalWithAvailability(
        final boolean isRootMode,
        final String spaceLabel,
        final String desktopId,
        final String backend,
        final boolean hasDesktop,
        final boolean hasVnc
    ) {
        if (mService == null) {
            Toast.makeText(this, tr("Servicio de terminal iniciando, inténtalo de nuevo.", "Terminal service starting, please try again."), Toast.LENGTH_SHORT).show();
            return;
        }
        DesktopManager.DesktopStatus ds = mLastReport.desktopStatus;
        if (!hasDesktop || (DesktopManager.BACKEND_VNC.equals(backend) && !hasVnc)) {
            String desktopLabel = DesktopManager.DESKTOP_LXDE.equals(desktopId) ? "LXDE" : "XFCE4";
            new AlertDialog.Builder(this)
                .setTitle(tr("Entorno gráfico no instalado", "Graphical environment not installed"))
                .setMessage(trf(
                    "Para iniciar '%s' en modo gráfico necesitas instalar %s + TigerVNC mediante apt-get (~350–600 MB).\n\n¿Deseas instalarlo ahora?",
                    "To launch '%s' in graphical mode you need to install %s + TigerVNC via apt-get (~350–600 MB).\n\nInstall it now?",
                    spaceLabel, desktopLabel))
                .setPositiveButton(tr("Instalar ahora en terminal", "Install now in terminal"), (d, w) ->
                    startDesktopInstallInTerminal(isRootMode, desktopId))
                .setNegativeButton(tr("Cancelar", "Cancel"), null)
                .show();
            return;
        }
        if (DesktopManager.BACKEND_TERMUX_X11.equals(backend)) {
            if (ds.builtInX11Available) {
                openX11DesktopSession(isRootMode);
                return;
            }
            if (!ds.termuxX11Installed) {
                new AlertDialog.Builder(this)
                    .setTitle(tr("Termux:X11 no está instalado", "Termux:X11 is not installed"))
                    .setMessage(tr(
                        "No se encontró el motor X11 integrado ni la app Termux:X11 en este dispositivo.\n\n"
                            + "Puedes usar el Visor VNC Integrado ahora mismo o descargar Termux:X11 APK.",
                        "Neither the built-in X11 engine nor the Termux:X11 app was found on this device.\n\n"
                            + "You can use the Built-in VNC Viewer right now or download the Termux:X11 APK."))
                    .setPositiveButton(tr("⬇ Descargar Termux:X11 APK", "⬇ Download Termux:X11 APK"), (d, w) ->
                        DesktopManager.openTermuxX11Download(MainActivity.this))
                    .setNeutralButton(tr("Usar Visor VNC Integrado ahora", "Use Built-in VNC Viewer now"), (d, w) -> {
                        mSettings.setGuiBackend(DesktopManager.BACKEND_VNC);
                        if (mBackendVncRb != null) mBackendVncRb.setChecked(true);
                        openVncDesktopSession(isRootMode);
                    })
                    .setNegativeButton(tr("Cancelar", "Cancel"), null)
                    .show();
                return;
            }
            openX11DesktopSession(isRootMode);
        } else {
            openVncDesktopSession(isRootMode);
        }
    }

    private void launchGraphicalDebian(final boolean isRootMode) {
        if (mService == null) {
            Toast.makeText(this, tr("Servicio de terminal iniciando, inténtalo de nuevo.", "Terminal service starting, please try again."), Toast.LENGTH_SHORT).show();
            return;
        }
        final String desktopId = mSettings.getDesktopEnv();
        final String backend = mSettings.getGuiBackend();
        DesktopManager.DesktopStatus ds = mLastReport.desktopStatus;

        boolean hasDesktop = ds.isDesktopInstalled(isRootMode, desktopId);
        boolean hasVnc = isRootMode ? ds.rootVncServerInstalled : ds.prootVncServerInstalled;
        String label = isRootMode ? mSettings.getActiveRootContainer().name : mSettings.getActiveProotSpace().name;
        launchGraphicalWithAvailability(isRootMode, label, desktopId, backend, hasDesktop, hasVnc);
    }

    private void startDesktopInstallInTerminal(boolean isRootMode, String desktopId) {
        if (mService == null) {
            Toast.makeText(this, tr("Servicio de terminal iniciando, inténtalo de nuevo.", "Terminal service starting, please try again."), Toast.LENGTH_SHORT).show();
            return;
        }
        showTerminalView();
        String[] paths = resolveActiveSpacePaths(isRootMode);
        TerminalSession session = mService.createDesktopInstallSession(
            isRootMode,
            paths[0],
            paths[1],
            desktopId,
            this
        );
        switchToSession(session);
        mPendingDesktopInstallRefresh = true;
        ChrootManager.invalidateStatusCache();
        refreshDrawerSessions();
        updateDashboardResumeBar();
    }

    private int[] resolveConfiguredDesktopSize() {
        String resSetting = mSettings.getGuiResolution();
        String orientSetting = mSettings.getGuiOrientation();
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int shortSide = Math.min(dm.widthPixels, dm.heightPixels);
        int longSide = Math.max(dm.widthPixels, dm.heightPixels);

        boolean wantPortrait;
        if (TerminalSettings.GUI_ORIENTATION_PORTRAIT.equals(orientSetting)) {
            wantPortrait = true;
        } else if (TerminalSettings.GUI_ORIENTATION_LANDSCAPE.equals(orientSetting)) {
            wantPortrait = false;
        } else {
            wantPortrait = dm.widthPixels <= dm.heightPixels;
        }

        int barReserve = dp(64);
        int surfaceW = wantPortrait ? shortSide : longSide;
        int surfaceH = wantPortrait ? Math.max(480, longSide - barReserve) : Math.max(480, shortSide - barReserve);
        return DesktopManager.resolveDesktopResolution(resSetting, orientSetting, surfaceW, surfaceH);
    }

    private void openVncDesktopSession(boolean isRootMode) {
        if (mService == null) return;
        mSettings.setInstallMode(isRootMode ? TerminalSettings.MODE_ROOT : TerminalSettings.MODE_PROOT);
        disconnectDesktopBackends();
        if (mActiveDesktopSession != null && mService.hasSession(mActiveDesktopSession)) {
            mService.removeSessionKeepDesktopProcesses(mActiveDesktopSession);
        }
        mActiveDesktopIsX11 = false;
        if (mLorieView != null) mLorieView.setVisibility(View.GONE);
        if (mVncCanvas != null) {
            mVncCanvas.setVisibility(View.VISIBLE);
            mVncCanvas.setTouchpadMode(true);
        }
        updateTouchToggleButton(true);

        int[] res = resolveConfiguredDesktopSize();
        String[] paths = resolveActiveSpacePaths(isRootMode);
        TerminalSession deskSession = mService.createDesktopVncSession(
            isRootMode,
            paths[0],
            paths[1],
            mSettings.getDesktopEnv(),
            res[0],
            res[1],
            this
        );
        mActiveDesktopSession = deskSession;
        requestNotificationsPermissionIfNeeded(false);
        if (deskSession.getEmulator() == null) {
            deskSession.initializeEmulator(80, 24, 16, 32);
        }
        switchToSession(deskSession);
        showDesktopView();
        mDesktopOverlay.setVisibility(View.VISIBLE);
        mDesktopOverlayText.setText(trf("Iniciando %s (%d×%d) en VNC :1...", "Starting %s (%d×%d) on VNC :1...",
            DesktopManager.DESKTOP_LXDE.equals(mSettings.getDesktopEnv()) ? "LXDE" : "XFCE4", res[0], res[1]));

        connectVncClient();
        refreshDrawerSessions();
        updateDashboardResumeBar();
        updateWakeLockUi();
    }

    private void connectVncClient() {
        RfbClient client = new RfbClient();
        mRfbClient = client;
        mVncCanvas.attachClient(client);
        updateDesktopPowerState();
        client.connectWithRetry("127.0.0.1", DesktopManager.VNC_PORT, "", 60, 250L, new RfbClient.FrameListener() {
            @Override
            public void onConnected(int width, int height, String desktopName) {
                runOnUiThread(() -> {
                    mVncCanvas.initFramebuffer(width, height);
                    mDesktopOverlay.setVisibility(View.GONE);
                    scheduleVncResize(250L);
                });
            }

            @Override
            public void onFramebufferResize(int width, int height) {
                runOnUiThread(() -> mVncCanvas.initFramebuffer(width, height));
            }

            @Override
            public void onFrameUpdated(int[] pixels, int width, int height, int x, int y, int w, int h) {
                mVncCanvas.updateFramebufferRect(pixels, width, height, x, y, w, h);
                if (mDesktopOverlay.getVisibility() == View.VISIBLE) {
                    runOnUiThread(() -> mDesktopOverlay.setVisibility(View.GONE));
                }
            }

            @Override
            public void onServerCutText(final String text) {
                if (TextUtils.isEmpty(text)) return;
                runOnUiThread(() -> {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("DebianTerm Desktop", text));
                    }
                });
            }

            @Override
            public void onDisconnected(final String reason) {
                runOnUiThread(() -> {
                    if (mRfbClient != client) return;
                    if (isDesktopVisible()) {
                        mDesktopOverlay.setVisibility(View.VISIBLE);
                        mDesktopOverlayText.setText(tr("Sesión VNC finalizada: ", "VNC session ended: ") + reason);
                    }
                });
            }
        });
        refreshDrawerSessions();
        updateDashboardResumeBar();
        updateWakeLockUi();
    }

    private void openX11DesktopSession(boolean isRootMode) {
        if (mService == null) return;
        mSettings.setInstallMode(isRootMode ? TerminalSettings.MODE_ROOT : TerminalSettings.MODE_PROOT);
        DesktopManager.DesktopStatus ds = mLastReport.desktopStatus;
        String[] paths = resolveActiveSpacePaths(isRootMode);
        if (ds == null || !ds.builtInX11Available) {
            TerminalSession deskSession = mService.createDesktopX11Session(
                isRootMode, paths[0], paths[1],
                mSettings.getDesktopEnv(), ds, this);
            requestNotificationsPermissionIfNeeded(false);
            switchToSession(deskSession);
            showTerminalView();
            refreshDrawerSessions();
            updateDashboardResumeBar();
            updateWakeLockUi();
            DesktopManager.launchTermuxX11App(MainActivity.this);
            return;
        }

        disconnectDesktopBackends();
        if (mActiveDesktopSession != null && mService.hasSession(mActiveDesktopSession)) {
            mService.removeSessionKeepDesktopProcesses(mActiveDesktopSession);
        }

        int[] res = resolveConfiguredDesktopSize();
        boolean fitToScreen = TerminalSettings.GUI_RESOLUTION_FIT.equals(mSettings.getGuiResolution());
        mActiveDesktopIsX11 = true;
        if (mVncCanvas != null) mVncCanvas.setVisibility(View.GONE);
        if (mLorieView != null) {
            mLorieView.setVisibility(View.VISIBLE);
            if (fitToScreen) {
                mLorieView.setFitToScreen(true);
            } else {
                mLorieView.setTargetResolution(res[0], res[1]);
            }
            mLorieView.setTouchpadMode(true);
        }
        updateTouchToggleButton(true);

        TerminalSession deskSession = mService.createDesktopX11Session(
            isRootMode,
            paths[0],
            paths[1],
            mSettings.getDesktopEnv(),
            ds,
            this
        );
        mActiveDesktopSession = deskSession;
        requestNotificationsPermissionIfNeeded(false);
        if (deskSession.getEmulator() == null) {
            deskSession.initializeEmulator(80, 24, 16, 32);
        }
        switchToSession(deskSession);
        showDesktopView();
        mDesktopOverlay.setVisibility(View.VISIBLE);
        mDesktopOverlayText.setText(trf(
            "Iniciando %s (%s%d×%d) en X11 Nativo (60 FPS)...",
            "Starting %s (%s%d×%d) on Native X11 (60 FPS)...",
            DesktopManager.DESKTOP_LXDE.equals(mSettings.getDesktopEnv()) ? "LXDE" : "XFCE4",
            fitToScreen ? tr("Ajustar • ", "Fit • ") : "",
            res[0], res[1]));

        scheduleX11Connect(0);
        refreshDrawerSessions();
        updateDashboardResumeBar();
        updateWakeLockUi();
    }

    private void registerExportedX11Receiver() {
        if (mX11Receiver != null) return;
        mX11Receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null || !CmdEntryPoint.ACTION_START.equals(intent.getAction())) return;
                Bundle bundle = intent.getBundleExtra(null);
                if (bundle == null) return;
                IBinder binder = bundle.getBinder(null);
                if (binder == null) return;
                mX11Service = ICmdEntryInterface.Stub.asInterface(binder);
                if (mActiveDesktopIsX11) {
                    connectLorieToService();
                }
            }
        };
        IntentFilter filter = new IntentFilter(CmdEntryPoint.ACTION_START);
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                Context.class.getMethod("registerReceiver", BroadcastReceiver.class, IntentFilter.class, int.class)
                    .invoke(this, mX11Receiver, filter, 0x2); // Context.RECEIVER_EXPORTED
                return;
            } catch (Exception ignored) {
            }
        }
        registerReceiver(mX11Receiver, filter);
    }

    private void unregisterX11Receiver() {
        if (mX11Receiver == null) return;
        try {
            unregisterReceiver(mX11Receiver);
        } catch (IllegalArgumentException ignored) {
        }
        mX11Receiver = null;
    }

    private void scheduleX11Connect(int attempt) {
        mX11Handler.removeCallbacks(mX11ConnectRunnable);
        mX11ConnectAttempt = attempt;
        mX11Handler.postDelayed(mX11ConnectRunnable, attempt == 0 ? 150L : 250L);
    }

    private void stepX11Connect() {
        if (!mActiveDesktopIsX11 || mLorieView == null || mExitingApp) return;
        if (mLorieView.connected()) {
            mDesktopOverlay.setVisibility(View.GONE);
            return;
        }
        if (mX11Service != null) {
            connectLorieToService();
            if (mLorieView.connected()) return;
        } else {
            mLorieView.requestConnection();
        }
        if (mX11ConnectAttempt < 60) {
            scheduleX11Connect(mX11ConnectAttempt + 1);
        } else if (isDesktopVisible()) {
            mDesktopOverlay.setVisibility(View.VISIBLE);
            mDesktopOverlayText.setText(tr(
                "No se pudo conectar con X11 Nativo (:0).\nPulsa 'Ver consola del servidor' para revisar el registro.",
                "Could not connect to Native X11 (:0).\nTap 'View server console' to inspect the log."));
        }
    }

    private void connectLorieToService() {
        if (!mActiveDesktopIsX11 || mLorieView == null || mX11Service == null) return;
        if (mLorieView.connected()) {
            mDesktopOverlay.setVisibility(View.GONE);
            return;
        }
        try {
            ParcelFileDescriptor xConn = mX11Service.getXConnection();
            if (xConn != null) {
                mLorieView.connect(xConn.detachFd());
                try {
                    ParcelFileDescriptor logcatFd = mX11Service.getLogcatOutput();
                    if (logcatFd != null) {
                        mLorieView.startLogcat(logcatFd.detachFd());
                    }
                } catch (Exception ignored) {
                }
                mLorieView.sendSurface();
                mLorieView.triggerCallback();
                mX11Handler.removeCallbacks(mX11ConnectRunnable);
                mDesktopOverlay.setVisibility(View.GONE);
            }
        } catch (Exception e) {
            Log.w(LOG_TAG, "X11 service connection attempt failed", e);
            mX11Service = null;
        }
    }

    private void stopActiveDesktop() {
        disconnectDesktopBackends();
        if (mService != null && mActiveDesktopSession != null) {
            mService.removeSession(mActiveDesktopSession);
            if (mCurrentSession == mActiveDesktopSession) {
                List<TerminalSession> rem = mService.getSessions();
                mCurrentSession = rem.isEmpty() ? null : rem.get(rem.size() - 1);
                if (mCurrentSession != null) {
                    mTerminalView.attachSession(mCurrentSession);
                }
            }
        }
        mActiveDesktopSession = null;
        showDashboardView();
        refreshDrawerSessions();
    }

    private void disconnectDesktopBackends() {
        disconnectRfbClient();
        disconnectX11Client();
        updateDesktopPowerState();
    }

    private void disconnectX11Client() {
        mActiveDesktopIsX11 = false;
        mX11Handler.removeCallbacks(mX11ConnectRunnable);
        mX11Service = null;
        if (mLorieView != null) {
            mLorieView.connect(-1);
            mLorieView.setVisibility(View.GONE);
        }
    }

    private void disconnectRfbClient() {
        mX11Handler.removeCallbacks(mVncResizeRunnable);
        RfbClient c = mRfbClient;
        mRfbClient = null;
        if (mVncCanvas != null) {
            mVncCanvas.detachClient();
        }
        if (c != null) {
            c.disconnect();
        }
    }

    private void switchToSession(TerminalSession session) {
        if (session == null) return;
        mCurrentSession = session;
        TerminalEmulator em = session.getEmulator();
        if (em != null) {
            em.setSixelEnabled(mSettings.isSixelEnabled());
        }
        mTerminalView.attachSession(session);
        if (isTerminalVisible()) {
            mTerminalView.requestFocus();
        }
        updateSessionTitle();
        refreshDrawerSessions();
        if (isSearchBarVisible()) {
            performTerminalSearch(false);
        }
    }

    private void updateSessionTitle() {
        if (mTitleView == null) return;
        if (mService != null && mCurrentSession != null) {
            String prefix = mService.isWakeLockHeld() ? "⚡ " : "";
            mTitleView.setText(prefix + mService.getSessionDisplayName(mCurrentSession));
        } else {
            mTitleView.setText("DebianTerm");
        }
    }

    private void toggleWakeLockFromUi() {
        if (mService == null || mService.getSessions().isEmpty()) {
            boolean willEnable = !mSettings.isAutoWakeLockEnabled();
            mSettings.setAutoWakeLockEnabled(willEnable);
            updateWakeLockUi();
            if (willEnable) {
                requestNotificationsPermissionIfNeeded(false);
                Toast.makeText(this, tr("Wake Lock activado (se aplicará al abrir sesión).", "Wake Lock enabled (applies when opening a session)."), Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, tr("Wake Lock desactivado.", "Wake Lock disabled."), Toast.LENGTH_SHORT).show();
            }
            return;
        }
        boolean willEnable = !mService.isWakeLockHeld();
        mSettings.setAutoWakeLockEnabled(willEnable);
        mService.setWakeLockEnabled(willEnable);
        updateWakeLockUi();
        if (willEnable) {
            requestNotificationsPermissionIfNeeded(false);
            String msg = DebianTermService.isIgnoringBatteryOptimizations(this)
                ? tr("Wake Lock (CPU + WiFi) activado.", "Wake Lock (CPU + WiFi) enabled.")
                : tr("Wake Lock (CPU + WiFi) activo. Recomendado desactivar optimización de batería (Doze).", "Wake Lock (CPU + WiFi) active. Disabling battery optimization (Doze) is recommended.");
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
        } else {
            Toast.makeText(this, tr("Wake Lock liberado.", "Wake Lock released."), Toast.LENGTH_SHORT).show();
        }
    }

    private void updateWakeLockUi() {
        updateSessionTitle();
        if (mDrawerWakeLockBtn != null) {
            boolean held = mService != null && mService.isWakeLockHeld();
            boolean wifi = mService != null && mService.isWifiLockHeld();
            boolean persisted = mSettings != null && mSettings.isAutoWakeLockEnabled()
                && (mService == null || mService.getSessions().isEmpty());
            if (held) {
                mDrawerWakeLockBtn.setText(wifi ? "Wake: CPU+WiFi" : "Wake: CPU");
                mDrawerWakeLockBtn.setTextColor(Color.parseColor("#E3B341"));
                mDrawerWakeLockBtn.setBackground(makeRoundedBg("#1B170A", "#9E6A03", 6));
            } else if (persisted) {
                mDrawerWakeLockBtn.setText("Wake: ON");
                mDrawerWakeLockBtn.setTextColor(Color.parseColor("#E3B341"));
                mDrawerWakeLockBtn.setBackground(makeRoundedBg("#1B170A", "#9E6A03", 6));
            } else {
                mDrawerWakeLockBtn.setText("Wake: OFF");
                mDrawerWakeLockBtn.setTextColor(Color.parseColor("#C9D1D9"));
                mDrawerWakeLockBtn.setBackground(makeRoundedBg("#21262D", "#30363D", 6));
            }
        }
    }

    private void requestNotificationsPermissionIfNeeded(boolean openSettingsFallback) {
        if (DebianTermService.areNotificationsEnabled(this)) {
            return;
        }
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(PERM_POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                if (!openSettingsFallback) {
                    if (!mNotifPromptedThisRun) {
                        mNotifPromptedThisRun = true;
                        requestPermissions(new String[]{PERM_POST_NOTIFICATIONS}, REQ_POST_NOTIFICATIONS);
                    }
                    return;
                }
                if (!mNotifPromptedThisRun || shouldShowRequestPermissionRationale(PERM_POST_NOTIFICATIONS)) {
                    mNotifPromptedThisRun = true;
                    requestPermissions(new String[]{PERM_POST_NOTIFICATIONS}, REQ_POST_NOTIFICATIONS);
                    return;
                }
            }
        }
        if (!openSettingsFallback) return;
        try {
            Intent intent;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                intent = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
            } else {
                intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName()));
            }
            startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException e) {
            try {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName())));
            } catch (ActivityNotFoundException ignored) {
                Toast.makeText(this, tr("Activa las notificaciones en Ajustes del sistema.", "Enable notifications in system Settings."), Toast.LENGTH_LONG).show();
            }
        }
    }

    private void requestIgnoreBatteryOptimizations() {
        if (DebianTermService.isIgnoringBatteryOptimizations(this)) {
            Toast.makeText(this, tr("DebianTerm ya está excluida de optimización de batería (Doze).", "DebianTerm is already excluded from battery optimization (Doze)."), Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:" + getPackageName())));
        } catch (ActivityNotFoundException | SecurityException e) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (ActivityNotFoundException ignored) {
                Toast.makeText(this, tr("Desactiva la optimización de batería manualmente en Ajustes.", "Disable battery optimization manually in Settings."), Toast.LENGTH_LONG).show();
            }
        }
    }

    private void runSetupStorageFlow() {
        if (ProotManager.hasSharedStorageAccess(this)) {
            mBgExecutor.execute(() -> {
                try {
                    File rootfs = ProotManager.getRootfsDir(MainActivity.this);
                    if (rootfs.isDirectory()) {
                        ProotManager.setupStorageLinks(rootfs);
                        ProotManager.installLauncherScript(MainActivity.this, mSettings.isProotDisableSeccomp());
                    }
                    runOnUiThread(() -> {
                        Toast.makeText(MainActivity.this,
                            tr("✓ Almacenamiento configurado: /sdcard y ~/storage listos.", "✓ Storage configured: /sdcard and ~/storage ready."),
                            Toast.LENGTH_LONG).show();
                        updateWakeLockUi();
                        runRequirementsCheckAsync(false);
                    });
                } catch (IOException e) {
                    runOnUiThread(() -> Toast.makeText(MainActivity.this,
                        tr("Error configurando ~/storage: ", "Error configuring ~/storage: ") + e.getMessage(),
                        Toast.LENGTH_LONG).show());
                }
            });
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Toast.makeText(this,
                tr("Activa 'Permitir administrar todos los archivos' para usar /sdcard en Debian Sin Root.", "Enable 'Allow access to manage all files' to use /sdcard in Rootless Debian."),
                Toast.LENGTH_LONG).show();
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
            } catch (ActivityNotFoundException | SecurityException e) {
                try {
                    startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                } catch (ActivityNotFoundException ignored) {
                    Toast.makeText(this,
                        tr("Concede acceso a archivos manualmente en Ajustes de Android.", "Grant file access manually in Android Settings."),
                        Toast.LENGTH_LONG).show();
                }
            }
        } else {
            requestPermissions(new String[]{
                android.Manifest.permission.READ_EXTERNAL_STORAGE,
                android.Manifest.permission.WRITE_EXTERNAL_STORAGE
            }, REQ_STORAGE_PERMISSION);
        }
    }

    private void updateDashboardResumeBar() {
        boolean hasDesktop = mActiveDesktopSession != null && mActiveDesktopSession.isRunning();
        if (mDrawerDesktopBtn != null) {
            mDrawerDesktopBtn.setVisibility(hasDesktop ? View.VISIBLE : View.GONE);
        }
        if (mDashResumeContainer == null || mDashResumeBtn == null) return;
        int running = (mService != null) ? mService.getRunningSessionCount() : 0;
        int total = (mService != null) ? mService.getSessions().size() : 0;
        if (mDashResumeGuiBtn != null) {
            mDashResumeGuiBtn.setVisibility(hasDesktop ? View.VISIBLE : View.GONE);
        }
        if (total > 0 || hasDesktop) {
            mDashResumeContainer.setVisibility(View.VISIBLE);
            mDashResumeBtn.setVisibility(total > 0 ? View.VISIBLE : View.GONE);
            if (running > 0) {
                mDashResumeBtn.setText(trf("↩ Volver a la terminal activa (%d)", "↩ Return to active terminal (%d)", running));
            } else {
                mDashResumeBtn.setText(trf("↩ Ver terminal finalizada (%d)", "↩ View finished terminal (%d)", total));
            }
        } else {
            mDashResumeContainer.setVisibility(View.GONE);
        }
    }

    private void refreshDrawerSessions() {
        updateDashboardResumeBar();
        if (mDrawerSessionsContainer == null || mService == null) return;
        mDrawerSessionsContainer.removeAllViews();
        List<TerminalSession> sessions = mService.getSessions();
        if (sessions.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText(tr("Sin sesiones activas", "No active sessions"));
            empty.setTextColor(Color.parseColor("#6E7681"));
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            empty.setPadding(dp(14), dp(4), dp(14), dp(6));
            mDrawerSessionsContainer.addView(empty);
            return;
        }
        for (int i = 0; i < sessions.size(); i++) {
            final TerminalSession s = sessions.get(i);
            boolean active = (s == mCurrentSession);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(12), dp(8), dp(8), dp(8));
            row.setBackgroundColor(active ? Color.parseColor("#21262D") : Color.TRANSPARENT);

            View indicator = new View(this);
            indicator.setBackgroundColor(active ? mActiveAccentColor : Color.TRANSPARENT);
            row.addView(indicator, new LinearLayout.LayoutParams(dp(4), dp(24)));

            TextView nameTv = new TextView(this);
            String label = mService.getSessionDisplayName(s);
            if (!s.isRunning()) {
                label += tr(" (finalizada)", " (finished)");
            }
            nameTv.setText(label);
            nameTv.setTextColor(active ? Color.WHITE : Color.parseColor("#C9D1D9"));
            nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            nameTv.setSingleLine(true);
            nameTv.setEllipsize(TextUtils.TruncateAt.END);
            nameTv.setPadding(dp(10), 0, dp(6), 0);
            row.addView(nameTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView closeTv = new TextView(this);
            closeTv.setText("✕");
            closeTv.setTextColor(Color.parseColor("#8B949E"));
            closeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            closeTv.setPadding(dp(10), dp(4), dp(8), dp(4));
            closeTv.setOnClickListener(v -> closeSession(s));
            row.addView(closeTv);

            row.setOnClickListener(v -> {
                switchToSession(s);
                mDrawerLayout.closeDrawer();
            });
            row.setOnLongClickListener(v -> {
                promptRenameSession(s);
                return true;
            });

            mDrawerSessionsContainer.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    private void closeSession(TerminalSession session) {
        closeSession(session, false);
    }

    private void closeSession(TerminalSession session, boolean exitAppIfLast) {
        if (mService == null || session == null) return;
        DebianTermService.SessionKind closedKind = mService.getSessionKind(session);
        if (session == mActiveDesktopSession) {
            disconnectDesktopBackends();
            mActiveDesktopSession = null;
        }
        boolean wasCurrent = (session == mCurrentSession);
        mService.removeSession(session);
        mService.pruneCleanlyFinishedSessions();
        List<TerminalSession> remaining = mService.getSessions();
        if (exitAppIfLast && isTerminalVisible()
            && DebianTermService.shouldExitAppAfterSessionClosed(closedKind, remaining.size())) {
            exitAppSafely(true);
            return;
        }
        if (wasCurrent) {
            if (!remaining.isEmpty()) {
                switchToSession(remaining.get(remaining.size() - 1));
            } else {
                mCurrentSession = null;
                mTitleView.setText("DebianTerm");
                showDashboardView();
            }
        }
        refreshDrawerSessions();
        updatePathButtonsForMode();
    }

    private void exitAppSafely(boolean stopService) {
        if (mExitingApp) return;
        mExitingApp = true;
        hideSoftKeyboard();
        disconnectDesktopBackends();
        mActiveDesktopSession = null;
        mCurrentSession = null;
        if (mTerminalView != null) {
            mTerminalView.stopTextSelectionMode(true);
            mTerminalView.setTerminalCursorBlinkerState(false, true);
        }
        if (mService != null) {
            mService.setClientVisible(false);
            mService.setEventListener(null);
            if (stopService) {
                mService.stopAllSessionsAndSelf();
            }
        }
        if (mBound) {
            try {
                unbindService(mServiceConnection);
            } catch (IllegalArgumentException ignored) {
            }
            mBound = false;
            mService = null;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            finishAndRemoveTask();
        } else {
            finish();
        }
    }

    private void promptRenameSession(final TerminalSession session) {
        final EditText input = new EditText(this);
        input.setSingleLine(true);
        if (mService != null) {
            input.setText(mService.getSessionDisplayName(session));
            input.setSelection(input.getText().length());
        }
        new AlertDialog.Builder(this)
            .setTitle(tr("Renombrar sesión", "Rename session"))
            .setView(input)
            .setPositiveButton(tr("Guardar", "Save"), (d, w) -> {
                if (mService != null) {
                    mService.renameSession(session, input.getText().toString());
                    updateSessionTitle();
                    refreshDrawerSessions();
                }
            })
            .setNegativeButton(tr("Cancelar", "Cancel"), null)
            .show();
    }

    // -------------------------------------------------------------------------
    // Requirements Verification & Dashboard Rendering
    // -------------------------------------------------------------------------

    private void runRequirementsCheckAsync(final boolean allowAutoEnter) {
        runRequirementsCheckAsync(allowAutoEnter, false);
    }

    private void runRequirementsCheckAsync(final boolean allowAutoEnter, final boolean forceRootRefresh) {
        if (mCheckInFlight) return;
        mCheckInFlight = true;
        boolean showLoadingState = mLastReport.items.isEmpty() || forceRootRefresh;
        if (showLoadingState) {
            if (mDashCheckSpinner != null) {
                mDashCheckSpinner.setVisibility(View.VISIBLE);
            }
            if (mDashSubtitleTv != null) {
                mDashSubtitleTv.setText(tr("Rust Hybrid • Verificando sistema...", "Rust Hybrid • Checking system..."));
            }
        }

        mBgExecutor.execute(() -> {
            final SystemRequirements.Report report = SystemRequirements.runCheck(
                MainActivity.this, mSettings, forceRootRefresh);
            final java.util.Map<String, RootContainerManager.ContainerRuntimeStatus> rootMap = report.hasRoot
                ? RootContainerManager.inspectAllContainers(mSettings.getAllRootContainers())
                : Collections.emptyMap();
            final java.util.Map<String, ProotManager.ProotStatus> prootMap = new java.util.LinkedHashMap<>();
            for (ProotSpaceManager.ProotSpaceSpec pspec : mSettings.getAllProotSpaces()) {
                if (pspec.isDefaultLegacy) {
                    prootMap.put(pspec.id, report.prootStatus);
                } else {
                    prootMap.put(pspec.id, ProotManager.inspectStatus(
                        MainActivity.this,
                        pspec.getRootfsDir(MainActivity.this),
                        pspec.getLauncherScript(MainActivity.this)));
                }
            }
            runOnUiThread(() -> {
                mCheckInFlight = false;
                mLastReport = report;
                mCachedRootSpaces = rootMap;
                mCachedProotSpaces = prootMap;
                if (mDashCheckSpinner != null) {
                    mDashCheckSpinner.setVisibility(View.GONE);
                }
                renderDashboardReport(report);
                updateChrootStatusBadges(report);
                scheduleSplashDismiss();
                if (allowAutoEnter && mSettings.isAutoEnterTerminal() && mService != null && mService.getSessions().isEmpty()) {
                    tryAutoEnterPreferredMode(report);
                }
            });
        });
    }

    private void tryAutoEnterPreferredMode(SystemRequirements.Report report) {
        String preferredPath = mSettings.getInstallMode();
        boolean useGui = TerminalSettings.UI_MODE_GUI.equals(mSettings.getLaunchUiMode());

        RootContainerManager.ContainerSpec activeRoot = mSettings.getActiveRootContainer();
        RootContainerManager.ContainerRuntimeStatus activeRootSt = mCachedRootSpaces.get(activeRoot.id);
        boolean rootReady = report.hasRoot && ((activeRootSt != null && activeRootSt.exists) || report.rootStatus.rootfsExists);

        ProotSpaceManager.ProotSpaceSpec activeProot = mSettings.getActiveProotSpace();
        ProotManager.ProotStatus activeProotSt = mCachedProotSpaces.get(activeProot.id);
        boolean prootReady = report.prootBinariesReady
            && ((activeProotSt != null && activeProotSt.rootfsExists) || report.prootStatus.rootfsExists);

        Boolean chosenIsRoot = null;
        if (TerminalSettings.MODE_ROOT.equals(preferredPath) && rootReady) {
            chosenIsRoot = Boolean.TRUE;
        } else if (TerminalSettings.MODE_PROOT.equals(preferredPath) && prootReady) {
            chosenIsRoot = Boolean.FALSE;
        } else if (rootReady) {
            chosenIsRoot = Boolean.TRUE;
        } else if (prootReady) {
            chosenIsRoot = Boolean.FALSE;
        }
        if (chosenIsRoot == null) return;

        if (useGui) {
            DesktopManager.DesktopStatus ds = report.desktopStatus;
            boolean hasDesktop = ds.isDesktopInstalled(chosenIsRoot, mSettings.getDesktopEnv());
            boolean hasVnc = chosenIsRoot ? ds.rootVncServerInstalled : ds.prootVncServerInstalled;
            boolean hasGui = hasDesktop
                && (!DesktopManager.BACKEND_VNC.equals(mSettings.getGuiBackend()) || hasVnc);
            if (hasGui) {
                launchGraphicalDebian(chosenIsRoot);
                return;
            }
        }
        if (chosenIsRoot) {
            openNewRootDebianSession();
        } else {
            openNewProotDebianSession();
        }
    }

    private int countInstalledSpacesCount(SystemRequirements.Report r) {
        int count = 0;
        if (r != null && r.hasRoot) {
            for (RootContainerManager.ContainerSpec spec : mSettings.getAllRootContainers()) {
                RootContainerManager.ContainerRuntimeStatus st = mCachedRootSpaces.get(spec.id);
                boolean installed = (st != null && st.exists)
                    || (spec.isDefaultLegacy && r.rootStatus != null && r.rootStatus.rootfsExists);
                if (installed) count++;
            }
        }
        for (ProotSpaceManager.ProotSpaceSpec pspec : mSettings.getAllProotSpaces()) {
            ProotManager.ProotStatus pst = mCachedProotSpaces.get(pspec.id);
            boolean installed = (pst != null && pst.rootfsExists)
                || (pspec.isDefaultLegacy && r != null && r.prootStatus != null && r.prootStatus.rootfsExists);
            if (installed) count++;
        }
        return count;
    }

    private int countSystemWarnings(SystemRequirements.Report r) {
        if (r == null) return 0;
        int w = 0;
        if (!r.meetsMinimumRequirements()) w++;
        if (!r.hasEnoughStorageForInstall() && countInstalledSpacesCount(r) == 0) w++;
        if (!r.ignoringBatteryOptimizations) w++;
        if (!r.notificationsEnabled) w++;
        if (!r.sharedStorageGranted) w++;
        if (r.phantomStatus != null && r.phantomStatus.affectedApi && !r.phantomStatus.knownMitigated) w++;
        return w;
    }

    private static String formatFreeStorageShort(long freeMb) {
        if (freeMb <= 0L) return "";
        if (freeMb >= 1024L) {
            return trf("%.1f GB libres", "%.1f GB free", freeMb / 1024.0);
        }
        return trf("%d MB libres", "%d MB free", freeMb);
    }

    private void renderDashboardReport(SystemRequirements.Report r) {
        if (mDashSpacesContainer == null) return;

        // 1. Minimalist clickable status subtitle (tap opens Diagnostics)
        if (mDashSubtitleTv != null) {
            String modeTag = r.hasRoot ? "Root OK" : (r.prootBinariesReady ? tr("Sin Root (PRoot)", "Rootless (PRoot)") : tr("Sin motor", "No engine"));
            String storageTag = formatFreeStorageShort(r.freeStorageMb);
            String dotPrefix = r.hasRoot ? "● " : (r.prootBinariesReady ? "● " : "○ ");
            mDashSubtitleTv.setText(storageTag.isEmpty()
                ? (dotPrefix + modeTag + "  ›")
                : (dotPrefix + modeTag + " · " + storageTag + "  ›"));
            mDashSubtitleTv.setTextColor(Color.parseColor(r.hasRoot ? "#3FB950" : "#8B949E"));
        }

        // 2. Smart 1-line System Alert Pill (only visible when warnings/errors exist)
        if (mDashAlertPill != null) {
            int warnings = countSystemWarnings(r);
            if (!r.meetsMinimumRequirements()) {
                mDashAlertPill.setText(tr("✕ Requisitos mínimos no cumplidos • Toca para revisar ›", "✕ Minimum requirements not met • Tap to review ›"));
                mDashAlertPill.setTextColor(Color.parseColor("#FF7B72"));
                mDashAlertPill.setBackground(makeRoundedBg("#240E11", "#F85149", 8));
                mDashAlertPill.setVisibility(View.VISIBLE);
            } else if (warnings > 0) {
                mDashAlertPill.setText(warnings == 1
                    ? tr("⚠ 1 aviso del sistema • Toca para revisar ›", "⚠ 1 system warning • Tap to review ›")
                    : trf("⚠ %d avisos del sistema • Toca para revisar ›", "⚠ %d system warnings • Tap to review ›", warnings));
                mDashAlertPill.setTextColor(Color.parseColor("#E3B341"));
                mDashAlertPill.setBackground(makeRoundedBg("#1B170A", "#9E6A03", 8));
                mDashAlertPill.setVisibility(View.VISIBLE);
            } else {
                mDashAlertPill.setVisibility(View.GONE);
            }
        }

        // 3. Graphical Mode Panel update (collapsible under Escritorio tab)
        DesktopManager.DesktopStatus ds = r.desktopStatus;
        if (mX11NoticeBox != null && mX11NoticeText != null && mX11DownloadBtn != null) {
            if (ds.builtInX11Available) {
                mX11NoticeBox.setBackground(makeRoundedBg("#0D1117", "#238636", 6));
                mX11NoticeText.setText(tr("✓ Motor X11 Nativo (Lorie 60 FPS) integrado — Sin instalar apps externas.", "✓ Built-in Native X11 engine (Lorie 60 FPS) — No external apps needed."));
                mX11NoticeText.setTextColor(Color.parseColor("#3FB950"));
                mX11DownloadBtn.setVisibility(View.GONE);
            } else if (ds.termuxX11Installed) {
                mX11NoticeBox.setBackground(makeRoundedBg("#0D1117", "#238636", 6));
                mX11NoticeText.setText(trf("✓ Termux:X11 v%s detectado — VNC o X11 listos.", "✓ Termux:X11 v%s detected — VNC or X11 ready.", ds.termuxX11Version));
                mX11NoticeText.setTextColor(Color.parseColor("#3FB950"));
                mX11DownloadBtn.setVisibility(View.GONE);
            } else {
                mX11NoticeBox.setBackground(makeRoundedBg("#0D1117", "#1F6FEB", 6));
                mX11NoticeText.setText(tr("ℹ Puedes usar el Visor VNC Integrado o descargar Termux:X11 APK.", "ℹ You can use the Built-in VNC Viewer or download the Termux:X11 APK."));
                mX11NoticeText.setTextColor(Color.parseColor("#79C0FF"));
                mX11DownloadBtn.setVisibility(View.VISIBLE);
            }
        }

        if (mGuiDesktopStatusTv != null) {
            String rootGui = !r.rootStatus.rootfsExists
                ? tr("sin Debian", "no Debian")
                : (ds.rootDesktopInstalled
                    ? (ds.rootDesktopName + (ds.rootVncServerInstalled ? " + VNC ✓" : tr(" (falta VNC)", " (missing VNC)")))
                    : tr("sin escritorio", "no desktop"));
            String prootGui = !r.prootStatus.rootfsExists
                ? tr("sin Debian", "no Debian")
                : (ds.prootDesktopInstalled
                    ? (ds.prootDesktopName + (ds.prootVncServerInstalled ? " + VNC ✓" : tr(" (falta VNC)", " (missing VNC)")))
                    : tr("sin escritorio", "no desktop"));
            mGuiDesktopStatusTv.setText(trf("Escritorio → Root: %s | PRoot: %s", "Desktop → Root: %s | PRoot: %s", rootGui, prootGui));
        }

        updateModeToggleVisuals();
        updateDesktopInstallButton();
        renderUnifiedSpaces(r);

        if (r != null && r.hasRoot && r.rootStatus != null && r.rootStatus.entryScriptExists) {
            String legacyKey = SpaceBindMount.spaceKey(true, RootContainerManager.DEFAULT_LEGACY_ID);
            ChrootManager.upgradeGeneratedEntryScriptIfOutdatedAsync(
                mSettings.getChrootPath(), mSettings.getEntryScriptPath(), mSettings.getSpaceBindMounts(legacyKey));
            for (RootContainerManager.ContainerSpec spec : mSettings.getAllRootContainers()) {
                if (!spec.isDefaultLegacy) {
                    RootContainerManager.upgradeManagedContainerScriptIfOutdatedAsync(
                        spec, mSettings.getSpaceBindMounts(SpaceBindMount.spaceKey(true, spec.id)));
                }
            }
        }

        if (mDashAutoEnterSwitch != null) {
            mDashAutoEnterSwitch.setChecked(mSettings.isAutoEnterTerminal());
        }
    }

    private void updateDesktopInstallButton() {
        if (mInstallDesktopBtn == null) return;
        SystemRequirements.Report r = mLastReport;
        if (r == null || r.rootStatus == null || r.prootStatus == null || r.desktopStatus == null) {
            mInstallDesktopBtn.setEnabled(false);
            mInstallDesktopBtn.setText(tr("Comprobando espacios Debian...", "Checking Debian spaces..."));
            return;
        }
        int installedCount = countInstalledSpacesCount(r);
        mInstallDesktopBtn.setEnabled(installedCount > 0);
        if (installedCount == 0) {
            mInstallDesktopBtn.setText(tr("Crea primero un espacio Debian", "Create a Debian space first"));
            return;
        }
        String deskId = mSettings.getDesktopEnv();
        String deskName = DesktopManager.DESKTOP_LXDE.equals(deskId) ? "LXDE" : "XFCE4";
        boolean canRoot = r.hasRoot && r.rootStatus.rootfsExists;
        boolean canProot = r.prootBinariesReady && r.prootStatus.rootfsExists;
        DesktopManager.DesktopStatus ds = r.desktopStatus;
        boolean allReadyHaveDesk = installedCount == 1
            && (!canRoot || (ds.isDesktopInstalled(true, deskId) && ds.rootVncServerInstalled))
            && (!canProot || (ds.isDesktopInstalled(false, deskId) && ds.prootVncServerInstalled));
        mInstallDesktopBtn.setText(allReadyHaveDesk
            ? trf("↻ Reinstalar / Reparar %s + VNC", "↻ Reinstall / Repair %s + VNC", deskName)
            : trf("⬇ Instalar %s + VNC en un espacio", "⬇ Install %s + VNC in a space", deskName));
    }

    private void updatePathButtonsForMode() {
        renderUnifiedSpaces(mLastReport);
    }

    private void renderUnifiedSpaces(SystemRequirements.Report r) {
        if (mDashSpacesContainer == null) return;
        mDashSpacesContainer.removeAllViews();
        if (mDrawerSpacesContainer != null) {
            mDrawerSpacesContainer.removeAllViews();
        }
        if (r == null || r.items.isEmpty()) {
            TextView loading = new TextView(this);
            loading.setText(tr("Cargando espacios Debian...", "Loading Debian spaces..."));
            loading.setTextColor(Color.parseColor("#8B949E"));
            loading.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            loading.setPadding(dp(8), dp(14), dp(8), dp(14));
            mDashSpacesContainer.addView(loading);
            return;
        }

        boolean guiMode = TerminalSettings.UI_MODE_GUI.equals(mSettings.getLaunchUiMode());
        boolean hasRoot = r.hasRoot;
        int cardsShown = 0;
        int drawerShown = 0;

        // 1. Root spaces (Principal + Contenedores IMG / DIR)
        if (hasRoot) {
            for (final RootContainerManager.ContainerSpec spec : mSettings.getAllRootContainers()) {
                RootContainerManager.ContainerRuntimeStatus st = mCachedRootSpaces.get(spec.id);
                boolean installed = (st != null && st.exists)
                    || (spec.isDefaultLegacy && r.rootStatus != null && r.rootStatus.rootfsExists);
                if (spec.isDefaultLegacy && !installed) {
                    continue;
                }
                String pretty = (st != null && !st.debianPrettyName.isEmpty())
                    ? st.debianPrettyName
                    : (spec.isDefaultLegacy && r.rootStatus != null ? r.rootStatus.debianPrettyName : "");
                String releaseShort = !pretty.isEmpty()
                    ? DebianUpgradeManager.shortDisplayName(pretty)
                    : ChrootInstaller.distroDisplayName(spec.release);
                String engineBadge;
                String badgeFill;
                String badgeStroke;
                String badgeTextCol;
                if (spec.isImageContainer()) {
                    engineBadge = "IMG " + RootContainerManager.formatSizeMb(spec.imageSizeMb) + " · " + releaseShort;
                    badgeFill = "#122138";
                    badgeStroke = "#1F6FEB";
                    badgeTextCol = "#79C0FF";
                } else if (spec.isDefaultLegacy) {
                    engineBadge = "Root · " + releaseShort;
                    badgeFill = "#2D1220";
                    badgeStroke = "#D70A53";
                    badgeTextCol = "#FF7B9C";
                } else {
                    engineBadge = (spec.useNamespaces ? "DIR+NS" : "DIR") + " · " + releaseShort;
                    badgeFill = "#221836";
                    badgeStroke = "#8957E5";
                    badgeTextCol = "#D2A8FF";
                }

                int mounts = (st != null)
                    ? st.activeMountsCount
                    : (spec.isDefaultLegacy && r.rootStatus != null ? r.rootStatus.activeMounts.size() : 0);
                int procCnt = (st != null && st.activeProcessCount > 0)
                    ? st.activeProcessCount
                    : (spec.isDefaultLegacy && r.rootStatus != null ? r.rootStatus.activeProcessCount : 0);
                int orphanCnt = (st != null && st.orphanProcessCount > 0)
                    ? st.orphanProcessCount
                    : (spec.isDefaultLegacy && r.rootStatus != null ? r.rootStatus.orphanProcessCount : 0);
                long memKb = (st != null && st.memoryRssKb > 0)
                    ? st.memoryRssKb
                    : (spec.isDefaultLegacy && r.rootStatus != null ? r.rootStatus.memoryRssKb : 0L);

                final String rootSpaceKey = SpaceBindMount.spaceKey(
                    true,
                    spec.isDefaultLegacy ? RootContainerManager.DEFAULT_LEGACY_ID : spec.id
                );
                boolean hasActiveSession = installed && !guiMode && mService != null
                    && mService.findRunningSessionForSpace(rootSpaceKey) != null;
                boolean isRunning = installed && ((st != null && st.rootfsMounted) || mounts > 0 || procCnt > 0 || hasActiveSession);

                String subtitle;
                boolean telemetryClickable = false;
                if (!installed) {
                    subtitle = tr("Pendiente · ", "Not installed · ") + (spec.isImageContainer() ? spec.imagePath : spec.rootfsPath);
                } else if (!isRunning) {
                    String sizeStr = (st != null && !st.sizeSummary.isEmpty())
                        ? st.sizeSummary
                        : (spec.isDefaultLegacy && r.rootStatus != null ? r.rootStatus.rootfsSizeSummary : "");
                    subtitle = sizeStr.isEmpty()
                        ? tr("Detenido", "Stopped")
                        : (tr("Detenido · ", "Stopped · ") + sizeStr);
                } else {
                    StringBuilder sb = new StringBuilder();
                    String memStr = ChrootManager.formatMemoryKb(memKb);
                    String sizeStr = (st != null && !st.sizeSummary.isEmpty())
                        ? st.sizeSummary
                        : (spec.isDefaultLegacy && r.rootStatus != null ? r.rootStatus.rootfsSizeSummary : "");
                    if (!memStr.isEmpty()) {
                        sb.append(memStr).append(" RAM");
                    }
                    if (procCnt > 0) {
                        if (sb.length() > 0) sb.append(" · ");
                        sb.append(procCnt).append(" procs");
                        telemetryClickable = true;
                    }
                    if (orphanCnt > 0) {
                        if (sb.length() > 0) sb.append(" · ");
                        sb.append("⚠ ").append(orphanCnt).append(tr(" huérf.", " orph."));
                    }
                    if (mounts > 0) {
                        if (sb.length() > 0) sb.append(" · ");
                        sb.append(mounts).append(tr(" montajes", " mounts"));
                    }
                    if (!sizeStr.isEmpty() && memStr.isEmpty()) {
                        if (sb.length() > 0) sb.append(" · ");
                        sb.append(sizeStr);
                    }
                    if (sb.length() == 0) {
                        sb.append(tr("Montado · En ejecución", "Mounted · Running"));
                    } else if (procCnt == 0) {
                        sb.insert(0, tr("Montado · ", "Mounted · "));
                    }
                    if (telemetryClickable) {
                        sb.append(" ›");
                    }
                    subtitle = sb.toString();
                }

                String dotHex = !installed ? "#484F58" : (isRunning ? "#3FB950" : "#6E7681");

                final RootContainerManager.ContainerRuntimeStatus finalSt = st;
                final boolean finalInstalled = installed;
                final int finalProcCnt = procCnt;
                final boolean finalHasActiveSession = hasActiveSession;
                final String procSessionDir = spec.isDefaultLegacy
                    ? ("/data/local/debian".equals(spec.rootfsPath) ? "/dev/chroot_sessions" : "")
                    : ("/dev/chroot_sessions/dt_" + spec.id);
                Runnable onTelemetryClick = telemetryClickable
                    ? () -> SpaceExtrasDialogs.showProcessesDialog(
                        MainActivity.this, mBgExecutor, spec.name, spec.rootfsPath, procSessionDir,
                        () -> runRequirementsCheckAsync(false, true))
                    : null;

                Runnable openSpaceAction = () -> {
                    if (guiMode) {
                        launchGraphicalSpace(spec, null);
                    } else if (mService != null) {
                        TerminalSession running = mService.findRunningSessionForSpace(rootSpaceKey);
                        if (running != null) {
                            mSettings.setInstallMode(TerminalSettings.MODE_ROOT);
                            mSettings.setActiveRootContainerId(spec.id);
                            switchToSession(running);
                            showTerminalView();
                            refreshDrawerSessions();
                            updatePathButtonsForMode();
                        } else {
                            openNewRootContainerSession(spec);
                        }
                    } else {
                        openNewRootContainerSession(spec);
                    }
                };

                Runnable startSpaceAction = () -> {
                    Toast.makeText(this, trf("Iniciando '%s'...", "Starting '%s'...", spec.name), Toast.LENGTH_SHORT).show();
                    mBgExecutor.execute(() -> {
                        ChrootManager.ExecResult res = RootContainerManager.ensureContainerMounted(spec);
                        if (res.isOk()) {
                            String sKey = SpaceBindMount.spaceKey(true, spec.isDefaultLegacy ? RootContainerManager.DEFAULT_LEGACY_ID : spec.id);
                            SpaceServiceManager.triggerAutostartServicesAsync(
                                spec.rootfsPath, procSessionDir, mSettings.getSpaceAutostartServices(sKey));
                        }
                        runOnUiThread(() -> {
                            Toast.makeText(this,
                                res.isOk()
                                    ? trf("'%s' iniciado y montado.", "'%s' started and mounted.", spec.name)
                                    : "Error: " + (res.stderr.isEmpty() ? res.stdout : res.stderr),
                                Toast.LENGTH_SHORT).show();
                            runRequirementsCheckAsync(false, true);
                        });
                    });
                };

                Runnable doStopSpace = () -> {
                    Toast.makeText(this, trf("Deteniendo '%s'...", "Stopping '%s'...", spec.name), Toast.LENGTH_SHORT).show();
                    if (mService != null) {
                        List<TerminalSession> spaceSessions = mService.findRunningSessionsForSpace(rootSpaceKey);
                        for (TerminalSession running : spaceSessions) {
                            closeSession(running, false);
                        }
                        if (!spaceSessions.isEmpty()) {
                            updateDashboardResumeBar();
                        }
                    }
                    mBgExecutor.execute(() -> {
                        ChrootManager.ExecResult res = spec.isDefaultLegacy
                            ? ChrootManager.unmountChroot(spec.rootfsPath, spec.entryScriptPath)
                            : RootContainerManager.unmountContainer(spec);
                        runOnUiThread(() -> {
                            Toast.makeText(this,
                                res.isOk()
                                    ? trf("'%s' detenido y desmontado.", "'%s' stopped and unmounted.", spec.name)
                                    : "Error: " + (res.stderr.isEmpty() ? res.stdout : res.stderr),
                                Toast.LENGTH_SHORT).show();
                            runRequirementsCheckAsync(false, true);
                        });
                    });
                };

                Runnable stopSpaceAction = () -> {
                    if (finalProcCnt > 0 || finalHasActiveSession) {
                        new AlertDialog.Builder(this)
                            .setTitle(trf("¿Detener '%s'?", "Stop '%s'?", spec.name))
                            .setMessage(finalProcCnt > 0
                                ? trf("Hay %d proceso(s) activos en este espacio. Se detendrán y se desmontará el espacio de forma segura.",
                                      "There are %d active process(es) in this space. They will be stopped and the space safely unmounted.", finalProcCnt)
                                : tr("Se cerrará la sesión activa y se desmontará este espacio.",
                                     "The active session will be closed and this space will be unmounted."))
                            .setPositiveButton(tr("Detener", "Stop"), (d, w) -> doStopSpace.run())
                            .setNegativeButton(tr("Cancelar", "Cancel"), null)
                            .show();
                    } else {
                        doStopSpace.run();
                    }
                };

                String termLabel = guiMode
                    ? tr("Escritorio", "Desktop")
                    : (hasActiveSession ? tr("Terminal ●", "Terminal ●") : "Terminal");
                String termColor = hasActiveSession ? "#1F6FEB" : (guiMode ? "#238636" : "#D70A53");

                mDashSpacesContainer.addView(buildUnifiedSpaceCard(
                    spec.name,
                    dotHex,
                    engineBadge,
                    badgeFill,
                    badgeStroke,
                    badgeTextCol,
                    subtitle,
                    onTelemetryClick,
                    installed,
                    isRunning,
                    true,
                    () -> startContainerInstallWithProgress(spec, null, () -> runRequirementsCheckAsync(false, true)),
                    startSpaceAction,
                    stopSpaceAction,
                    termLabel,
                    termColor,
                    openSpaceAction,
                    () -> {
                        if (spec.isDefaultLegacy) {
                            mSettings.setActiveRootContainerId(spec.id);
                            showRootManageDialog();
                        } else {
                            RootContainerManager.ContainerRuntimeStatus stSafe = finalSt != null
                                ? finalSt : new RootContainerManager.ContainerRuntimeStatus(spec.id);
                            showContainerActionsDialog(
                                spec,
                                stSafe,
                                spec.id.equals(mSettings.getActiveRootContainerId()),
                                null,
                                () -> runRequirementsCheckAsync(false, true)
                            );
                        }
                    }
                ));
                cardsShown++;

                if (installed && mDrawerSpacesContainer != null) {
                    String shortTag = spec.isImageContainer() ? "IMG" : (spec.isDefaultLegacy ? "Root" : "DIR");
                    mDrawerSpacesContainer.addView(buildDrawerSpaceRow(
                        dotHex, spec.name, shortTag, badgeFill, badgeStroke, badgeTextCol,
                        () -> {
                            mDrawerLayout.closeDrawer();
                            openNewRootContainerSession(spec);
                        }
                    ));
                    drawerShown++;
                }
            }
        }

        // 2. PRoot spaces (Sin Root — legado + múltiples espacios)
        for (final ProotSpaceManager.ProotSpaceSpec pspec : mSettings.getAllProotSpaces()) {
            ProotManager.ProotStatus pst = mCachedProotSpaces.get(pspec.id);
            boolean installed = (pst != null && pst.rootfsExists)
                || (pspec.isDefaultLegacy && r.prootStatus != null && r.prootStatus.rootfsExists);
            if (pspec.isDefaultLegacy && !installed) {
                continue;
            }
            String pretty = (pst != null && !pst.debianPrettyName.isEmpty())
                ? pst.debianPrettyName
                : (pspec.isDefaultLegacy && r.prootStatus != null ? r.prootStatus.debianPrettyName : "");
            String releaseShort = !pretty.isEmpty()
                ? DebianUpgradeManager.shortDisplayName(pretty)
                : pspec.getReleaseDisplay();
            String engineBadge = "PRoot · " + releaseShort;

            final String prootSpaceKey = SpaceBindMount.spaceKey(
                false,
                pspec.isDefaultLegacy ? ProotSpaceManager.DEFAULT_LEGACY_ID : pspec.id
            );
            boolean hasActiveSession = installed && !guiMode && mService != null
                && mService.findRunningSessionForSpace(prootSpaceKey) != null;
            String dotHex = !installed ? "#484F58" : (hasActiveSession ? "#3FB950" : "#6E7681");

            String subtitle;
            if (!installed) {
                subtitle = tr("Pendiente · Sin Root", "Not installed · Rootless");
            } else {
                String sizeStr = (pst != null && !pst.rootfsSizeSummary.isEmpty())
                    ? pst.rootfsSizeSummary
                    : (pspec.isDefaultLegacy && r.prootStatus != null ? r.prootStatus.rootfsSizeSummary : "");
                String statePrefix = hasActiveSession
                    ? tr("En ejecución · Sin Root", "Running · Rootless")
                    : tr("Detenido · Sin Root", "Stopped · Rootless");
                subtitle = sizeStr.isEmpty() ? statePrefix : (statePrefix + " · " + sizeStr);
            }

            final ProotManager.ProotStatus finalPst = pst;
            boolean enabled = r.prootBinariesReady;
            Runnable prootStartAction = () -> {
                if (mService == null) return;
                mSettings.setInstallMode(TerminalSettings.MODE_PROOT);
                mSettings.setActiveProotSpaceId(pspec.id);
                TerminalSession s = mService.createProotSpaceSession(pspec, this);
                if (mCurrentSession == null) {
                    mCurrentSession = s;
                }
                requestNotificationsPermissionIfNeeded(false);
                refreshDrawerSessions();
                updateDashboardResumeBar();
                updatePathButtonsForMode();
                updateWakeLockUi();
                renderUnifiedSpaces(mLastReport);
                Toast.makeText(this, trf("'%s' iniciado en segundo plano.", "'%s' started in background.", pspec.name), Toast.LENGTH_SHORT).show();
            };
            Runnable prootStopAction = () -> {
                if (mService != null) {
                    List<TerminalSession> runningList = mService.findRunningSessionsForSpace(prootSpaceKey);
                    for (TerminalSession running : runningList) {
                        closeSession(running, false);
                    }
                    if (!runningList.isEmpty()) {
                        updateDashboardResumeBar();
                        renderUnifiedSpaces(mLastReport);
                        Toast.makeText(this, trf("'%s' detenido.", "'%s' stopped.", pspec.name), Toast.LENGTH_SHORT).show();
                    }
                }
            };
            Runnable prootTermAction = () -> {
                if (guiMode) {
                    launchGraphicalSpace(null, pspec);
                } else if (mService != null) {
                    TerminalSession running = mService.findRunningSessionForSpace(prootSpaceKey);
                    if (running != null) {
                        mSettings.setInstallMode(TerminalSettings.MODE_PROOT);
                        mSettings.setActiveProotSpaceId(pspec.id);
                        switchToSession(running);
                        showTerminalView();
                        refreshDrawerSessions();
                        updatePathButtonsForMode();
                    } else {
                        openNewProotSpaceSession(pspec);
                    }
                } else {
                    openNewProotSpaceSession(pspec);
                }
            };
            String prootTermLabel = !enabled
                ? tr("Sin PRoot", "No PRoot")
                : (guiMode ? tr("Escritorio", "Desktop") : (hasActiveSession ? "Terminal ●" : "Terminal"));
            String prootTermColor = !enabled ? "#30363D" : (hasActiveSession ? "#1F6FEB" : "#238636");
            mDashSpacesContainer.addView(buildUnifiedSpaceCard(
                pspec.name,
                dotHex,
                engineBadge,
                "#11281B",
                "#238636",
                "#3FB950",
                subtitle,
                null,
                installed,
                hasActiveSession,
                enabled,
                () -> startProotSpaceInstallWithProgress(pspec, () -> runRequirementsCheckAsync(false, true)),
                prootStartAction,
                prootStopAction,
                prootTermLabel,
                prootTermColor,
                prootTermAction,
                () -> showProotSpaceActionsDialog(pspec, finalPst)
            ));
            cardsShown++;

            if (installed && enabled && mDrawerSpacesContainer != null) {
                mDrawerSpacesContainer.addView(buildDrawerSpaceRow(
                    dotHex, pspec.name, "PRoot", "#11281B", "#238636", "#3FB950",
                    () -> {
                        mDrawerLayout.closeDrawer();
                        openNewProotSpaceSession(pspec);
                    }
                ));
                drawerShown++;
            }
        }

        // 3. Clean minimalist onboarding when 0 spaces exist yet
        if (cardsShown == 0) {
            LinearLayout emptyCard = new LinearLayout(this);
            emptyCard.setOrientation(LinearLayout.VERTICAL);
            emptyCard.setBackground(makeRoundedBg("#161B22", "#30363D", 12));
            emptyCard.setPadding(dp(18), dp(20), dp(18), dp(18));
            LinearLayout.LayoutParams ecLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ecLp.setMargins(0, 0, 0, dp(10));

            TextView title = new TextView(this);
            title.setText(tr("🐧 Crea tu primer espacio Debian", "🐧 Create your first Debian space"));
            title.setTextColor(Color.parseColor("#E6EDF3"));
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            emptyCard.addView(title);

            TextView desc = new TextView(this);
            desc.setText(hasRoot
                ? tr("Puedes crear espacios aislados con Debian 13 (Trixie) o Debian 12 (Bookworm) usando Root (.img o carpeta) o Sin Root (PRoot).",
                     "You can create isolated Debian 13 (Trixie) or Debian 12 (Bookworm) spaces using Root (.img or directory) or Rootless (PRoot).")
                : tr("Crea un espacio aislado con Debian 13 (Trixie) o Debian 12 (Bookworm) en modo Sin Root (PRoot), sin modificar Android.",
                     "Create an isolated Debian 13 (Trixie) or Debian 12 (Bookworm) space in Rootless (PRoot) mode, without modifying Android."));
            desc.setTextColor(Color.parseColor("#8B949E"));
            desc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            desc.setPadding(0, dp(6), 0, dp(14));
            emptyCard.addView(desc);

            Button createFirstBtn = makeActionButton(tr("+ Crear espacio Debian", "+ Create Debian space"), "#D70A53", v -> showCreateUnifiedSpaceDialog());
            emptyCard.addView(createFirstBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            if (!hasRoot) {
                TextView retryRootLink = new TextView(this);
                retryRootLink.setText(tr("↻ ¿Tienes Magisk/KSU? Reintentar permisos Root", "↻ Have Magisk/KSU? Retry Root permissions"));
                retryRootLink.setTextColor(Color.parseColor("#58A6FF"));
                retryRootLink.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                retryRootLink.setGravity(Gravity.CENTER_HORIZONTAL);
                retryRootLink.setPadding(dp(6), dp(12), dp(6), dp(2));
                retryRootLink.setOnClickListener(v -> {
                    ChrootManager.clearSuCache();
                    runRequirementsCheckAsync(false, true);
                    Toast.makeText(this, tr("Comprobando permisos root (su)...", "Checking root permissions (su)..."), Toast.LENGTH_SHORT).show();
                });
                emptyCard.addView(retryRootLink);
            }
            mDashSpacesContainer.addView(emptyCard, ecLp);
        }

        if (mDrawerSpacesContainer != null && drawerShown == 0) {
            TextView none = new TextView(this);
            none.setText(tr("Sin espacios instalados", "No installed spaces"));
            none.setTextColor(Color.parseColor("#6E7681"));
            none.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            none.setPadding(dp(16), dp(6), dp(16), dp(6));
            mDrawerSpacesContainer.addView(none);
        }
    }

    private View buildUnifiedSpaceCard(
        String name,
        String statusDotHex,
        String badgeText,
        String badgeFillHex,
        String badgeStrokeHex,
        String badgeTextHex,
        String subtitle,
        Runnable onTelemetryClick,
        boolean installed,
        boolean isRunning,
        boolean engineReady,
        Runnable onInstall,
        Runnable onStart,
        Runnable onStop,
        String terminalLabel,
        String terminalColorHex,
        Runnable onTerminal,
        Runnable onMore
    ) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(makeRoundedBg("#161B22", "#30363D", 12));
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.setMargins(0, 0, 0, dp(10));
        card.setLayoutParams(cardLp);

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        topRow.addView(makeStatusDot(statusDotHex));

        TextView nameTv = new TextView(this);
        nameTv.setText(name);
        nameTv.setTextColor(Color.parseColor("#E6EDF3"));
        nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        nameTv.setTypeface(Typeface.DEFAULT_BOLD);
        nameTv.setSingleLine(true);
        nameTv.setEllipsize(TextUtils.TruncateAt.END);
        topRow.addView(nameTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView badgeTv = makeTonalBadge(badgeText, badgeFillHex, badgeStrokeHex, badgeTextHex);
        badgeTv.setSingleLine(true);
        badgeTv.setEllipsize(TextUtils.TruncateAt.END);
        badgeTv.setMaxWidth(dp(155));
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bLp.leftMargin = dp(6);
        topRow.addView(badgeTv, bLp);

        TextView moreIcon = new TextView(this);
        moreIcon.setText("⋯");
        moreIcon.setTextColor(Color.parseColor("#8B949E"));
        moreIcon.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        moreIcon.setGravity(Gravity.CENTER);
        moreIcon.setBackground(makeRoundedBg("#21262D", "#30363D", 8));
        moreIcon.setOnClickListener(v -> onMore.run());
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(dp(30), dp(26));
        mLp.leftMargin = dp(6);
        topRow.addView(moreIcon, mLp);
        card.addView(topRow);

        TextView subTv = new TextView(this);
        subTv.setText(subtitle);
        subTv.setTextColor(Color.parseColor(onTelemetryClick != null ? "#9EA7B3" : "#8B949E"));
        subTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        subTv.setMaxLines(2);
        subTv.setLineSpacing(dp(2), 1f);
        subTv.setEllipsize(TextUtils.TruncateAt.END);
        subTv.setPadding(dp(14), dp(5), 0, dp(10));
        if (onTelemetryClick != null) {
            subTv.setClickable(true);
            subTv.setOnClickListener(v -> onTelemetryClick.run());
        }
        card.addView(subTv);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.CENTER_VERTICAL);

        if (!installed) {
            Button installBtn = makeActionButton(
                engineReady ? tr("Instalar", "Install") : tr("Sin binario PRoot", "Missing PRoot binary"),
                engineReady ? "#D70A53" : "#30363D",
                v -> onInstall.run());
            installBtn.setMinHeight(0);
            installBtn.setMinimumHeight(dp(38));
            installBtn.setEnabled(engineReady);
            btnRow.addView(installBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        } else {
            // 3 main buttons: Iniciar | Detener | Terminal
            boolean canStart = engineReady && !isRunning;
            Button startBtn = new Button(this);
            startBtn.setText(tr("▶ Iniciar", "▶ Start"));
            startBtn.setAllCaps(false);
            startBtn.setSingleLine(true);
            startBtn.setEllipsize(TextUtils.TruncateAt.END);
            startBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            startBtn.setTypeface(Typeface.DEFAULT_BOLD);
            startBtn.setMinHeight(0);
            startBtn.setMinimumHeight(dp(38));
            startBtn.setPadding(dp(6), dp(6), dp(6), dp(6));
            startBtn.setEnabled(canStart);
            if (canStart) {
                startBtn.setTextColor(Color.WHITE);
                startBtn.setBackground(makeRoundedBg("#238636", "#2EA043", 8));
                startBtn.setAlpha(1f);
            } else {
                startBtn.setTextColor(Color.parseColor("#6E7681"));
                startBtn.setBackground(makeRoundedBg("#161B22", "#21262D", 8));
                startBtn.setAlpha(0.55f);
            }
            startBtn.setOnClickListener(v -> onStart.run());
            LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            stLp.rightMargin = dp(6);
            btnRow.addView(startBtn, stLp);

            boolean canStop = engineReady && isRunning;
            Button stopBtn = new Button(this);
            stopBtn.setText(tr("⏹ Detener", "⏹ Stop"));
            stopBtn.setAllCaps(false);
            stopBtn.setSingleLine(true);
            stopBtn.setEllipsize(TextUtils.TruncateAt.END);
            stopBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            stopBtn.setTypeface(Typeface.DEFAULT_BOLD);
            stopBtn.setMinHeight(0);
            stopBtn.setMinimumHeight(dp(38));
            stopBtn.setPadding(dp(6), dp(6), dp(6), dp(6));
            stopBtn.setEnabled(canStop);
            if (canStop) {
                stopBtn.setTextColor(Color.parseColor("#FF7B72"));
                stopBtn.setBackground(makeRoundedBg("#2B1114", "#DA3633", 8));
                stopBtn.setAlpha(1f);
            } else {
                stopBtn.setTextColor(Color.parseColor("#6E7681"));
                stopBtn.setBackground(makeRoundedBg("#161B22", "#21262D", 8));
                stopBtn.setAlpha(0.55f);
            }
            stopBtn.setOnClickListener(v -> onStop.run());
            LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            spLp.rightMargin = dp(6);
            btnRow.addView(stopBtn, spLp);

            Button termBtn = makeActionButton(terminalLabel, terminalColorHex, v -> onTerminal.run());
            termBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            termBtn.setMinHeight(0);
            termBtn.setMinimumHeight(dp(38));
            termBtn.setPadding(dp(6), dp(6), dp(6), dp(6));
            termBtn.setEnabled(engineReady);
            btnRow.addView(termBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }

        card.addView(btnRow);
        return card;
    }

    private View buildDrawerSpaceRow(
        String statusDotHex,
        String name,
        String badge,
        String badgeFillHex,
        String badgeStrokeHex,
        String badgeTextHex,
        Runnable onClick
    ) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(8), dp(14), dp(8));
        row.setClickable(true);
        row.setFocusable(true);
        row.setOnClickListener(v -> onClick.run());

        row.addView(makeStatusDot(statusDotHex));

        TextView nameTv = new TextView(this);
        nameTv.setText(name);
        nameTv.setTextColor(Color.parseColor("#E6EDF3"));
        nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        nameTv.setSingleLine(true);
        nameTv.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(nameTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tagTv = makeTonalBadge(badge, badgeFillHex, badgeStrokeHex, badgeTextHex);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.leftMargin = dp(6);
        row.addView(tagTv, tLp);
        return row;
    }

    private void showSystemDiagnosticsDialog() {
        SystemRequirements.Report r = mLastReport;
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(12), dp(16), dp(10));

        TextView verdict = new TextView(this);
        verdict.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        verdict.setTypeface(Typeface.DEFAULT_BOLD);
        verdict.setPadding(dp(10), dp(8), dp(10), dp(8));
        verdict.setBackground(makeRoundedBg("#0D1117", "#30363D", 8));
        if (r == null || r.items.isEmpty()) {
            verdict.setText(tr("Verificando requerimientos del dispositivo...", "Checking device requirements..."));
            verdict.setTextColor(Color.parseColor("#E6EDF3"));
        } else if (!r.meetsMinimumRequirements()) {
            verdict.setText(tr("✕ Requerimientos mínimos base no cumplidos", "✕ Minimum base requirements not met"));
            verdict.setTextColor(Color.parseColor("#F85149"));
        } else if (r.hasRoot) {
            verdict.setText(tr("✓ Dispositivo listo — Root y Sin Root (PRoot) disponibles", "✓ Device ready — Root and Rootless (PRoot) available"));
            verdict.setTextColor(Color.parseColor("#3FB950"));
        } else if (r.prootBinariesReady) {
            verdict.setText(tr("✓ Dispositivo listo — Modo Sin Root (PRoot) disponible", "✓ Device ready — Rootless (PRoot) mode available"));
            verdict.setTextColor(Color.parseColor("#3FB950"));
        } else {
            verdict.setText(tr("⚠ Sin Root y sin binarios PRoot disponibles", "⚠ No Root and no PRoot binaries available"));
            verdict.setTextColor(Color.parseColor("#D29922"));
        }
        LinearLayout.LayoutParams vLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vLp.bottomMargin = dp(10);
        content.addView(verdict, vLp);

        if (r != null) {
            for (int i = 0; i < r.items.size(); i++) {
                content.addView(buildRequirementRowView(r.items.get(i)));
                if (i + 1 < r.items.size()) {
                    View sep = new View(this);
                    sep.setBackgroundColor(Color.parseColor("#21262D"));
                    content.addView(sep, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
                }
            }
        }

        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);

        final AlertDialog dlg = new AlertDialog.Builder(this)
            .setTitle(tr("🩺 Diagnóstico del sistema", "🩺 System diagnostics"))
            .setView(scroll)
            .setPositiveButton(tr("Cerrar", "Close"), null)
            .setNeutralButton(tr("↻ Re-verificar", "↻ Re-check"), (d, w) -> {
                ChrootManager.clearSuCache();
                runRequirementsCheckAsync(false, true);
            })
            .create();

        if (r != null) {
            boolean needAnyAction = !r.ignoringBatteryOptimizations
                || !r.notificationsEnabled
                || !r.sharedStorageGranted
                || !r.hasRoot
                || (r.phantomStatus != null && r.phantomStatus.affectedApi && !r.phantomStatus.knownMitigated);
            if (needAnyAction) {
                TextView actTitle = new TextView(this);
                actTitle.setText(tr("ACCIONES RECOMENDADAS", "RECOMMENDED ACTIONS"));
                actTitle.setTextColor(Color.parseColor("#8B949E"));
                actTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
                actTitle.setTypeface(Typeface.DEFAULT_BOLD);
                actTitle.setPadding(0, dp(12), 0, dp(6));
                content.addView(actTitle);

                if (!r.ignoringBatteryOptimizations) {
                    addChooserDialogButton(content, tr("🔋 Desactivar optimización de batería (Doze)", "🔋 Disable battery optimization (Doze)"), "#9E6A03", false, dlg,
                        this::requestIgnoreBatteryOptimizations);
                }
                if (!r.notificationsEnabled) {
                    addChooserDialogButton(content, tr("🔔 Activar notificaciones persistentes", "🔔 Enable persistent notifications"), "#1F6FEB", true, dlg,
                        () -> requestNotificationsPermissionIfNeeded(true));
                }
                if (!r.sharedStorageGranted) {
                    addChooserDialogButton(content, tr("📁 Permitir almacenamiento compartido (/sdcard)", "📁 Allow shared storage (/sdcard)"), "#1F6FEB", true, dlg,
                        this::runSetupStorageFlow);
                }
                if (r.phantomStatus != null && r.phantomStatus.affectedApi && !r.phantomStatus.knownMitigated) {
                    addChooserDialogButton(content, tr("🛡 Corregir Phantom Process Killer", "🛡 Fix Phantom Process Killer"), "#8957E5", true, dlg,
                        this::showPhantomKillerDialog);
                }
                if (!r.hasRoot) {
                    addChooserDialogButton(content, tr("↻ Reintentar permisos Root (su)", "↻ Retry Root permissions (su)"), "#21262D", true, dlg, () -> {
                        ChrootManager.clearSuCache();
                        runRequirementsCheckAsync(false, true);
                        Toast.makeText(this, tr("Comprobando permisos root (su)...", "Checking root permissions (su)..."), Toast.LENGTH_SHORT).show();
                    });
                }
            }
        }
        dlg.show();
    }

    private void showCreateUnifiedSpaceDialog() {
        final boolean hasRoot = mLastReport != null && mLastReport.hasRoot;
        final boolean hasProot = mLastReport != null && mLastReport.prootBinariesReady;
        if (!hasRoot && !hasProot) {
            Toast.makeText(this, tr("No hay motor Root ni PRoot disponible en este dispositivo.", "Neither Root nor PRoot engine is available on this device."), Toast.LENGTH_LONG).show();
            return;
        }

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setBackgroundColor(Color.parseColor("#0D1117"));
        content.setPadding(dp(14), dp(12), dp(14), dp(10));

        final AlertDialog[] createDlgRef = new AlertDialog[1];
        if (hasRoot) {
            Button importQuickBtn = new Button(this);
            importQuickBtn.setText(tr("📥 Importar .img o espacio existente (Droidspaces / backup)", "📥 Import existing .img or space (Droidspaces / backup)"));
            importQuickBtn.setAllCaps(false);
            importQuickBtn.setTextColor(Color.parseColor("#79C0FF"));
            importQuickBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            importQuickBtn.setTypeface(Typeface.DEFAULT_BOLD);
            importQuickBtn.setBackground(makeRoundedBg("#162032", "#388BFD", 10));
            importQuickBtn.setMinHeight(0);
            importQuickBtn.setMinimumHeight(dp(40));
            importQuickBtn.setPadding(dp(10), dp(8), dp(10), dp(8));
            importQuickBtn.setOnClickListener(v -> {
                if (createDlgRef[0] != null) createDlgRef[0].dismiss();
                SpaceExtrasDialogs.showImportSpaceDialog(
                    MainActivity.this, mBgExecutor, mSettings,
                    () -> runRequirementsCheckAsync(false, true));
            });
            LinearLayout.LayoutParams impLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            impLp.bottomMargin = dp(10);
            content.addView(importQuickBtn, impLp);
        }

        LinearLayout nameCard = makeDialogSectionCard(content, tr("NOMBRE DEL ESPACIO", "SPACE NAME"));
        final EditText nameEdit = new EditText(this);
        nameEdit.setSingleLine(true);
        nameEdit.setTextColor(Color.parseColor("#E6EDF3"));
        nameEdit.setHintTextColor(Color.parseColor("#6E7681"));
        nameEdit.setHint(tr("Ej: Debian 13 Trabajo, Ubuntu Dev, Alpine...", "e.g. Debian 13 Work, Ubuntu Dev, Alpine..."));
        nameCard.addView(nameEdit);

        final TextView previewTv = new TextView(this);
        previewTv.setTypeface(Typeface.MONOSPACE);
        previewTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        previewTv.setTextColor(Color.parseColor("#79C0FF"));
        previewTv.setPadding(0, dp(4), 0, 0);
        nameCard.addView(previewTv);

        LinearLayout distroCard = makeDialogSectionCard(content, tr("DISTRIBUCIÓN LINUX", "LINUX DISTRIBUTION"));
        final String[] distroIds = {
            ChrootInstaller.DISTRO_DEBIAN_13,
            ChrootInstaller.DISTRO_DEBIAN_12,
            ChrootInstaller.DISTRO_UBUNTU_24,
            ChrootInstaller.DISTRO_ALPINE_LATEST,
            ChrootInstaller.DISTRO_ARCH_CURRENT
        };
        final String[] distroLabels = {
            "Debian 13 (Trixie)",
            "Debian 12 (Bookworm)",
            "Ubuntu 24.04 LTS (Noble)",
            tr("Alpine Linux (ultra-ligero ~4 MB)", "Alpine Linux (ultra-light ~4 MB)"),
            "Arch Linux (Rolling)"
        };
        final String[] distroSlugs = { "debian-13", "debian-12", "ubuntu-24", "alpine", "arch" };
        final RadioGroup relGroup = new RadioGroup(this);
        relGroup.setOrientation(LinearLayout.VERTICAL);
        final RadioButton[] distroBtns = new RadioButton[distroIds.length];
        for (int i = 0; i < distroIds.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setText(distroLabels[i]);
            rb.setTextColor(Color.parseColor("#E6EDF3"));
            rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            distroBtns[i] = rb;
            relGroup.addView(rb);
        }
        distroBtns[0].setChecked(true);
        distroCard.addView(relGroup);

        LinearLayout engCard = makeDialogSectionCard(content, tr("MOTOR Y ALMACENAMIENTO", "ENGINE & STORAGE"));
        final RadioGroup engGroup = new RadioGroup(this);
        engGroup.setOrientation(LinearLayout.VERTICAL);

        final RadioButton rbRootImg = new RadioButton(this);
        rbRootImg.setId(View.generateViewId());
        rbRootImg.setTextColor(Color.parseColor(hasRoot ? "#E6EDF3" : "#6E7681"));
        rbRootImg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        rbRootImg.setText(hasRoot
            ? tr("Root · Disco .img (ext4 sparse)\nArchivo portable aislado, fácil de clonar o eliminar.",
                 "Root · Disk .img (sparse ext4)\nIsolated portable file, easy to clone or delete.")
            : tr("Root · Disco .img (requiere permisos Root)", "Root · Disk .img (requires Root permissions)"));
        rbRootImg.setEnabled(hasRoot);
        rbRootImg.setPadding(0, dp(4), 0, dp(6));

        final RadioButton rbRootDir = new RadioButton(this);
        rbRootDir.setId(View.generateViewId());
        rbRootDir.setTextColor(Color.parseColor(hasRoot ? "#E6EDF3" : "#6E7681"));
        rbRootDir.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        rbRootDir.setText(hasRoot
            ? tr("Root · Carpeta nativa (DIR + Namespaces)\nTamaño dinámico sin límite fijo y máximo rendimiento.",
                 "Root · Native directory (DIR + Namespaces)\nDynamic size with no fixed limit and maximum performance.")
            : tr("Root · Carpeta nativa (requiere permisos Root)", "Root · Native directory (requires Root permissions)"));
        rbRootDir.setEnabled(hasRoot);
        rbRootDir.setPadding(0, dp(4), 0, dp(6));

        final RadioButton rbProot = new RadioButton(this);
        rbProot.setId(View.generateViewId());
        rbProot.setTextColor(Color.parseColor(hasProot ? "#E6EDF3" : "#6E7681"));
        rbProot.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        rbProot.setText(hasProot
            ? tr("Sin Root · PRoot (espacio privado de la app)\nNo requiere root ni modifica el sistema Android.",
                 "Rootless · PRoot (private app storage)\nRequires no root and does not modify Android.")
            : tr("Sin Root · PRoot (binario no disponible)", "Rootless · PRoot (binary unavailable)"));
        rbProot.setEnabled(hasProot);
        rbProot.setPadding(0, dp(4), 0, dp(6));

        engGroup.addView(rbRootImg);
        engGroup.addView(rbRootDir);
        engGroup.addView(rbProot);
        if (hasRoot) {
            rbRootImg.setChecked(true);
        } else {
            rbProot.setChecked(true);
        }
        engCard.addView(engGroup);

        final LinearLayout sizeBox = new LinearLayout(this);
        sizeBox.setOrientation(LinearLayout.VERTICAL);
        sizeBox.setPadding(0, dp(6), 0, dp(4));

        TextView sizeLbl = new TextView(this);
        sizeLbl.setText(tr("Capacidad máxima .img (sparse):", "Max .img capacity (sparse):"));
        sizeLbl.setTextColor(Color.parseColor("#8B949E"));
        sizeLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        sizeLbl.setTypeface(Typeface.DEFAULT_BOLD);
        sizeBox.addView(sizeLbl);

        HorizontalScrollView sizeScroll = new HorizontalScrollView(this);
        sizeScroll.setHorizontalScrollBarEnabled(false);
        final RadioGroup sizeGroup = new RadioGroup(this);
        sizeGroup.setOrientation(LinearLayout.HORIZONTAL);
        final int[] presetMbs = RootContainerManager.IMAGE_SIZE_PRESETS_MB;
        final RadioButton[] sizeBtns = new RadioButton[presetMbs.length];
        for (int i = 0; i < presetMbs.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setText(RootContainerManager.formatSizeMb(presetMbs[i]));
            rb.setTextColor(Color.parseColor("#E6EDF3"));
            rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            rb.setPadding(0, 0, dp(8), 0);
            sizeBtns[i] = rb;
            sizeGroup.addView(rb);
            if (presetMbs[i] == RootContainerManager.DEFAULT_IMAGE_SIZE_MB) {
                rb.setChecked(true);
            }
        }
        sizeScroll.addView(sizeGroup);
        sizeBox.addView(sizeScroll);
        engCard.addView(sizeBox);

        final Switch nsSwitch = new Switch(this);
        nsSwitch.setText(tr("Aislamiento con Namespaces Linux (PID / UTS / IPC / Mount)", "Linux Namespaces isolation (PID / UTS / IPC / Mount)"));
        nsSwitch.setTextColor(Color.parseColor("#C9D1D9"));
        nsSwitch.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        nsSwitch.setChecked(true);
        nsSwitch.setPadding(0, dp(6), 0, dp(2));
        engCard.addView(nsSwitch);

        final List<RootContainerManager.ContainerSpec> existingRoot = mSettings.getAllRootContainers();
        final List<ProotSpaceManager.ProotSpaceSpec> existingProot = mSettings.getAllProotSpaces();
        final Runnable updatePreview = () -> {
            int selIdx = 0;
            for (int i = 0; i < distroBtns.length; i++) {
                if (distroBtns[i].isChecked()) {
                    selIdx = i;
                    break;
                }
            }
            String raw = nameEdit.getText().toString().trim();
            String fallback = distroSlugs[selIdx];
            boolean isImg = rbRootImg.isChecked();
            boolean isProot = rbProot.isChecked();
            sizeBox.setVisibility(isImg ? View.VISIBLE : View.GONE);
            nsSwitch.setVisibility(isProot ? View.GONE : View.VISIBLE);
            if (isProot) {
                String id = ProotSpaceManager.ensureUniqueSpaceId(raw.isEmpty() ? fallback : raw, existingProot);
                previewTv.setText("ID: " + id + "  →  proot-spaces/" + id);
            } else {
                String id = RootContainerManager.ensureUniqueId(raw.isEmpty() ? fallback : raw, existingRoot);
                String target = isImg
                    ? (RootContainerManager.BASE_CONTAINERS_DIR + "/" + id + ".img")
                    : (RootContainerManager.BASE_CONTAINERS_DIR + "/" + id + "/rootfs");
                previewTv.setText("ID: " + id + "  →  " + target);
            }
        };
        nameEdit.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { updatePreview.run(); }
        });
        engGroup.setOnCheckedChangeListener((g, id) -> updatePreview.run());
        relGroup.setOnCheckedChangeListener((g, id) -> updatePreview.run());
        updatePreview.run();

        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);

        AlertDialog createDlg = new AlertDialog.Builder(this)
            .setTitle(tr("+ Nuevo espacio Linux", "+ New Linux space"))
            .setView(scroll)
            .setPositiveButton(tr("Crear e instalar", "Create & install"), (d, w) -> {
                int selIdx = 0;
                for (int i = 0; i < distroBtns.length; i++) {
                    if (distroBtns[i].isChecked()) {
                        selIdx = i;
                        break;
                    }
                }
                String release = distroIds[selIdx];
                String displayName = nameEdit.getText().toString().trim();
                if (displayName.isEmpty()) {
                    displayName = ChrootInstaller.distroDisplayName(release);
                }
                if (rbProot.isChecked()) {
                    String uniqueId = ProotSpaceManager.ensureUniqueSpaceId(displayName, mSettings.getAllProotSpaces());
                    ProotSpaceManager.ProotSpaceSpec pspec = ProotSpaceManager.ProotSpaceSpec.createManaged(
                        uniqueId, displayName, release);
                    mSettings.upsertCustomProotSpace(pspec);
                    startProotSpaceInstallWithProgress(pspec, () -> runRequirementsCheckAsync(false, true));
                } else {
                    String uniqueId = RootContainerManager.ensureUniqueId(displayName, mSettings.getAllRootContainers());
                    String type = rbRootImg.isChecked() ? RootContainerManager.TYPE_IMG : RootContainerManager.TYPE_DIR;
                    int sizeMb = RootContainerManager.DEFAULT_IMAGE_SIZE_MB;
                    for (int i = 0; i < sizeBtns.length; i++) {
                        if (sizeBtns[i].isChecked()) {
                            sizeMb = presetMbs[i];
                            break;
                        }
                    }
                    RootContainerManager.ContainerSpec spec = RootContainerManager.ContainerSpec.createManaged(
                        uniqueId, displayName, type, release, sizeMb, nsSwitch.isChecked());
                    mSettings.upsertCustomRootContainer(spec);
                    startContainerInstallWithProgress(spec, null, () -> runRequirementsCheckAsync(false, true));
                }
            })
            .setNegativeButton(tr("Cancelar", "Cancel"), null)
            .create();
        createDlgRef[0] = createDlg;
        createDlg.show();
    }

    private void showProotSpaceActionsDialog(
        final ProotSpaceManager.ProotSpaceSpec spec,
        final ProotManager.ProotStatus st
    ) {
        final boolean installed = (st != null && st.rootfsExists)
            || (spec.isDefaultLegacy && mLastReport != null && mLastReport.prootStatus != null && mLastReport.prootStatus.rootfsExists);
        final List<String> labels = new ArrayList<>();
        final List<Runnable> actions = new ArrayList<>();

        if (installed && mLastReport.prootBinariesReady) {
            labels.add(tr("▶ Abrir terminal", "▶ Open terminal"));
            actions.add(() -> openNewProotSpaceSession(spec));

            labels.add(tr("🖥 Iniciar Escritorio", "🖥 Start Desktop"));
            actions.add(() -> launchGraphicalSpace(null, spec));

            labels.add(tr("⬆ Actualizar Debian (paquetes / versión)", "⬆ Upgrade Debian (packages / release)"));
            actions.add(() -> showDebianUpgradeDialog(spec));

            labels.add(tr("📂 Montajes personalizados (Bind)", "📂 Custom bind mounts"));
            actions.add(() -> SpaceExtrasDialogs.showBindMountsDialog(
                MainActivity.this, mBgExecutor, mSettings, false, spec.id, spec.name,
                spec.getRootfsDir(MainActivity.this).getAbsolutePath(),
                spec.getLauncherScript(MainActivity.this).getAbsolutePath(),
                null, spec, () -> runRequirementsCheckAsync(false, true)));

            labels.add(tr("💾 Respaldo y Restauración (.tar.gz)", "💾 Backup & Restore (.tar.gz)"));
            actions.add(this::showBackupRestoreDialog);

            labels.add(tr("↻ Regenerar lanzador PRoot", "↻ Regenerate PRoot launcher"));
            actions.add(() -> mBgExecutor.execute(() -> {
                try {
                    File rootfs = spec.getRootfsDir(MainActivity.this);
                    if (rootfs.isDirectory()) {
                        ProotManager.configureRootfs(rootfs, spec.isDefaultLegacy ? "debian12-proot" : spec.id);
                    }
                    ProotManager.installLauncherScript(
                        MainActivity.this, rootfs, spec.getLauncherScript(MainActivity.this),
                        mSettings.isProotDisableSeccomp(),
                        mSettings.getSpaceBindMounts(SpaceBindMount.spaceKey(false, spec.id)));
                    runOnUiThread(() -> Toast.makeText(
                        MainActivity.this, tr("Lanzador PRoot regenerado", "PRoot launcher regenerated"), Toast.LENGTH_SHORT).show());
                } catch (IOException e) {
                    runOnUiThread(() -> Toast.makeText(
                        MainActivity.this, "Error: " + e.getMessage(), Toast.LENGTH_LONG).show());
                }
            }));
        }

        boolean seccompOff = mSettings.isProotDisableSeccomp();
        labels.add(seccompOff
            ? tr("⚙ Seccomp: Compatibilidad (PROOT_NO_SECCOMP=1) — Desactivar", "⚙ Seccomp: Compatibility (PROOT_NO_SECCOMP=1) — Disable")
            : tr("⚙ Seccomp: Normal — Activar modo compatibilidad", "⚙ Seccomp: Normal — Enable compatibility mode"));
        actions.add(() -> {
            final boolean nextVal = !mSettings.isProotDisableSeccomp();
            mSettings.setProotDisableSeccomp(nextVal);
            mBgExecutor.execute(() -> {
                try {
                    File rootfs = spec.getRootfsDir(MainActivity.this);
                    if (rootfs.isDirectory()) {
                        ProotManager.installLauncherScript(
                            MainActivity.this, rootfs, spec.getLauncherScript(MainActivity.this), nextVal);
                    }
                } catch (IOException ignored) {
                }
                runOnUiThread(() -> Toast.makeText(MainActivity.this,
                    nextVal ? tr("Modo compatibilidad seccomp activado", "Seccomp compatibility mode enabled")
                            : tr("Seccomp restaurado a modo normal", "Seccomp restored to normal mode"),
                    Toast.LENGTH_SHORT).show());
            });
        });

        labels.add(installed ? tr("⬇ Reinstalar Debian desde cero", "⬇ Reinstall Debian from scratch") : tr("⬇ Instalar Debian ahora", "⬇ Install Debian now"));
        actions.add(() -> {
            if (installed) {
                new AlertDialog.Builder(this)
                    .setTitle(trf("Reinstalar '%s'", "Reinstall '%s'", spec.name))
                    .setMessage(trf("Se sobrescribirá el contenido actual de '%s' (Sin Root).\n\n¿Continuar?",
                        "Current contents of '%s' (Rootless) will be overwritten.\n\nContinue?", spec.name))
                    .setPositiveButton(tr("Sí, reinstalar", "Yes, reinstall"), (d, w) ->
                        startProotSpaceInstallWithProgress(spec, () -> runRequirementsCheckAsync(false, true)))
                    .setNegativeButton(tr("Cancelar", "Cancel"), null)
                    .show();
            } else {
                startProotSpaceInstallWithProgress(spec, () -> runRequirementsCheckAsync(false, true));
            }
        });

        labels.add(tr("🗑 Eliminar espacio PRoot", "🗑 Delete PRoot space"));
        actions.add(() -> new AlertDialog.Builder(this)
            .setTitle(trf("Eliminar '%s'", "Delete '%s'", spec.name))
            .setMessage(tr("Se borrarán los archivos de este espacio PRoot. No afecta ningún otro espacio ni chroot Root.",
                "All files in this PRoot space will be deleted. Other spaces and Root chroots are unaffected."))
            .setPositiveButton(tr("Eliminar", "Delete"), (d, w) -> mBgExecutor.execute(() -> {
                ProotManager.uninstallSpace(MainActivity.this, spec);
                if (!spec.isDefaultLegacy) {
                    mSettings.removeCustomProotSpace(spec.id);
                }
                runOnUiThread(() -> {
                    Toast.makeText(MainActivity.this, trf("Espacio '%s' eliminado.", "Space '%s' deleted.", spec.name), Toast.LENGTH_SHORT).show();
                    runRequirementsCheckAsync(false, true);
                });
            }))
            .setNegativeButton(tr("Cancelar", "Cancel"), null)
            .show());

        new AlertDialog.Builder(this)
            .setTitle(spec.name + " [PRoot • " + spec.getReleaseDisplay() + "]")
            .setItems(labels.toArray(new String[0]), (d, idx) -> actions.get(idx).run())
            .setNegativeButton(tr("Cancelar", "Cancel"), null)
            .show();
    }

    private void startProotSpaceInstallWithProgress(
        final ProotSpaceManager.ProotSpaceSpec spec,
        final Runnable onCompleted
    ) {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(18), dp(14), dp(18), dp(10));

        final TextView stageTv = new TextView(this);
        stageTv.setText(trf("Preparando espacio PRoot '%s' (%s)...", "Preparing PRoot space '%s' (%s)...", spec.name, spec.getReleaseDisplay()));
        stageTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        stageTv.setTypeface(Typeface.DEFAULT_BOLD);
        layout.addView(stageTv);

        final ProgressBar progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setProgress(0);
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pbLp.setMargins(0, dp(10), 0, dp(10));
        layout.addView(progressBar, pbLp);

        final ScrollView logScroll = new ScrollView(this);
        final TextView logTv = new TextView(this);
        logTv.setTypeface(Typeface.MONOSPACE);
        logTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        logTv.setBackgroundColor(Color.parseColor("#0D1117"));
        logTv.setTextColor(Color.parseColor("#C9D1D9"));
        logTv.setPadding(dp(8), dp(8), dp(8), dp(8));
        logScroll.addView(logTv);
        layout.addView(logScroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(190)));

        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final AlertDialog dlg = new AlertDialog.Builder(this)
            .setTitle(trf("Instalando %s • %s", "Installing %s • %s", spec.name, spec.getReleaseDisplay()))
            .setView(layout)
            .setCancelable(false)
            .setNegativeButton(tr("Cancelar", "Cancel"), null)
            .create();

        dlg.setOnShowListener(d -> {
            final Button btn = dlg.getButton(AlertDialog.BUTTON_NEGATIVE);
            btn.setOnClickListener(v -> {
                cancelled.set(true);
                stageTv.setText(tr("Cancelando...", "Cancelling..."));
                btn.setEnabled(false);
            });
        });
        dlg.show();

        mBgExecutor.execute(() -> {
            ChrootInstaller.ProgressListener listener = new ChrootInstaller.ProgressListener() {
                @Override
                public void onProgress(int percent, String stage) {
                    runOnUiThread(() -> {
                        progressBar.setProgress(percent);
                        stageTv.setText(percent + "% — " + stage);
                    });
                }

                @Override
                public void onLog(String line) {
                    runOnUiThread(() -> {
                        logTv.append(line + "\n");
                        logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
                    });
                }
            };

            final ChrootInstaller.InstallResult res = ChrootInstaller.installProotSpace(
                MainActivity.this, spec, cancelled, listener);
            runOnUiThread(() -> {
                if (onCompleted != null) {
                    onCompleted.run();
                } else {
                    runRequirementsCheckAsync(false, true);
                }
                Button btn = dlg.getButton(AlertDialog.BUTTON_NEGATIVE);
                btn.setEnabled(true);
                if (res.success) {
                    stageTv.setText(trf("100%% — ¡Espacio '%s' listo!", "100%% — Space '%s' is ready!", spec.name));
                    btn.setText(tr("▶ Abrir ", "▶ Open ") + spec.name);
                    btn.setOnClickListener(v -> {
                        dlg.dismiss();
                        openNewProotSpaceSession(spec);
                    });
                } else {
                    stageTv.setText(tr("Error / Cancelado: ", "Error / Cancelled: ") + res.message);
                    btn.setText(tr("Cerrar", "Close"));
                    btn.setOnClickListener(v -> dlg.dismiss());
                }
            });
        });
    }

    private View buildRequirementRowView(SystemRequirements.CheckItem item) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.TOP);
        row.setPadding(0, dp(6), 0, dp(6));

        TextView icon = new TextView(this);
        String glyph;
        String colorHex;
        switch (item.status) {
            case PASS:
                glyph = "✓";
                colorHex = "#3FB950";
                break;
            case WARN:
                glyph = "⚠";
                colorHex = "#D29922";
                break;
            case FAIL:
                glyph = "✕";
                colorHex = "#F85149";
                break;
            default:
                glyph = "ℹ";
                colorHex = "#58A6FF";
                break;
        }
        icon.setText(glyph);
        icon.setTextColor(Color.parseColor(colorHex));
        icon.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        icon.setTypeface(Typeface.DEFAULT_BOLD);
        icon.setGravity(Gravity.CENTER_HORIZONTAL);
        icon.setMinWidth(dp(24));
        row.addView(icon);

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        textCol.setPadding(dp(6), 0, 0, 0);

        LinearLayout topLine = new LinearLayout(this);
        topLine.setOrientation(LinearLayout.HORIZONTAL);
        TextView titleTv = new TextView(this);
        titleTv.setText(item.title);
        titleTv.setTextColor(Color.parseColor("#E6EDF3"));
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        titleTv.setTypeface(Typeface.DEFAULT_BOLD);
        topLine.addView(titleTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView valTv = new TextView(this);
        valTv.setText(item.value);
        valTv.setTextColor(Color.parseColor(colorHex));
        valTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        valTv.setTypeface(Typeface.MONOSPACE);
        valTv.setGravity(Gravity.END);
        topLine.addView(valTv);
        textCol.addView(topLine);

        TextView detTv = new TextView(this);
        detTv.setText(item.detail);
        detTv.setTextColor(Color.parseColor("#8B949E"));
        detTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        textCol.addView(detTv);

        row.addView(textCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    private String formatRootCardSummary(SystemRequirements.Report r) {
        ChrootManager.ChrootStatus s = r.rootStatus;
        RootContainerManager.ContainerSpec active = mSettings.getActiveRootContainer();
        int totalContainers = mSettings.getAllRootContainers().size();
        StringBuilder sb = new StringBuilder();
        sb.append("Root:     ").append(s.hasRoot ? "OK (" + s.suPath + ")" : tr("No detectado — usa Sin Root o concede Magisk/KSU", "Not detected — use Rootless or grant Magisk/KSU")).append('\n');
        if (!active.isDefaultLegacy) {
            sb.append(tr("Activo:   ", "Active:   ")).append(active.name).append(" [").append(active.getStorageBadge()).append("]\n");
            sb.append(active.isImageContainer() ? tr("Imagen:   ", "Image:    ") : tr("Ruta:     ", "Path:     "))
                .append(active.isImageContainer() ? active.imagePath : active.rootfsPath).append('\n');
        } else {
            sb.append(tr("Ruta:     ", "Path:     ")).append(active.rootfsPath).append('\n');
            if (totalContainers > 1) {
                sb.append(trf("Espacios: %d contenedores (activo: Sistema principal)\n", "Spaces:   %d containers (active: Main system)\n", totalContainers));
            }
        }
        sb.append(tr("Estado:   ", "Status:   ")).append(s.rootfsExists ? s.debianPrettyName : tr("No instalado", "Not installed"));
        if (!s.rootfsSizeSummary.isEmpty()) {
            sb.append(" (").append(s.rootfsSizeSummary).append(")");
        }
        sb.append('\n');
        sb.append("Script:   ").append(s.entryScriptExists ? "OK (" + active.entryScriptPath + ")" : tr("Se creará al instalar", "Will be created on install")).append('\n');
        sb.append(tr("Montajes: ", "Mounts:   ")).append(s.activeMounts.isEmpty() ? tr("0 activos", "0 active") : s.activeMounts.size() + tr(" activos", " active"));
        if (s.hasRoot) {
            sb.append('\n').append(tr("Procesos: ", "Procs:    "));
            if (s.activeProcessCount <= 0) {
                sb.append(tr("0 activos", "0 active"));
            } else {
                sb.append(s.activeProcessCount).append(tr(" activos", " active"));
                if (s.orphanProcessCount > 0) {
                    sb.append(trf(" (⚠ %d huérfano(s))", " (⚠ %d orphan(s))", s.orphanProcessCount));
                }
                if (s.mountNamespaceCount > 1) {
                    sb.append(trf(" [%d namespaces]", " [%d namespaces]", s.mountNamespaceCount));
                }
            }
            if (s.memoryRssKb > 0) {
                sb.append('\n').append("RAM:      ").append(ChrootManager.formatMemoryKb(s.memoryRssKb));
            }
        }
        return sb.toString();
    }

    private String formatProotCardSummary(SystemRequirements.Report r) {
        ProotManager.ProotStatus p = r.prootStatus;
        StringBuilder sb = new StringBuilder();
        sb.append(tr("Motor:    ", "Engine:   ")).append(p.binariesAvailable
            ? ("OK (" + (p.prootVersion.isEmpty() ? "PRoot" : p.prootVersion) + ")")
            : tr("Falta binario libproot.so", "Missing libproot.so binary")).append('\n');
        sb.append(tr("Ruta:     ", "Path:     ")).append(p.rootfsPath.isEmpty() ? ProotManager.getRootfsDir(this).getAbsolutePath() : p.rootfsPath).append('\n');
        sb.append(tr("Estado:   ", "Status:   ")).append(p.rootfsExists ? p.debianPrettyName : tr("No instalado", "Not installed"));
        if (!p.rootfsSizeSummary.isEmpty()) {
            sb.append(" (").append(p.rootfsSizeSummary).append(")");
        }
        sb.append('\n');
        sb.append("Seccomp:  ").append(mSettings.isProotDisableSeccomp() ? tr("Compatibilidad (PROOT_NO_SECCOMP=1)", "Compatibility (PROOT_NO_SECCOMP=1)") : "Normal");
        return sb.toString();
    }

    private void updateChrootStatusBadges(SystemRequirements.Report r) {
        ChrootManager.ChrootStatus rootSt = r.rootStatus;
        ProotManager.ProotStatus prootSt = r.prootStatus;
        int installedCount = countInstalledSpacesCount(r);

        if (rootSt.rootfsExists && rootSt.hasRoot) {
            String shortName = rootSt.debianPrettyName.contains("13") || rootSt.debianPrettyName.contains("trixie")
                ? "13"
                : "12";
            mChrootPill.setText("⌂ " + shortName);
            mChrootPill.setTextColor(Color.parseColor("#3FB950"));
            mChrootPill.setBackground(makeRoundedBg("#11281B", "#238636", 6));
        } else if (prootSt.rootfsExists || installedCount > 0) {
            mChrootPill.setText("⌂ Debian");
            mChrootPill.setTextColor(Color.parseColor("#79C0FF"));
            mChrootPill.setBackground(makeRoundedBg("#122138", "#1F6FEB", 6));
        } else if (!r.hasRoot) {
            mChrootPill.setText(tr("⌂ Inicio", "⌂ Home"));
            mChrootPill.setTextColor(Color.parseColor("#E3B341"));
            mChrootPill.setBackground(makeRoundedBg("#1B170A", "#9E6A03", 6));
        } else {
            mChrootPill.setText(tr("⌂ Inicio", "⌂ Home"));
            mChrootPill.setTextColor(Color.parseColor("#FF7B9C"));
            mChrootPill.setBackground(makeRoundedBg("#2D1220", "#D70A53", 6));
        }

        if (mDrawerChrootSummary != null) {
            if (installedCount > 1) {
                mDrawerChrootSummary.setText(trf("%d espacios Debian • Rust", "%d Debian spaces • Rust", installedCount));
            } else if (rootSt.rootfsExists && rootSt.hasRoot) {
                mDrawerChrootSummary.setText(DebianUpgradeManager.shortDisplayName(rootSt.debianPrettyName) + " (Root) • Rust");
            } else if (prootSt.rootfsExists) {
                mDrawerChrootSummary.setText(DebianUpgradeManager.shortDisplayName(prootSt.debianPrettyName) + " (PRoot) • Rust");
            } else {
                mDrawerChrootSummary.setText(tr("Rust Hybrid • Sin espacios", "Rust Hybrid • No spaces"));
            }
        }
    }

    // -------------------------------------------------------------------------
    // Dashboard Card Actions & Management Dialogs
    // -------------------------------------------------------------------------

    private void promptInstallDesktopTarget() {
        final String desktopId = mSettings.getDesktopEnv();
        final String deskName = DesktopManager.DESKTOP_LXDE.equals(desktopId) ? "LXDE" : "XFCE4";
        final List<String> labels = new ArrayList<>();
        final List<Runnable> actions = new ArrayList<>();

        if (mLastReport.hasRoot) {
            for (final RootContainerManager.ContainerSpec spec : mSettings.getAllRootContainers()) {
                RootContainerManager.ContainerRuntimeStatus st = mCachedRootSpaces.get(spec.id);
                boolean installed = (st != null && st.exists)
                    || (spec.isDefaultLegacy && mLastReport.rootStatus.rootfsExists);
                if (!installed) continue;
                labels.add("🐧 " + spec.name + " (" + (spec.isImageContainer() ? "IMG" : "Root") + ")");
                actions.add(() -> {
                    mSettings.setActiveRootContainerId(spec.id);
                    startDesktopInstallInTerminal(true, desktopId);
                });
            }
        }
        if (mLastReport.prootBinariesReady) {
            for (final ProotSpaceManager.ProotSpaceSpec pspec : mSettings.getAllProotSpaces()) {
                ProotManager.ProotStatus pst = mCachedProotSpaces.get(pspec.id);
                boolean installed = (pst != null && pst.rootfsExists)
                    || (pspec.isDefaultLegacy && mLastReport.prootStatus.rootfsExists);
                if (!installed) continue;
                labels.add("📦 " + pspec.name + " (PRoot)");
                actions.add(() -> {
                    mSettings.setActiveProotSpaceId(pspec.id);
                    startDesktopInstallInTerminal(false, desktopId);
                });
            }
        }

        if (labels.isEmpty()) {
            Toast.makeText(this, tr("Crea primero un espacio Debian para instalar escritorio.", "Create a Debian space first to install a desktop."), Toast.LENGTH_LONG).show();
            return;
        }
        if (labels.size() == 1) {
            new AlertDialog.Builder(this)
                .setTitle(tr("Instalar Escritorio ", "Install Desktop ") + deskName)
                .setMessage(trf("Se instalarán %s y TigerVNC en %s usando apt-get (~350–600 MB).",
                    "%s and TigerVNC will be installed in %s using apt-get (~350–600 MB).", deskName, labels.get(0)))
                .setPositiveButton(tr("Instalar ahora", "Install now"), (d, w) -> actions.get(0).run())
                .setNegativeButton(tr("Cancelar", "Cancel"), null)
                .show();
        } else {
            new AlertDialog.Builder(this)
                .setTitle(trf("¿En qué espacio instalar %s?", "Which space should %s be installed in?", deskName))
                .setItems(labels.toArray(new String[0]), (d, idx) -> actions.get(idx).run())
                .setNegativeButton(tr("Cancelar", "Cancel"), null)
                .show();
        }
    }

    private void onRootPrimaryClicked() {
        if (mLastReport.rootStatus.rootfsExists && mLastReport.hasRoot) {
            if (TerminalSettings.UI_MODE_GUI.equals(mSettings.getLaunchUiMode())) {
                launchGraphicalDebian(true);
            } else {
                enterOrResumeRootDebianSession();
            }
            return;
        }
        if (!mLastReport.hasRoot) {
            ChrootManager.clearSuCache();
            runRequirementsCheckAsync(false, true);
            Toast.makeText(this, tr("Comprobando permisos root (su)...", "Checking root permissions (su)..."), Toast.LENGTH_SHORT).show();
            return;
        }
        if (!mLastReport.meetsMinimumRequirements()) {
            Toast.makeText(this, tr("El dispositivo no cumple los requisitos mínimos base.", "Device does not meet minimum base requirements."), Toast.LENGTH_LONG).show();
            return;
        }
        RootContainerManager.ContainerSpec activeRoot = mSettings.getActiveRootContainer();
        if (!activeRoot.isDefaultLegacy) {
            startContainerInstallWithProgress(activeRoot, null, null);
        } else {
            confirmStorageAndStartInstall(true, TerminalSettings.DEFAULT_DEBIAN_RELEASE,
                mSettings.getChrootPath(), mSettings.getEntryScriptPath());
        }
    }

    private void onProotPrimaryClicked() {
        if (mLastReport.prootStatus.rootfsExists) {
            if (TerminalSettings.UI_MODE_GUI.equals(mSettings.getLaunchUiMode())) {
                launchGraphicalDebian(false);
            } else {
                enterOrResumeProotDebianSession();
            }
            return;
        }
        if (!mLastReport.prootBinariesReady) {
            Toast.makeText(this, tr("Motor PRoot no disponible en esta arquitectura.", "PRoot engine is unavailable on this architecture."), Toast.LENGTH_LONG).show();
            return;
        }
        if (!mLastReport.meetsMinimumRequirements()) {
            Toast.makeText(this, tr("El dispositivo no cumple los requisitos mínimos base.", "Device does not meet minimum base requirements."), Toast.LENGTH_LONG).show();
            return;
        }
        confirmStorageAndStartInstall(false, TerminalSettings.DEFAULT_DEBIAN_RELEASE, null, null);
    }

    private void confirmStorageAndStartInstall(
        final boolean isRootMode,
        final String release,
        final String chrootPath,
        final String scriptPath
    ) {
        if (!mLastReport.hasEnoughStorageForInstall()) {
            new AlertDialog.Builder(this)
                .setTitle(tr("Espacio libre reducido", "Low free storage"))
                .setMessage(trf("Solo hay %d MB libres y se recomiendan al menos %d MB para descargar y extraer Debian 12.\n\n¿Deseas intentarlo igualmente?",
                    "Only %d MB free; at least %d MB is recommended to download and extract Debian 12.\n\nTry anyway?",
                    mLastReport.freeStorageMb, SystemRequirements.MIN_STORAGE_FOR_INSTALL_MB))
                .setPositiveButton(tr("Continuar", "Continue"), (d, w) -> startInstallWithProgress(isRootMode, release, chrootPath, scriptPath))
                .setNegativeButton(tr("Cancelar", "Cancel"), null)
                .show();
            return;
        }
        startInstallWithProgress(isRootMode, release, chrootPath, scriptPath);
    }

    private void showRootManageDialog() {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setBackgroundColor(Color.parseColor("#0D1117"));
        content.setPadding(dp(12), dp(12), dp(12), dp(10));

        final AlertDialog[] dlgHolder = new AlertDialog[1];

        // 1. Status summary card
        LinearLayout statusCard = makeDialogSectionCard(content, tr("ESTADO", "STATUS"));
        final TextView statusBox = new TextView(this);
        statusBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        statusBox.setTypeface(Typeface.MONOSPACE);
        statusBox.setTextColor(Color.parseColor("#C9D1D9"));
        statusBox.setText(formatRootCardSummary(mLastReport));
        statusCard.addView(statusBox);

        // 2. Direct 1-tap actions (no nested "More actions" dialog)
        LinearLayout actionsCard = makeDialogSectionCard(content, tr("ACCIONES", "ACTIONS"));

        if (mLastReport.rootStatus.rootfsExists && mLastReport.hasRoot) {
            LinearLayout topActRow = new LinearLayout(this);
            topActRow.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams topLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            topLp.bottomMargin = dp(8);

            Button procsBtn = makeActionButton(
                tr("Procesos y RAM", "Processes & RAM"), "#238636", v -> {
                    if (dlgHolder[0] != null) dlgHolder[0].dismiss();
                    SpaceExtrasDialogs.showProcessesDialog(
                        MainActivity.this, mBgExecutor, tr("Sistema principal", "Main system"),
                        mSettings.getChrootPath(), null, () -> runRequirementsCheckAsync(false, true));
                });
            procsBtn.setMinHeight(0);
            procsBtn.setMinimumHeight(dp(38));

            Button servicesBtn = makeActionButton(
                tr("Servicios", "Services"), "#1F6FEB", v -> {
                    if (dlgHolder[0] != null) dlgHolder[0].dismiss();
                    SpaceExtrasDialogs.showServicesDialog(
                        MainActivity.this, mBgExecutor, mSettings,
                        SpaceBindMount.spaceKey(true, RootContainerManager.DEFAULT_LEGACY_ID),
                        tr("Sistema principal", "Main system"),
                        mSettings.getChrootPath(), null, () -> runRequirementsCheckAsync(false, true));
                });
            servicesBtn.setMinHeight(0);
            servicesBtn.setMinimumHeight(dp(38));

            LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            tl.rightMargin = dp(4);
            LinearLayout.LayoutParams trp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            trp.leftMargin = dp(4);
            topActRow.addView(procsBtn, tl);
            topActRow.addView(servicesBtn, trp);
            actionsCard.addView(topActRow, topLp);

            LinearLayout rowExtras = new LinearLayout(this);
            rowExtras.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams reLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            reLp.bottomMargin = dp(6);

            Button bindBtn = makeOutlinedActionButton(
                tr("Montajes (Bind)", "Bind mounts"), "#D2A8FF", v -> {
                    if (dlgHolder[0] != null) dlgHolder[0].dismiss();
                    SpaceExtrasDialogs.showBindMountsDialog(
                        MainActivity.this, mBgExecutor, mSettings, true,
                        RootContainerManager.DEFAULT_LEGACY_ID,
                        tr("Sistema principal", "Main system"),
                        mSettings.getChrootPath(), mSettings.getEntryScriptPath(),
                        null, null, () -> runRequirementsCheckAsync(false, true));
                });
            Button upgradeRootBtn = makeOutlinedActionButton(
                tr("Actualizar Debian", "Upgrade Debian"), "#79C0FF", v -> {
                    if (dlgHolder[0] != null) dlgHolder[0].dismiss();
                    showDebianUpgradeDialog(true);
                });
            LinearLayout.LayoutParams el = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            el.rightMargin = dp(4);
            LinearLayout.LayoutParams er = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            er.leftMargin = dp(4);
            rowExtras.addView(bindBtn, el);
            rowExtras.addView(upgradeRootBtn, er);
            actionsCard.addView(rowExtras, reLp);
        }

        // Row 1: Clean orphans | Stop & unmount
        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r1Lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r1Lp.bottomMargin = dp(6);

        Button cleanOrphansBtn = makeOutlinedActionButton(
            tr("Limpiar huérfanos", "Clean orphans"), "#E6EDF3", v -> {
                final String fChroot = mSettings.getChrootPath();
                final String fScript = mSettings.getEntryScriptPath();
                mBgExecutor.execute(() -> {
                    ChrootManager.ExecResult res = ChrootManager.cleanupChrootOrphans(fChroot, fScript);
                    int reaped = ChrootManager.parseReapedCount(res.stdout);
                    ChrootManager.ChrootStatus fresh = ChrootManager.inspectStatus(fChroot, fScript);
                    runOnUiThread(() -> {
                        mLastReport.rootStatus = fresh;
                        renderDashboardReport(mLastReport);
                        statusBox.setText(formatRootCardSummary(mLastReport));
                        String msg = !res.isOk()
                            ? tr("Aviso: ", "Warning: ") + res.stderr
                            : (reaped > 0
                                ? trf("Limpiados %d proceso(s) huérfano(s).", "Cleaned %d orphan process(es).", reaped)
                                : tr("Sin procesos huérfanos que limpiar.", "No orphan processes to clean."));
                        Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show();
                    });
                });
            });
        Button unmountBtn = makeOutlinedActionButton(
            tr("Detener / Desmontar", "Stop / Unmount"), "#FF7B72", v -> {
                final String fChroot = mSettings.getChrootPath();
                final String fScript = mSettings.getEntryScriptPath();
                mBgExecutor.execute(() -> {
                    ChrootManager.ExecResult res = ChrootManager.unmountChroot(fChroot, fScript);
                    ChrootManager.ChrootStatus fresh = ChrootManager.inspectStatus(fChroot, fScript);
                    runOnUiThread(() -> {
                        mLastReport.rootStatus = fresh;
                        renderDashboardReport(mLastReport);
                        statusBox.setText(formatRootCardSummary(mLastReport));
                        Toast.makeText(MainActivity.this,
                            res.isOk() ? tr("Chroot detenido y desmontado", "Chroot stopped & unmounted") : tr("Aviso: ", "Warning: ") + res.stderr,
                            Toast.LENGTH_SHORT).show();
                    });
                });
            });
        LinearLayout.LayoutParams halfL1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        halfL1.rightMargin = dp(4);
        LinearLayout.LayoutParams halfR1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        halfR1.leftMargin = dp(4);
        row1.addView(cleanOrphansBtn, halfL1);
        row1.addView(unmountBtn, halfR1);
        actionsCard.addView(row1, r1Lp);

        // Row 2: Backup /root | Regenerate entry script
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r2Lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r2Lp.bottomMargin = dp(6);

        Button backupRootBtn = makeOutlinedActionButton(
            tr("Respaldar /root", "Backup /root"), "#E6EDF3", v -> {
                if (dlgHolder[0] != null) dlgHolder[0].dismiss();
                runRootHomeBackupTask(mSettings.getChrootPath());
            });
        Button regenScriptBtn = makeOutlinedActionButton(
            tr("Regenerar lanzador", "Regenerate script"), "#C9D1D9", v -> {
                final String fChroot = mSettings.getChrootPath();
                final String fScript = mSettings.getEntryScriptPath();
                final List<SpaceBindMount> fMounts = mSettings.getSpaceBindMounts(
                    SpaceBindMount.spaceKey(true, RootContainerManager.DEFAULT_LEGACY_ID));
                mBgExecutor.execute(() -> {
                    ChrootManager.ExecResult res = ChrootManager.installEntryScript(fChroot, fScript, true, fMounts);
                    ChrootManager.ChrootStatus fresh = ChrootManager.inspectStatus(fChroot, fScript);
                    runOnUiThread(() -> {
                        mLastReport.rootStatus = fresh;
                        renderDashboardReport(mLastReport);
                        statusBox.setText(formatRootCardSummary(mLastReport));
                        Toast.makeText(MainActivity.this,
                            res.isOk() ? tr("Script actualizado (backup creado si existía)", "Script updated (backup created if existed)") : "Error: " + res.stderr,
                            Toast.LENGTH_LONG).show();
                    });
                });
            });
        LinearLayout.LayoutParams halfL2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        halfL2.rightMargin = dp(4);
        LinearLayout.LayoutParams halfR2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        halfR2.leftMargin = dp(4);
        row2.addView(backupRootBtn, halfL2);
        row2.addView(regenScriptBtn, halfR2);
        actionsCard.addView(row2, r2Lp);

        // Row 3: Android root shell | Multi-container manager
        LinearLayout row3 = new LinearLayout(this);
        row3.setOrientation(LinearLayout.HORIZONTAL);
        Button shellSuBtn = makeOutlinedActionButton(
            tr("Shell Android (su)", "Android Shell (su)"), "#C9D1D9", v -> {
                if (dlgHolder[0] != null) dlgHolder[0].dismiss();
                openNewAndroidRootSession();
            });
        Button containersBtn = makeOutlinedActionButton(
            tr("Contenedores Root", "Root Containers"), "#79C0FF", v -> {
                if (dlgHolder[0] != null) dlgHolder[0].dismiss();
                showRootContainersDialog();
            });
        LinearLayout.LayoutParams halfL3 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        halfL3.rightMargin = dp(4);
        LinearLayout.LayoutParams halfR3 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        halfR3.leftMargin = dp(4);
        row3.addView(shellSuBtn, halfL3);
        row3.addView(containersBtn, halfR3);
        actionsCard.addView(row3, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 3. Collapsible Advanced Paths & Reinstall section (hidden by default)
        final LinearLayout advBody = new LinearLayout(this);
        advBody.setOrientation(LinearLayout.VERTICAL);
        advBody.setVisibility(View.GONE);
        advBody.setPadding(0, dp(8), 0, 0);

        final TextView advToggle = new TextView(this);
        advToggle.setText(tr("▸ Rutas y reinstalación (avanzado)", "▸ Paths & reinstall (advanced)"));
        advToggle.setTextColor(Color.parseColor("#8B949E"));
        advToggle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        advToggle.setTypeface(Typeface.DEFAULT_BOLD);
        advToggle.setPadding(dp(2), dp(6), dp(2), dp(4));
        advToggle.setOnClickListener(v -> {
            boolean show = advBody.getVisibility() != View.VISIBLE;
            advBody.setVisibility(show ? View.VISIBLE : View.GONE);
            advToggle.setText(show
                ? tr("▾ Rutas y reinstalación (avanzado)", "▾ Paths & reinstall (advanced)")
                : tr("▸ Rutas y reinstalación (avanzado)", "▸ Paths & reinstall (advanced)"));
        });

        LinearLayout advCard = makeDialogSectionCard(content, null);
        advCard.addView(advToggle);

        TextView verLabel = new TextView(this);
        verLabel.setText(tr("Versión Debian (nuevas instalaciones):", "Debian version (new installs):"));
        verLabel.setTextColor(Color.parseColor("#C9D1D9"));
        verLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        advBody.addView(verLabel);

        final RadioGroup releaseGroup = new RadioGroup(this);
        releaseGroup.setOrientation(LinearLayout.HORIZONTAL);
        final RadioButton rbBookworm = new RadioButton(this);
        rbBookworm.setText("Debian 12");
        rbBookworm.setTextColor(Color.parseColor("#E6EDF3"));
        rbBookworm.setId(View.generateViewId());
        final RadioButton rbTrixie = new RadioButton(this);
        rbTrixie.setText("Debian 13 (Trixie)");
        rbTrixie.setTextColor(Color.parseColor("#E6EDF3"));
        rbTrixie.setId(View.generateViewId());
        releaseGroup.addView(rbBookworm);
        releaseGroup.addView(rbTrixie);
        if ("trixie".equals(mSettings.getDebianRelease())) {
            rbTrixie.setChecked(true);
        } else {
            rbBookworm.setChecked(true);
        }
        advBody.addView(releaseGroup);

        TextView chrootLbl = new TextView(this);
        chrootLbl.setText(tr("Ruta del chroot:", "Chroot path:"));
        chrootLbl.setTextColor(Color.parseColor("#8B949E"));
        chrootLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        chrootLbl.setPadding(0, dp(8), 0, dp(2));
        advBody.addView(chrootLbl);

        final EditText chrootEdit = new EditText(this);
        chrootEdit.setSingleLine(true);
        chrootEdit.setTypeface(Typeface.MONOSPACE);
        chrootEdit.setTextColor(Color.parseColor("#E6EDF3"));
        chrootEdit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        chrootEdit.setText(mSettings.getChrootPath());
        advBody.addView(chrootEdit);

        TextView scriptLbl = new TextView(this);
        scriptLbl.setText(tr("Ruta del script de entrada:", "Entry script path:"));
        scriptLbl.setTextColor(Color.parseColor("#8B949E"));
        scriptLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        scriptLbl.setPadding(0, dp(6), 0, dp(2));
        advBody.addView(scriptLbl);

        final EditText scriptEdit = new EditText(this);
        scriptEdit.setSingleLine(true);
        scriptEdit.setTypeface(Typeface.MONOSPACE);
        scriptEdit.setTextColor(Color.parseColor("#E6EDF3"));
        scriptEdit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        scriptEdit.setText(mSettings.getEntryScriptPath());
        advBody.addView(scriptEdit);

        LinearLayout advBtns = new LinearLayout(this);
        advBtns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams abLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        abLp.topMargin = dp(8);

        Button savePathsBtn = makeOutlinedActionButton(tr("Guardar rutas", "Save paths"), "#79C0FF", v -> {
            mSettings.setChrootPath(chrootEdit.getText().toString());
            mSettings.setEntryScriptPath(scriptEdit.getText().toString());
            mBgExecutor.execute(() -> {
                final SystemRequirements.Report fresh =
                    SystemRequirements.runCheck(MainActivity.this, mSettings, true);
                runOnUiThread(() -> {
                    mLastReport = fresh;
                    renderDashboardReport(fresh);
                    updateChrootStatusBadges(fresh);
                    statusBox.setText(formatRootCardSummary(fresh));
                    Toast.makeText(MainActivity.this, tr("Rutas guardadas", "Paths saved"), Toast.LENGTH_SHORT).show();
                });
            });
        });

        final Button installBtn = makeActionButton(tr("Instalar / Reinstalar", "Install / Reinstall"), "#D70A53", null);
        installBtn.setMinHeight(0);
        installBtn.setMinimumHeight(dp(38));
        installBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        installBtn.setOnClickListener(v -> {
            final String release = rbTrixie.isChecked() ? "trixie" : "bookworm";
            String chrootPath = chrootEdit.getText().toString().trim();
            String scriptPath = scriptEdit.getText().toString().trim();
            if (chrootPath.isEmpty()) chrootPath = TerminalSettings.DEFAULT_CHROOT_PATH;
            if (scriptPath.isEmpty()) scriptPath = TerminalSettings.DEFAULT_ENTRY_SCRIPT_PATH;

            mSettings.setDebianRelease(release);
            mSettings.setChrootPath(chrootPath);
            mSettings.setEntryScriptPath(scriptPath);

            final String fChroot = mSettings.getChrootPath();
            final String fScript = mSettings.getEntryScriptPath();

            installBtn.setEnabled(false);
            mBgExecutor.execute(() -> {
                final ChrootManager.ChrootStatus targetStatus = ChrootManager.inspectStatus(fChroot, fScript);
                runOnUiThread(() -> {
                    installBtn.setEnabled(true);
                    if (!targetStatus.hasRoot) {
                        Toast.makeText(MainActivity.this,
                            tr("No se detectó acceso root (su). Concede permiso o usa Camino 2 (Sin Root).",
                               "No root access (su) detected. Grant permission or use Path 2 (Rootless)."),
                            Toast.LENGTH_LONG).show();
                        return;
                    }
                    if (targetStatus.rootfsExists) {
                        new AlertDialog.Builder(MainActivity.this)
                            .setTitle(tr("Chroot existente detectado", "Existing chroot detected"))
                            .setMessage(trf(
                                "Ya existe una instalación en %s (%s).\n\n¿Seguro que quieres descargar y extraer encima? Tus archivos en esa ruta podrían sobrescribirse.",
                                "An installation already exists at %s (%s).\n\nAre you sure you want to download and extract over it? Files at that path may be overwritten.",
                                fChroot, targetStatus.debianPrettyName))
                            .setPositiveButton(tr("Sí, reinstalar", "Yes, reinstall"), (d2, w2) -> {
                                if (dlgHolder[0] != null) dlgHolder[0].dismiss();
                                confirmStorageAndStartInstall(true, release, fChroot, fScript);
                            })
                            .setNegativeButton(tr("Cancelar", "Cancel"), null)
                            .show();
                    } else {
                        if (dlgHolder[0] != null) dlgHolder[0].dismiss();
                        confirmStorageAndStartInstall(true, release, fChroot, fScript);
                    }
                });
            });
        });

        LinearLayout.LayoutParams advL = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        advL.rightMargin = dp(4);
        LinearLayout.LayoutParams advR = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        advR.leftMargin = dp(4);
        advBtns.addView(savePathsBtn, advL);
        advBtns.addView(installBtn, advR);
        advBody.addView(advBtns, abLp);
        advCard.addView(advBody);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);

        final AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle(tr("Sistema principal (Root)", "Main system (Root)"))
            .setView(scroll)
            .setPositiveButton(tr("Cerrar", "Close"), null)
            .create();
        dlgHolder[0] = dialog;
        dialog.show();
    }

    // -------------------------------------------------------------------------
    // Root Multi-Container Manager UI (DIR + Namespaces & Sparse .img ext4)
    // -------------------------------------------------------------------------

    private void showRootContainersDialog() {
        LinearLayout rootLayout = new LinearLayout(this);
        rootLayout.setOrientation(LinearLayout.VERTICAL);
        rootLayout.setPadding(dp(14), dp(12), dp(14), dp(8));

        TextView introTv = new TextView(this);
        introTv.setText(tr(
            "Crea múltiples espacios Debian aislados con Namespaces Linux (PID/UTS/IPC/Mount) en directorio nativo o empaquetados en archivo .img ext4 sparse. Tu sistema principal nunca se modifica.",
            "Create multiple isolated Debian spaces with Linux Namespaces (PID/UTS/IPC/Mount) in a native directory or packed in a sparse ext4 .img file. Your main system is never modified."));
        introTv.setTextColor(Color.parseColor("#8B949E"));
        introTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        introTv.setPadding(0, 0, 0, dp(10));
        rootLayout.addView(introTv);

        if (!mLastReport.hasRoot) {
            TextView noRootBanner = new TextView(this);
            noRootBanner.setText(tr(
                "⚠ Acceso root no detectado todavía. Concede permisos en Magisk / KernelSU para crear, clonar o abrir contenedores.",
                "⚠ Root access not detected yet. Grant permissions in Magisk / KernelSU to create, clone, or open containers."));
            noRootBanner.setTextColor(Color.parseColor("#D29922"));
            noRootBanner.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            noRootBanner.setBackground(makeRoundedBg("#161B22", "#9E6A03", 6));
            noRootBanner.setPadding(dp(10), dp(8), dp(10), dp(8));
            LinearLayout.LayoutParams nbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            nbLp.bottomMargin = dp(10);
            rootLayout.addView(noRootBanner, nbLp);
        }

        LinearLayout toolbar = new LinearLayout(this);
        toolbar.setOrientation(LinearLayout.HORIZONTAL);
        toolbar.setPadding(0, 0, 0, dp(10));

        final LinearLayout listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);

        final AlertDialog[] dlgRef = new AlertDialog[1];
        final Runnable[] refreshHolder = new Runnable[1];

        Button newBtn = makeActionButton(tr("+ Nuevo contenedor", "+ New container"), "#238636", v -> {
            if (!mLastReport.hasRoot) {
                Toast.makeText(this, tr("Se requiere acceso root (Magisk / KernelSU) para crear contenedores.", "Root access (Magisk / KernelSU) is required to create containers."), Toast.LENGTH_LONG).show();
                return;
            }
            showCreateContainerDialog(dlgRef[0], () -> {
                if (refreshHolder[0] != null) refreshHolder[0].run();
            });
        });
        Button importBtn = makeActionButton(tr("📥 Importar", "📥 Import"), "#1F6FEB", v -> {
            if (!mLastReport.hasRoot) {
                Toast.makeText(this, tr("Se requiere acceso root (Magisk / KernelSU) para importar espacios.", "Root access (Magisk / KernelSU) is required to import spaces."), Toast.LENGTH_LONG).show();
                return;
            }
            SpaceExtrasDialogs.showImportSpaceDialog(
                MainActivity.this, mBgExecutor, mSettings, () -> {
                    if (refreshHolder[0] != null) refreshHolder[0].run();
                    runRequirementsCheckAsync(false, true);
                });
        });
        Button refreshBtn = makeActionButton(tr("↻", "↻"), "#21262D", v -> {
            if (refreshHolder[0] != null) refreshHolder[0].run();
        });
        toolbar.addView(newBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams impTbLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        impTbLp.leftMargin = dp(6);
        toolbar.addView(importBtn, impTbLp);
        LinearLayout.LayoutParams refLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        refLp.leftMargin = dp(6);
        toolbar.addView(refreshBtn, refLp);
        rootLayout.addView(toolbar);

        rootLayout.addView(listContainer);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(rootLayout);

        AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle(tr("📦 Contenedores Root", "📦 Root Containers"))
            .setView(scroll)
            .setNegativeButton(tr("Cerrar", "Close"), null)
            .create();
        dlgRef[0] = dialog;

        refreshHolder[0] = () -> {
            listContainer.removeAllViews();
            TextView loadingTv = new TextView(this);
            loadingTv.setText(tr("Inspeccionando contenedores...", "Inspecting containers..."));
            loadingTv.setTextColor(Color.parseColor("#8B949E"));
            loadingTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            loadingTv.setPadding(dp(4), dp(8), dp(4), dp(8));
            listContainer.addView(loadingTv);

            final List<RootContainerManager.ContainerSpec> allSpecs = mSettings.getAllRootContainers();
            final String activeId = mSettings.getActiveRootContainerId();

            mBgExecutor.execute(() -> {
                final Map<String, RootContainerManager.ContainerRuntimeStatus> statusMap = mLastReport.hasRoot
                    ? RootContainerManager.inspectAllContainers(allSpecs)
                    : Collections.emptyMap();
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    listContainer.removeAllViews();
                    for (RootContainerManager.ContainerSpec spec : allSpecs) {
                        RootContainerManager.ContainerRuntimeStatus st = statusMap.get(spec.id);
                        if (st == null) {
                            st = new RootContainerManager.ContainerRuntimeStatus(spec.id);
                            if (spec.isDefaultLegacy && mLastReport != null && mLastReport.rootStatus != null) {
                                st.exists = mLastReport.rootStatus.rootfsExists;
                                st.debianPrettyName = mLastReport.rootStatus.debianPrettyName;
                                st.sizeSummary = mLastReport.rootStatus.rootfsSizeSummary;
                                st.activeMountsCount = mLastReport.rootStatus.activeMounts.size();
                                st.rootfsMounted = !mLastReport.rootStatus.activeMounts.isEmpty();
                                st.entryScriptExists = mLastReport.rootStatus.entryScriptExists;
                            }
                        }
                        boolean isActive = spec.id.equals(activeId);
                        View card = buildContainerCardView(spec, st, isActive, dlgRef[0], refreshHolder[0]);
                        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                        cLp.bottomMargin = dp(10);
                        listContainer.addView(card, cLp);
                    }
                });
            });
        };

        dialog.show();
        refreshHolder[0].run();
    }

    private View buildContainerCardView(
        final RootContainerManager.ContainerSpec spec,
        final RootContainerManager.ContainerRuntimeStatus st,
        final boolean isActive,
        final AlertDialog parentDialog,
        final Runnable onRefresh
    ) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        card.setBackground(makeRoundedBg("#161B22", isActive ? "#1F6FEB" : "#30363D", 10));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView nameTv = new TextView(this);
        nameTv.setText((isActive ? "★ " : "") + spec.name);
        nameTv.setTextColor(Color.parseColor("#E6EDF3"));
        nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        nameTv.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(nameTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        String badgeColor = spec.isImageContainer()
            ? "#8957E5"
            : (spec.isDefaultLegacy ? "#30363D" : "#238636");
        TextView badgeTv = makeStatusBadge(spec.getStorageBadge(), badgeColor);
        header.addView(badgeTv);
        card.addView(header);

        TextView infoTv = new TextView(this);
        infoTv.setTypeface(Typeface.MONOSPACE);
        infoTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f);
        infoTv.setTextColor(Color.parseColor("#C9D1D9"));
        infoTv.setBackgroundColor(Color.parseColor("#0D1117"));
        infoTv.setPadding(dp(8), dp(6), dp(8), dp(6));

        String stateStr;
        if (!mLastReport.hasRoot) {
            stateStr = tr("Pendiente de permiso root", "Waiting for root permission");
        } else if (!st.exists) {
            stateStr = tr("✕ Sin instalar", "✕ Not installed");
        } else if (st.rootfsMounted || st.activeSessionsCount > 0) {
            stateStr = tr("● Montado", "● Mounted") + (st.activeSessionsCount > 0 ? " (" + st.activeSessionsCount + " ses.)" : "");
        } else {
            stateStr = tr("○ Listo (detenido)", "○ Ready (stopped)");
        }

        String sysStr = !st.debianPrettyName.isEmpty()
            ? st.debianPrettyName
            : (st.exists ? DebianUpgradeManager.codenameDisplayLabel(spec.release) : "—");
        String locStr = spec.isImageContainer() ? spec.imagePath : spec.rootfsPath;
        String sizePart = !st.sizeSummary.isEmpty()
            ? (" (" + st.sizeSummary + ")")
            : (spec.isImageContainer() ? (" (" + RootContainerManager.formatSizeMb(spec.imageSizeMb) + " sparse)") : "");

        StringBuilder sb = new StringBuilder();
        sb.append("ID:      ").append(spec.id).append("  •  ").append(stateStr).append('\n');
        sb.append(tr("Sistema: ", "System:  ")).append(sysStr).append('\n');
        sb.append(spec.isImageContainer() ? tr("Imagen:  ", "Image:   ") : tr("Ruta:    ", "Path:    ")).append(locStr).append(sizePart);
        if (!st.loopDevice.isEmpty()) {
            sb.append('\n').append("Loop:    ").append(st.loopDevice);
        }
        if (st.activeMountsCount > 0) {
            sb.append('\n').append(tr("Montajes: ", "Mounts:  ")).append(st.activeMountsCount).append(tr(" activos", " active"));
        }
        infoTv.setText(sb.toString());
        LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        infoLp.topMargin = dp(8);
        card.addView(infoTv, infoLp);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = dp(8);

        Button openBtn;
        if (st.exists || !mLastReport.hasRoot) {
            openBtn = makeActionButton(tr("▶ Abrir", "▶ Open"), "#D70A53", v -> {
                if (!mLastReport.hasRoot) {
                    Toast.makeText(this, tr("Concede permisos root (Magisk / KernelSU) primero.", "Grant root permissions (Magisk / KernelSU) first."), Toast.LENGTH_LONG).show();
                    return;
                }
                if (parentDialog != null && parentDialog.isShowing()) parentDialog.dismiss();
                openNewRootContainerSession(spec);
            });
        } else {
            openBtn = makeActionButton(tr("⬇ Instalar Debian", "⬇ Install Debian"), "#238636", v ->
                startContainerInstallWithProgress(spec, parentDialog, onRefresh));
        }

        Button actionsBtn = makeActionButton(tr("⚙ Acciones", "⚙ Actions"), "#21262D", v ->
            showContainerActionsDialog(spec, st, isActive, parentDialog, onRefresh));

        btnRow.addView(openBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actLp.leftMargin = dp(8);
        btnRow.addView(actionsBtn, actLp);
        card.addView(btnRow, rowLp);
        return card;
    }

    private void showContainerActionsDialog(
        final RootContainerManager.ContainerSpec spec,
        final RootContainerManager.ContainerRuntimeStatus st,
        final boolean isActive,
        final AlertDialog parentDialog,
        final Runnable onRefresh
    ) {
        final List<String> labels = new ArrayList<>();
        final List<Runnable> actions = new ArrayList<>();

        if (mLastReport.hasRoot && st.exists) {
            labels.add(trf("▶ Abrir terminal en '%s'", "▶ Open terminal in '%s'", spec.name));
            actions.add(() -> {
                if (parentDialog != null && parentDialog.isShowing()) parentDialog.dismiss();
                openNewRootContainerSession(spec);
            });
        }

        if (!isActive) {
            labels.add(tr("★ Usar como contenedor activo en Camino 1", "★ Set as active Path 1 container"));
            actions.add(() -> {
                mSettings.setActiveRootContainerId(spec.id);
                ChrootManager.invalidateStatusCache();
                runRequirementsCheckAsync(false, true);
                if (onRefresh != null) onRefresh.run();
                Toast.makeText(this, tr("Contenedor activo: ", "Active container: ") + spec.name, Toast.LENGTH_SHORT).show();
            });
        }

        if (mLastReport.hasRoot && st.exists) {
            final String sessDir = spec.isDefaultLegacy ? null : ("/dev/chroot_sessions/dt_" + spec.id);
            labels.add(tr("Procesos y RAM (en vivo)", "Processes & RAM (live)"));
            actions.add(() -> SpaceExtrasDialogs.showProcessesDialog(
                MainActivity.this, mBgExecutor, spec.name, spec.rootfsPath, sessDir,
                () -> {
                    runRequirementsCheckAsync(false, true);
                    if (onRefresh != null) onRefresh.run();
                }));

            labels.add(tr("Servicios y autoarranque", "Services & autostart"));
            actions.add(() -> SpaceExtrasDialogs.showServicesDialog(
                MainActivity.this, mBgExecutor, mSettings,
                SpaceBindMount.spaceKey(true, spec.id), spec.name, spec.rootfsPath, sessDir,
                () -> {
                    runRequirementsCheckAsync(false, true);
                    if (onRefresh != null) onRefresh.run();
                }));

            labels.add(tr("Montajes personalizados (Bind)", "Custom bind mounts"));
            actions.add(() -> SpaceExtrasDialogs.showBindMountsDialog(
                MainActivity.this, mBgExecutor, mSettings, true, spec.id, spec.name,
                spec.rootfsPath, spec.entryScriptPath, spec, null,
                () -> {
                    runRequirementsCheckAsync(false, true);
                    if (onRefresh != null) onRefresh.run();
                }));

            labels.add(tr("⬆ Actualizar Debian (paquetes / versión)", "⬆ Upgrade Debian (packages / release)"));
            actions.add(() -> {
                if (parentDialog != null && parentDialog.isShowing()) parentDialog.dismiss();
                showDebianUpgradeDialog(true, spec);
            });

            labels.add(tr("📋 Clonar contenedor (a DIR o .img)", "📋 Clone container (to DIR or .img)"));
            actions.add(() -> showCloneContainerDialog(spec, onRefresh));
        }

        if (mLastReport.hasRoot && spec.isImageContainer() && st.exists) {
            labels.add(trf("📐 Ampliar imagen .img (%s)", "📐 Expand .img image (%s)", RootContainerManager.formatSizeMb(spec.imageSizeMb)));
            actions.add(() -> showResizeContainerDialog(spec, onRefresh));
        }

        if (mLastReport.hasRoot && st.exists) {
            labels.add(tr("🧹 Limpiar procesos huérfanos", "🧹 Clean orphan processes"));
            actions.add(() -> runContainerOpWithProgress(
                trf("Limpiando huérfanos en '%s'...", "Cleaning orphans in '%s'...", spec.name),
                () -> RootContainerManager.cleanupContainerOrphans(spec),
                res -> {
                    int reaped = ChrootManager.parseReapedCount(res.stdout);
                    String msg = !res.isOk()
                        ? "Error: " + (res.stderr.isEmpty() ? res.stdout : res.stderr)
                        : (reaped > 0
                            ? trf("Limpiados %d proceso(s) huérfano(s).", "Cleaned %d orphan process(es).", reaped)
                            : tr("Sin procesos huérfanos que limpiar.", "No orphan processes to clean."));
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
                    runRequirementsCheckAsync(false, true);
                    if (onRefresh != null) onRefresh.run();
                }
            ));
        }

        if (mLastReport.hasRoot && (st.rootfsMounted || st.activeMountsCount > 0)) {
            labels.add(tr("⏹ Desmontar / Detener contenedor", "⏹ Unmount / Stop container"));
            actions.add(() -> runContainerOpWithProgress(
                trf("Desmontando '%s'...", "Unmounting '%s'...", spec.name),
                () -> RootContainerManager.unmountContainer(spec),
                res -> {
                    Toast.makeText(this,
                        res.isOk() ? tr("Contenedor desmontado.", "Container unmounted.") : "Error: " + (res.stderr.isEmpty() ? res.stdout : res.stderr),
                        Toast.LENGTH_LONG).show();
                    runRequirementsCheckAsync(false, true);
                    if (onRefresh != null) onRefresh.run();
                }
            ));
        }

        if (mLastReport.hasRoot && !spec.isDefaultLegacy && st.exists) {
            labels.add(tr("↻ Regenerar lanzador (enter.sh)", "↻ Regenerate launcher (enter.sh)"));
            actions.add(() -> runContainerOpWithProgress(
                tr("Actualizando script de arranque...", "Updating startup script..."),
                () -> RootContainerManager.installContainerEntryScript(
                    spec, mSettings.getSpaceBindMounts(SpaceBindMount.spaceKey(true, spec.id))),
                res -> {
                    Toast.makeText(this,
                        res.isOk() ? tr("Lanzador actualizado.", "Launcher updated.") : "Error: " + res.stderr,
                        Toast.LENGTH_LONG).show();
                    if (onRefresh != null) onRefresh.run();
                }
            ));
        }

        if (mLastReport.hasRoot && !spec.isDefaultLegacy) {
            labels.add(st.exists ? tr("⬇ Reinstalar Debian desde cero", "⬇ Reinstall Debian from scratch") : tr("⬇ Instalar Debian ahora", "⬇ Install Debian now"));
            actions.add(() -> {
                if (st.exists) {
                    new AlertDialog.Builder(this)
                        .setTitle(trf("Reinstalar '%s'", "Reinstall '%s'", spec.name))
                        .setMessage(trf("Esto sobrescribirá el contenido actual de '%s'.\n\n¿Continuar?",
                            "This will overwrite the current contents of '%s'.\n\nContinue?", spec.name))
                        .setPositiveButton(tr("Sí, reinstalar", "Yes, reinstall"), (d, w) -> startContainerInstallWithProgress(spec, parentDialog, onRefresh))
                        .setNegativeButton(tr("Cancelar", "Cancel"), null)
                        .show();
                } else {
                    startContainerInstallWithProgress(spec, parentDialog, onRefresh);
                }
            });

            labels.add(tr("🗑 Eliminar contenedor", "🗑 Delete container"));
            actions.add(() -> confirmDeleteContainer(spec, onRefresh));
        }

        if (labels.isEmpty()) {
            Toast.makeText(this, tr("No hay acciones disponibles sin acceso root.", "No actions available without root access."), Toast.LENGTH_SHORT).show();
            return;
        }

        new AlertDialog.Builder(this)
            .setTitle(spec.name + " [" + spec.getStorageBadge() + "]")
            .setItems(labels.toArray(new String[0]), (d, idx) -> actions.get(idx).run())
            .setNegativeButton(tr("Cancelar", "Cancel"), null)
            .show();
    }

    private void showCreateContainerDialog(final AlertDialog parentDialog, final Runnable onCreated) {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18), dp(14), dp(18), dp(10));

        TextView nameLbl = new TextView(this);
        nameLbl.setText(tr("Nombre del contenedor:", "Container name:"));
        nameLbl.setTypeface(Typeface.DEFAULT_BOLD);
        content.addView(nameLbl);

        final EditText nameEdit = new EditText(this);
        nameEdit.setSingleLine(true);
        nameEdit.setHint(tr("Ej: Debian 13 Lab, Pruebas Docker...", "e.g. Debian 13 Lab, Docker Tests..."));
        content.addView(nameEdit);

        final TextView previewTv = new TextView(this);
        previewTv.setTypeface(Typeface.MONOSPACE);
        previewTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        previewTv.setTextColor(Color.parseColor("#79C0FF"));
        previewTv.setPadding(0, dp(4), 0, dp(10));
        content.addView(previewTv);

        TextView relLbl = new TextView(this);
        relLbl.setText(tr("Versión Debian:", "Debian release:"));
        relLbl.setTypeface(Typeface.DEFAULT_BOLD);
        content.addView(relLbl);

        final RadioGroup relGroup = new RadioGroup(this);
        relGroup.setOrientation(LinearLayout.HORIZONTAL);
        final RadioButton rb12 = new RadioButton(this);
        rb12.setId(View.generateViewId());
        rb12.setText("Debian 12 (Bookworm)");
        final RadioButton rb13 = new RadioButton(this);
        rb13.setId(View.generateViewId());
        rb13.setText("Debian 13 (Trixie)");
        relGroup.addView(rb12);
        relGroup.addView(rb13);
        rb13.setChecked(true);
        content.addView(relGroup);

        TextView fmtLbl = new TextView(this);
        fmtLbl.setText(tr("Formato de almacenamiento:", "Storage format:"));
        fmtLbl.setTypeface(Typeface.DEFAULT_BOLD);
        fmtLbl.setPadding(0, dp(10), 0, dp(4));
        content.addView(fmtLbl);

        final RadioGroup fmtGroup = new RadioGroup(this);
        fmtGroup.setOrientation(LinearLayout.VERTICAL);
        final RadioButton rbImg = new RadioButton(this);
        rbImg.setId(View.generateViewId());
        rbImg.setText(tr("Imagen empaquetada .img (ext4 sparse)\n1 archivo portable, fácil de clonar/borrar; solo ocupa el espacio real usado.",
            "Packed .img image (sparse ext4)\n1 portable file, easy to clone/delete; only uses actual occupied space."));
        rbImg.setPadding(0, dp(4), 0, dp(6));
        final RadioButton rbDir = new RadioButton(this);
        rbDir.setId(View.generateViewId());
        rbDir.setText(tr("Directorio nativo aislado (Namespaces)\nTamaño dinámico sin límite fijo y máximo rendimiento.",
            "Isolated native directory (Namespaces)\nDynamic size with no fixed limit and maximum performance."));
        rbDir.setPadding(0, dp(4), 0, dp(6));
        fmtGroup.addView(rbImg);
        fmtGroup.addView(rbDir);
        rbImg.setChecked(true);
        content.addView(fmtGroup);

        final LinearLayout sizeBox = new LinearLayout(this);
        sizeBox.setOrientation(LinearLayout.VERTICAL);
        sizeBox.setPadding(0, dp(6), 0, dp(6));

        TextView sizeLbl = new TextView(this);
        sizeLbl.setText(tr("Capacidad máxima de la imagen .img (asignación sparse):", "Max .img capacity (sparse allocation):"));
        sizeLbl.setTypeface(Typeface.DEFAULT_BOLD);
        sizeBox.addView(sizeLbl);

        HorizontalScrollView sizeScroll = new HorizontalScrollView(this);
        sizeScroll.setHorizontalScrollBarEnabled(false);
        final RadioGroup sizeGroup = new RadioGroup(this);
        sizeGroup.setOrientation(LinearLayout.HORIZONTAL);
        final int[] presetMbs = RootContainerManager.IMAGE_SIZE_PRESETS_MB;
        final RadioButton[] sizeBtns = new RadioButton[presetMbs.length];
        for (int i = 0; i < presetMbs.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setText(RootContainerManager.formatSizeMb(presetMbs[i]));
            rb.setPadding(0, 0, dp(8), 0);
            sizeBtns[i] = rb;
            sizeGroup.addView(rb);
            if (presetMbs[i] == RootContainerManager.DEFAULT_IMAGE_SIZE_MB) {
                rb.setChecked(true);
            }
        }
        sizeScroll.addView(sizeGroup);
        sizeBox.addView(sizeScroll);
        content.addView(sizeBox);

        final Switch nsSwitch = new Switch(this);
        nsSwitch.setText(tr("Aislamiento con Namespaces Linux (PID / UTS / IPC / Mount)", "Linux Namespaces isolation (PID / UTS / IPC / Mount)"));
        nsSwitch.setChecked(true);
        nsSwitch.setPadding(0, dp(8), 0, dp(4));
        content.addView(nsSwitch);

        final Switch activeSwitch = new Switch(this);
        activeSwitch.setText(tr("Activar como contenedor principal en Camino 1", "Set as primary Path 1 container"));
        activeSwitch.setChecked(false);
        activeSwitch.setPadding(0, dp(4), 0, dp(4));
        content.addView(activeSwitch);

        final List<RootContainerManager.ContainerSpec> existing = mSettings.getAllRootContainers();
        final Runnable updatePreview = () -> {
            String raw = nameEdit.getText().toString().trim();
            String id = RootContainerManager.ensureUniqueId(raw.isEmpty() ? "debian-lab" : raw, existing);
            boolean isImg = rbImg.isChecked();
            sizeBox.setVisibility(isImg ? View.VISIBLE : View.GONE);
            String target = isImg
                ? (RootContainerManager.BASE_CONTAINERS_DIR + "/" + id + ".img")
                : (RootContainerManager.BASE_CONTAINERS_DIR + "/" + id + "/rootfs");
            previewTv.setText("ID: " + id + "  →  " + target);
        };
        nameEdit.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { updatePreview.run(); }
        });
        fmtGroup.setOnCheckedChangeListener((g, id) -> updatePreview.run());
        updatePreview.run();

        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);

        new AlertDialog.Builder(this)
            .setTitle(tr("+ Nuevo Contenedor Root", "+ New Root Container"))
            .setView(scroll)
            .setPositiveButton(tr("Crear e instalar", "Create & install"), (d, w) -> {
                String displayName = nameEdit.getText().toString().trim();
                if (displayName.isEmpty()) {
                    displayName = rb13.isChecked() ? "Debian 13 Lab" : "Debian 12 Lab";
                }
                String uniqueId = RootContainerManager.ensureUniqueId(displayName, mSettings.getAllRootContainers());
                String release = rb13.isChecked() ? "trixie" : "bookworm";
                String type = rbImg.isChecked() ? RootContainerManager.TYPE_IMG : RootContainerManager.TYPE_DIR;
                int sizeMb = RootContainerManager.DEFAULT_IMAGE_SIZE_MB;
                for (int i = 0; i < sizeBtns.length; i++) {
                    if (sizeBtns[i].isChecked()) {
                        sizeMb = presetMbs[i];
                        break;
                    }
                }
                RootContainerManager.ContainerSpec spec = RootContainerManager.ContainerSpec.createManaged(
                    uniqueId, displayName, type, release, sizeMb, nsSwitch.isChecked());
                mSettings.upsertCustomRootContainer(spec);
                if (activeSwitch.isChecked()) {
                    mSettings.setActiveRootContainerId(spec.id);
                }
                startContainerInstallWithProgress(spec, parentDialog, onCreated);
            })
            .setNegativeButton(tr("Cancelar", "Cancel"), null)
            .show();
    }

    private void startContainerInstallWithProgress(
        final RootContainerManager.ContainerSpec spec,
        final AlertDialog parentDialog,
        final Runnable onCompleted
    ) {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(18), dp(14), dp(18), dp(10));

        final TextView stageTv = new TextView(this);
        stageTv.setText(trf("Preparando contenedor '%s' (%s)...", "Preparing container '%s' (%s)...", spec.name, spec.getStorageBadge()));
        stageTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        stageTv.setTypeface(Typeface.DEFAULT_BOLD);
        layout.addView(stageTv);

        final ProgressBar progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setProgress(0);
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pbLp.setMargins(0, dp(10), 0, dp(10));
        layout.addView(progressBar, pbLp);

        final ScrollView logScroll = new ScrollView(this);
        final TextView logTv = new TextView(this);
        logTv.setTypeface(Typeface.MONOSPACE);
        logTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        logTv.setBackgroundColor(Color.parseColor("#0D1117"));
        logTv.setTextColor(Color.parseColor("#C9D1D9"));
        logTv.setPadding(dp(8), dp(8), dp(8), dp(8));
        logScroll.addView(logTv);
        layout.addView(logScroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(190)));

        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final AlertDialog dlg = new AlertDialog.Builder(this)
            .setTitle(trf("Instalando %s • %s", "Installing %s • %s", spec.name, ChrootInstaller.distroDisplayName(spec.release)))
            .setView(layout)
            .setCancelable(false)
            .setNegativeButton(tr("Cancelar", "Cancel"), null)
            .create();

        dlg.setOnShowListener(d -> {
            final Button btn = dlg.getButton(AlertDialog.BUTTON_NEGATIVE);
            btn.setOnClickListener(v -> {
                cancelled.set(true);
                stageTv.setText(tr("Cancelando...", "Cancelling..."));
                btn.setEnabled(false);
            });
        });
        dlg.show();

        mBgExecutor.execute(() -> {
            ChrootInstaller.ProgressListener listener = new ChrootInstaller.ProgressListener() {
                @Override
                public void onProgress(int percent, String stage) {
                    runOnUiThread(() -> {
                        progressBar.setProgress(percent);
                        stageTv.setText(percent + "% — " + stage);
                    });
                }

                @Override
                public void onLog(String line) {
                    runOnUiThread(() -> {
                        logTv.append(line + "\n");
                        logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
                    });
                }
            };

            final ChrootInstaller.InstallResult res = ChrootInstaller.installRootContainer(
                MainActivity.this, spec, cancelled, listener);
            runOnUiThread(() -> {
                if (onCompleted != null) {
                    onCompleted.run();
                } else {
                    runRequirementsCheckAsync(false, true);
                }

                Button btn = dlg.getButton(AlertDialog.BUTTON_NEGATIVE);
                btn.setEnabled(true);
                if (res.success) {
                    stageTv.setText(trf("100%% — ¡Contenedor '%s' listo!", "100%% — Container '%s' is ready!", spec.name));
                    btn.setText(tr("▶ Abrir ", "▶ Open ") + spec.name);
                    btn.setOnClickListener(v -> {
                        dlg.dismiss();
                        if (parentDialog != null && parentDialog.isShowing()) {
                            parentDialog.dismiss();
                        }
                        openNewRootContainerSession(spec);
                    });
                } else {
                    stageTv.setText(tr("Error / Cancelado: ", "Error / Cancelled: ") + res.message);
                    btn.setText(tr("Cerrar", "Close"));
                    btn.setOnClickListener(v -> dlg.dismiss());
                }
            });
        });
    }

    private void showCloneContainerDialog(
        final RootContainerManager.ContainerSpec src,
        final Runnable onCloned
    ) {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18), dp(14), dp(18), dp(10));

        TextView descTv = new TextView(this);
        descTv.setText(trf(
            "Clonar '%s' (%s) a un nuevo contenedor aislado. Puedes conservar el formato o empaquetarlo en .img ext4 sparse.",
            "Clone '%s' (%s) to a new isolated container. You can keep the format or pack it into a sparse ext4 .img.",
            src.name, src.getStorageBadge()));
        descTv.setTextColor(Color.parseColor("#8B949E"));
        descTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        descTv.setPadding(0, 0, 0, dp(10));
        content.addView(descTv);

        final EditText nameEdit = new EditText(this);
        nameEdit.setSingleLine(true);
        nameEdit.setText(src.name + tr(" Copia", " Copy"));
        content.addView(nameEdit);

        final RadioGroup fmtGroup = new RadioGroup(this);
        fmtGroup.setOrientation(LinearLayout.VERTICAL);
        final RadioButton rbImg = new RadioButton(this);
        rbImg.setId(View.generateViewId());
        rbImg.setText(tr("Clonar como imagen .img (ext4 sparse portable)", "Clone as .img image (portable sparse ext4)"));
        final RadioButton rbDir = new RadioButton(this);
        rbDir.setId(View.generateViewId());
        rbDir.setText(tr("Clonar como directorio nativo aislado (DIR + NS)", "Clone as isolated native directory (DIR + NS)"));
        fmtGroup.addView(rbImg);
        fmtGroup.addView(rbDir);
        rbImg.setChecked(true);
        content.addView(fmtGroup);

        final LinearLayout sizeBox = new LinearLayout(this);
        sizeBox.setOrientation(LinearLayout.VERTICAL);
        TextView sizeLbl = new TextView(this);
        sizeLbl.setText(tr("Capacidad máxima .img destino:", "Target .img max capacity:"));
        sizeLbl.setPadding(0, dp(8), 0, dp(2));
        sizeBox.addView(sizeLbl);
        HorizontalScrollView sizeScroll = new HorizontalScrollView(this);
        sizeScroll.setHorizontalScrollBarEnabled(false);
        final RadioGroup sizeGroup = new RadioGroup(this);
        sizeGroup.setOrientation(LinearLayout.HORIZONTAL);
        final int[] presets = RootContainerManager.IMAGE_SIZE_PRESETS_MB;
        final RadioButton[] sizeBtns = new RadioButton[presets.length];
        int preferredSize = Math.max(RootContainerManager.DEFAULT_IMAGE_SIZE_MB, src.imageSizeMb);
        boolean anyChecked = false;
        for (int i = 0; i < presets.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setText(RootContainerManager.formatSizeMb(presets[i]));
            rb.setPadding(0, 0, dp(8), 0);
            sizeBtns[i] = rb;
            sizeGroup.addView(rb);
            if (!anyChecked && presets[i] >= preferredSize) {
                rb.setChecked(true);
                anyChecked = true;
            }
        }
        if (!anyChecked && sizeBtns.length > 0) sizeBtns[sizeBtns.length - 1].setChecked(true);
        sizeScroll.addView(sizeGroup);
        sizeBox.addView(sizeScroll);
        content.addView(sizeBox);

        fmtGroup.setOnCheckedChangeListener((g, id) ->
            sizeBox.setVisibility(rbImg.isChecked() ? View.VISIBLE : View.GONE));

        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);

        new AlertDialog.Builder(this)
            .setTitle(tr("📋 Clonar contenedor", "📋 Clone container"))
            .setView(scroll)
            .setPositiveButton(tr("Clonar ahora", "Clone now"), (d, w) -> {
                String dstName = nameEdit.getText().toString().trim();
                if (dstName.isEmpty()) dstName = src.name + tr(" Copia", " Copy");
                String uniqueId = RootContainerManager.ensureUniqueId(dstName, mSettings.getAllRootContainers());
                String dstType = rbImg.isChecked() ? RootContainerManager.TYPE_IMG : RootContainerManager.TYPE_DIR;
                int dstSizeMb = RootContainerManager.DEFAULT_IMAGE_SIZE_MB;
                for (int i = 0; i < sizeBtns.length; i++) {
                    if (sizeBtns[i].isChecked()) {
                        dstSizeMb = presets[i];
                        break;
                    }
                }
                final RootContainerManager.ContainerSpec dst = RootContainerManager.ContainerSpec.createManaged(
                    uniqueId, dstName, dstType, src.release, dstSizeMb, true);

                runContainerOpWithProgress(
                    trf("Clonando '%s' → '%s' (%s)...", "Cloning '%s' → '%s' (%s)...", src.name, dst.name, dst.getStorageBadge()),
                    () -> RootContainerManager.cloneContainer(src, dst),
                    res -> {
                        if (res.isOk()) {
                            mSettings.upsertCustomRootContainer(dst);
                            Toast.makeText(this, trf("✓ Contenedor '%s' clonado correctamente.", "✓ Container '%s' cloned successfully.", dst.name), Toast.LENGTH_LONG).show();
                            runRequirementsCheckAsync(false, true);
                            if (onCloned != null) onCloned.run();
                        } else {
                            new AlertDialog.Builder(this)
                                .setTitle(tr("Error al clonar", "Clone error"))
                                .setMessage(res.stderr.isEmpty() ? res.stdout : res.stderr)
                                .setPositiveButton(tr("Entendido", "OK"), null)
                                .show();
                        }
                    }
                );
            })
            .setNegativeButton(tr("Cancelar", "Cancel"), null)
            .show();
    }

    private void showResizeContainerDialog(
        final RootContainerManager.ContainerSpec spec,
        final Runnable onResized
    ) {
        final List<Integer> options = new ArrayList<>();
        int[] candidates = { spec.imageSizeMb + 4096, 8192, 16384, 32768, 65536, 131072 };
        for (int mb : candidates) {
            int clamped = RootContainerManager.clampImageSizeMb(mb);
            if (clamped > spec.imageSizeMb && !options.contains(clamped)) {
                options.add(clamped);
            }
        }
        Collections.sort(options);
        if (options.isEmpty()) {
            Toast.makeText(this, tr("La imagen ya alcanzó el tamaño máximo soportado.", "Image already reached maximum supported size."), Toast.LENGTH_LONG).show();
            return;
        }
        String[] labels = new String[options.size()];
        for (int i = 0; i < options.size(); i++) {
            labels[i] = trf("Ampliar a %s (sparse ext4)", "Expand to %s (sparse ext4)", RootContainerManager.formatSizeMb(options.get(i)));
        }
        new AlertDialog.Builder(this)
            .setTitle(trf("📐 Ampliar '%s' (actual: %s)", "📐 Expand '%s' (current: %s)", spec.name, RootContainerManager.formatSizeMb(spec.imageSizeMb)))
            .setItems(labels, (d, idx) -> {
                final int newMb = options.get(idx);
                runContainerOpWithProgress(
                    trf("Ampliando imagen .img a %s (e2fsck + resize2fs)...", "Expanding .img image to %s (e2fsck + resize2fs)...", RootContainerManager.formatSizeMb(newMb)),
                    () -> RootContainerManager.resizeImageContainer(spec, newMb),
                    res -> {
                        if (res.isOk()) {
                            mSettings.upsertCustomRootContainer(spec.withImageSizeMb(newMb));
                            Toast.makeText(this, trf("✓ Imagen ampliada a %s", "✓ Image expanded to %s", RootContainerManager.formatSizeMb(newMb)), Toast.LENGTH_LONG).show();
                            runRequirementsCheckAsync(false, true);
                            if (onResized != null) onResized.run();
                        } else {
                            new AlertDialog.Builder(this)
                                .setTitle(tr("Error al ampliar imagen", "Image resize error"))
                                .setMessage(res.stderr.isEmpty() ? res.stdout : res.stderr)
                                .setPositiveButton(tr("Entendido", "OK"), null)
                                .show();
                        }
                    }
                );
            })
            .setNegativeButton(tr("Cancelar", "Cancel"), null)
            .show();
    }

    private void confirmDeleteContainer(
        final RootContainerManager.ContainerSpec spec,
        final Runnable onDeleted
    ) {
        if (spec.isDefaultLegacy) {
            Toast.makeText(this, tr("El sistema principal /data/local/debian está protegido.", "The main system /data/local/debian is protected."), Toast.LENGTH_LONG).show();
            return;
        }
        String targetDesc = spec.isImageContainer()
            ? (spec.imagePath + "\n" + spec.getContainerBaseDir())
            : spec.getContainerBaseDir();
        new AlertDialog.Builder(this)
            .setTitle(trf("🗑 Eliminar contenedor '%s'", "🗑 Delete container '%s'", spec.name))
            .setMessage(trf(
                "Se desmontará y eliminará definitivamente:\n%s\n\nTu sistema principal (/data/local/debian) y tu /sdcard NO se verán afectados.",
                "Will unmount and permanently delete:\n%s\n\nYour main system (/data/local/debian) and /sdcard will NOT be affected.",
                targetDesc))
            .setPositiveButton(tr("Eliminar definitivamente", "Delete permanently"), (d, w) -> runContainerOpWithProgress(
                trf("Desmontando y eliminando '%s'...", "Unmounting and deleting '%s'...", spec.name),
                () -> RootContainerManager.deleteContainer(spec),
                res -> {
                    if (res.isOk()) {
                        mSettings.removeCustomRootContainer(spec.id);
                        Toast.makeText(this, trf("✓ Contenedor '%s' eliminado.", "✓ Container '%s' deleted.", spec.name), Toast.LENGTH_SHORT).show();
                        runRequirementsCheckAsync(false, true);
                        if (onDeleted != null) onDeleted.run();
                    } else {
                        new AlertDialog.Builder(this)
                            .setTitle(tr("No se pudo eliminar", "Could not delete"))
                            .setMessage(res.stderr.isEmpty() ? res.stdout : res.stderr)
                            .setPositiveButton(tr("Entendido", "OK"), null)
                            .show();
                    }
                }
            ))
            .setNegativeButton(tr("Cancelar", "Cancel"), null)
            .show();
    }

    private interface RootContainerTask {
        ChrootManager.ExecResult run();
    }

    private interface RootContainerCallback {
        void onComplete(ChrootManager.ExecResult result);
    }

    private void runContainerOpWithProgress(
        final String message,
        final RootContainerTask task,
        final RootContainerCallback callback
    ) {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(18), dp(14), dp(18), dp(14));

        TextView msgTv = new TextView(this);
        msgTv.setText(message);
        msgTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        msgTv.setPadding(0, 0, 0, dp(10));
        layout.addView(msgTv);
        layout.addView(new ProgressBar(this));

        final AlertDialog progDlg = new AlertDialog.Builder(this)
            .setTitle(tr("Contenedores Root", "Root Containers"))
            .setView(layout)
            .setCancelable(false)
            .create();
        progDlg.show();

        mBgExecutor.execute(() -> {
            final ChrootManager.ExecResult res = task.run();
            runOnUiThread(() -> {
                if (progDlg.isShowing()) progDlg.dismiss();
                if (!isFinishing() && !isDestroyed() && callback != null) {
                    callback.onComplete(res);
                }
            });
        });
    }

    private void showProotManageDialog() {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18), dp(14), dp(18), dp(10));

        final TextView statusBox = new TextView(this);
        statusBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        statusBox.setTypeface(Typeface.MONOSPACE);
        statusBox.setPadding(dp(10), dp(8), dp(10), dp(8));
        statusBox.setBackgroundColor(Color.parseColor("#161B22"));
        statusBox.setTextColor(Color.parseColor("#C9D1D9"));
        statusBox.setText(formatProotCardSummary(mLastReport));
        content.addView(statusBox);

        final Switch seccompSwitch = new Switch(this);
        seccompSwitch.setText(tr("Modo compatibilidad seccomp (PROOT_NO_SECCOMP=1)", "Seccomp compatibility mode (PROOT_NO_SECCOMP=1)"));
        seccompSwitch.setPadding(0, dp(12), 0, dp(4));
        seccompSwitch.setChecked(mSettings.isProotDisableSeccomp());
        seccompSwitch.setOnCheckedChangeListener((btn, checked) -> {
            mSettings.setProotDisableSeccomp(checked);
            mBgExecutor.execute(() -> {
                try {
                    if (ProotManager.getRootfsDir(MainActivity.this).isDirectory()) {
                        ProotManager.installLauncherScript(MainActivity.this, checked);
                    }
                    runOnUiThread(() -> {
                        statusBox.setText(formatProotCardSummary(mLastReport));
                        renderDashboardReport(mLastReport);
                    });
                } catch (IOException ignored) {
                }
            });
        });
        content.addView(seccompSwitch);

        TextView seccompHint = new TextView(this);
        seccompHint.setText(tr("Actívalo si PRoot falla con errores de ptrace/seccomp al abrir Debian 12 o ejecutar apt.",
            "Enable if PRoot fails with ptrace/seccomp errors when opening Debian 12 or running apt."));
        seccompHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        seccompHint.setTextColor(Color.parseColor("#8B949E"));
        content.addView(seccompHint);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);

        AlertDialog.Builder builder = new AlertDialog.Builder(this)
            .setTitle(tr("Gestión Camino 2 (Sin Root • PRoot)", "Path 2 Management (Rootless • PRoot)"))
            .setView(scroll)
            .setPositiveButton(tr("Instalar / Reinstalar Debian 12", "Install / Reinstall Debian 12"), null)
            .setNegativeButton(tr("Cerrar", "Close"), null);

        if (mLastReport.prootStatus.rootfsExists) {
            builder.setNeutralButton(tr("Más acciones", "More actions"), null);
        }

        final AlertDialog dialog = builder.create();
        if (mLastReport.prootStatus.rootfsExists) {
            Button upgradeProotBtn = makeActionButton(tr("⬆ Actualizar Debian (paquetes / versión)", "⬆ Upgrade Debian (packages / release)"), "#1F6FEB", v -> {
                dialog.dismiss();
                showDebianUpgradeDialog(false);
            });
            LinearLayout.LayoutParams upLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            upLp.topMargin = dp(10);
            content.addView(upgradeProotBtn, 1, upLp);
        }
        dialog.setOnShowListener(dlg -> {
            Button installBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            installBtn.setOnClickListener(v -> {
                if (mLastReport.prootStatus.rootfsExists) {
                    new AlertDialog.Builder(MainActivity.this)
                        .setTitle(tr("Reinstalar Debian 12 (Sin Root)", "Reinstall Debian 12 (Rootless)"))
                        .setMessage(tr("Se eliminará el rootfs PRoot actual en almacenamiento interno y se descargará uno limpio.\n\n¿Continuar?",
                            "The current internal PRoot rootfs will be deleted and a clean image downloaded.\n\nContinue?"))
                        .setPositiveButton(tr("Sí, reinstalar", "Yes, reinstall"), (d2, w2) -> {
                            dialog.dismiss();
                            confirmStorageAndStartInstall(false, TerminalSettings.DEFAULT_DEBIAN_RELEASE, null, null);
                        })
                        .setNegativeButton(tr("Cancelar", "Cancel"), null)
                        .show();
                } else {
                    dialog.dismiss();
                    confirmStorageAndStartInstall(false, TerminalSettings.DEFAULT_DEBIAN_RELEASE, null, null);
                }
            });

            Button neutralBtn = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
            if (neutralBtn != null) {
                neutralBtn.setOnClickListener(v -> {
                    String[] opts = {
                        tr("⬆ Actualizar Debian (paquetes / versión)", "⬆ Upgrade Debian (packages / release)"),
                        tr("Abrir sesión Debian (Sin Root)", "Open Debian session (Rootless)"),
                        tr("Abrir /root en Gestor de Archivos (SAF)", "Open /root in File Manager (SAF)"),
                        tr("Respaldo y Restauración (.tar.gz)", "Backup & Restore (.tar.gz)"),
                        tr("Configurar almacenamiento (setup-storage)", "Setup shared storage (setup-storage)"),
                        tr("Regenerar script lanzador PRoot", "Regenerate PRoot launcher script"),
                        tr("Desinstalar Debian PRoot", "Uninstall Debian PRoot")
                    };
                    new AlertDialog.Builder(MainActivity.this)
                        .setTitle(tr("Acciones PRoot", "PRoot Actions"))
                        .setItems(opts, (d2, idx) -> {
                            if (idx == 0) {
                                dialog.dismiss();
                                showDebianUpgradeDialog(false);
                            } else if (idx == 1) {
                                dialog.dismiss();
                                openNewProotDebianSession();
                            } else if (idx == 2) {
                                dialog.dismiss();
                                openDocumentsProvider();
                            } else if (idx == 3) {
                                dialog.dismiss();
                                showBackupRestoreDialog();
                            } else if (idx == 4) {
                                dialog.dismiss();
                                runSetupStorageFlow();
                            } else if (idx == 5) {
                                mBgExecutor.execute(() -> {
                                    try {
                                        File rootfs = ProotManager.getRootfsDir(MainActivity.this);
                                        if (rootfs.isDirectory()) {
                                            ProotManager.configureRootfs(rootfs);
                                        }
                                        ProotManager.installLauncherScript(
                                            MainActivity.this, mSettings.isProotDisableSeccomp());
                                        runOnUiThread(() -> Toast.makeText(
                                            MainActivity.this, tr("Script lanzador PRoot regenerado", "PRoot launcher script regenerated"), Toast.LENGTH_SHORT).show());
                                    } catch (IOException e) {
                                        runOnUiThread(() -> Toast.makeText(
                                            MainActivity.this, "Error: " + e.getMessage(), Toast.LENGTH_LONG).show());
                                    }
                                });
                            } else if (idx == 6) {
                                new AlertDialog.Builder(MainActivity.this)
                                    .setTitle(tr("Desinstalar Debian (Sin Root)", "Uninstall Debian (Rootless)"))
                                    .setMessage(tr("Se borrarán los archivos del entorno PRoot interno. No afecta ningún chroot con root.",
                                        "Internal PRoot environment files will be deleted. Root chroots are unaffected."))
                                    .setPositiveButton(tr("Desinstalar", "Uninstall"), (d3, w3) -> {
                                        dialog.dismiss();
                                        mBgExecutor.execute(() -> {
                                            ProotManager.uninstallRootfs(MainActivity.this);
                                            final SystemRequirements.Report fresh = SystemRequirements.runCheck(
                                                MainActivity.this, mSettings);
                                            runOnUiThread(() -> {
                                                mLastReport = fresh;
                                                renderDashboardReport(fresh);
                                                updateChrootStatusBadges(fresh);
                                                Toast.makeText(MainActivity.this,
                                                    tr("Entorno Debian PRoot desinstalado.", "Debian PRoot environment uninstalled."), Toast.LENGTH_SHORT).show();
                                            });
                                        });
                                    })
                                    .setNegativeButton(tr("Cancelar", "Cancel"), null)
                                    .show();
                            }
                        })
                        .show();
                });
            }
        });
        dialog.show();
    }


    private void showDebianUpgradeDialog(final boolean isRootMode) {
        if (isRootMode) {
            showDebianUpgradeDialog(true, mSettings.getActiveRootContainer(), null);
        } else {
            showDebianUpgradeDialog(false, null, mSettings.getActiveProotSpace());
        }
    }

    private void showDebianUpgradeDialog(final ProotSpaceManager.ProotSpaceSpec prootSpace) {
        showDebianUpgradeDialog(false, null, prootSpace != null ? prootSpace : mSettings.getActiveProotSpace());
    }

    private void showDebianUpgradeDialog(
        final boolean isRootMode,
        final RootContainerManager.ContainerSpec rootContainer
    ) {
        showDebianUpgradeDialog(isRootMode, rootContainer, isRootMode ? null : mSettings.getActiveProotSpace());
    }

    private void showDebianUpgradeDialog(
        final boolean isRootMode,
        final RootContainerManager.ContainerSpec rootContainer,
        final ProotSpaceManager.ProotSpaceSpec prootSpace
    ) {
        final RootContainerManager.ContainerSpec targetSpec = isRootMode
            ? (rootContainer != null ? rootContainer : mSettings.getActiveRootContainer())
            : null;
        final ProotSpaceManager.ProotSpaceSpec targetProot = !isRootMode
            ? (prootSpace != null ? prootSpace : mSettings.getActiveProotSpace())
            : null;
        final String chrootPath = targetSpec != null ? targetSpec.rootfsPath : mSettings.getChrootPath();
        final File prootRootfs = targetProot != null
            ? targetProot.getRootfsDir(MainActivity.this)
            : ProotManager.getRootfsDir(MainActivity.this);
        final long fallbackFree = Math.max(0L, mLastReport.freeStorageMb * 1024L * 1024L);
        Toast.makeText(this, tr("Analizando entorno Debian...", "Inspecting Debian environment..."), Toast.LENGTH_SHORT).show();

        mBgExecutor.execute(() -> {
            if (isRootMode && targetSpec != null && targetSpec.isImageContainer()) {
                ChrootManager.ExecResult mntRes = RootContainerManager.ensureContainerMounted(targetSpec);
                if (!mntRes.isOk()) {
                    runOnUiThread(() -> Toast.makeText(MainActivity.this,
                        tr("No se pudo montar la imagen .img: ", "Could not mount .img image: ") + (mntRes.stderr.isEmpty() ? mntRes.stdout : mntRes.stderr),
                        Toast.LENGTH_LONG).show());
                    return;
                }
            }
            long freeBytes = DebianUpgradeManager.queryFreeStorageBytes(
                isRootMode ? new File("/data") : prootRootfs);
            if (freeBytes <= 0L) freeBytes = fallbackFree;
            final DebianUpgradeManager.UpgradeState state = isRootMode
                ? DebianUpgradeManager.inspectRootState(chrootPath, freeBytes)
                : DebianUpgradeManager.inspectProotState(prootRootfs, freeBytes);

            runOnUiThread(() -> {
                if (!state.rootfsExists) {
                    Toast.makeText(MainActivity.this,
                        isRootMode
                            ? tr("No se detectó instalación Debian en ", "No Debian installation found at ") + chrootPath
                            : tr("No se detectó instalación Debian PRoot.", "No Debian PRoot installation found."),
                        Toast.LENGTH_LONG).show();
                    return;
                }
                presentDebianUpgradeWizard(isRootMode, targetSpec, targetProot, state);
            });
        });
    }

    private void presentDebianUpgradeWizard(
        final boolean isRootMode,
        final RootContainerManager.ContainerSpec rootContainer,
        final ProotSpaceManager.ProotSpaceSpec prootSpace,
        final DebianUpgradeManager.UpgradeState state
    ) {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18), dp(14), dp(18), dp(10));

        TextView statusBox = new TextView(this);
        statusBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        statusBox.setTypeface(Typeface.MONOSPACE);
        statusBox.setPadding(dp(10), dp(8), dp(10), dp(8));
        statusBox.setBackgroundColor(Color.parseColor("#161B22"));
        statusBox.setTextColor(Color.parseColor("#C9D1D9"));
        String envLabel;
        if (!isRootMode) {
            envLabel = (prootSpace != null && !prootSpace.isDefaultLegacy)
                ? (prootSpace.name + " [PRoot]")
                : tr("Sin Root (PRoot)", "Rootless (PRoot)");
        } else if (rootContainer != null && !rootContainer.isDefaultLegacy) {
            envLabel = rootContainer.name + " [" + rootContainer.getStorageBadge() + "]";
        } else {
            envLabel = tr("Con Root (Chroot)", "Root (Chroot)");
        }
        StringBuilder sb = new StringBuilder();
        sb.append(tr("Entorno:   ", "Target:    ")).append(envLabel).append('\n');
        sb.append(tr("Versión:   ", "Version:   ")).append(state.prettyName.isEmpty() ? "Debian" : state.prettyName).append('\n');
        sb.append(tr("Espacio:   ", "Free disk: ")).append(state.freeStorageBytes > 0L
            ? BackupManager.formatByteSize(state.freeStorageBytes) + tr(" libres", " free")
            : tr("Desconocido", "Unknown")).append('\n');
        if (isRootMode && (state.rootHomeTooLarge || state.rootHomeBytes >= 0L)) {
            sb.append("/root:     ").append(state.rootHomeTooLarge
                ? tr("Grande (> 2 GB)", "Large (> 2 GB)")
                : BackupManager.formatByteSize(state.rootHomeBytes)).append('\n');
        }
        sb.append("policy-rc: ").append(state.hasPolicyRcD
            ? tr("Ya existe", "Already exists")
            : tr("Temporal automático (bloquea daemons)", "Temporary auto (blocks daemons)")).append('\n');
        sb.append(tr("Repos 3ro: ", "3rd repos: "));
        if (state.thirdPartyRepoFiles.isEmpty()) {
            sb.append(tr("Ninguno en sources.list.d", "None in sources.list.d"));
        } else {
            sb.append(TextUtils.join(", ", state.thirdPartyRepoFiles));
        }
        statusBox.setText(sb.toString());
        content.addView(statusBox);

        TextView modeLbl = new TextView(this);
        modeLbl.setText(tr("Tipo de actualización:", "Upgrade mode:"));
        modeLbl.setTypeface(Typeface.DEFAULT_BOLD);
        modeLbl.setPadding(0, dp(12), 0, dp(4));
        content.addView(modeLbl);

        final RadioGroup modeGroup = new RadioGroup(this);
        modeGroup.setOrientation(LinearLayout.VERTICAL);

        final RadioButton rbPackages = new RadioButton(this);
        rbPackages.setId(View.generateViewId());
        rbPackages.setText(trf(
            "Actualizar paquetes (apt full-upgrade)\nMantiene %s sin cambiar de rama.",
            "Upgrade packages (apt full-upgrade)\nKeeps %s without switching release branch.",
            DebianUpgradeManager.codenameDisplayLabel(state.currentCodename)));
        rbPackages.setPadding(0, dp(4), 0, dp(8));
        rbPackages.setChecked(true);
        modeGroup.addView(rbPackages);

        final RadioButton rbRelease;
        if (state.canUpgradeRelease()) {
            rbRelease = new RadioButton(this);
            rbRelease.setId(View.generateViewId());
            rbRelease.setText(trf(
                "Subir a %s (oficial en 2 fases)\nActualiza sources.list con respaldo de /etc/apt y rollback si falla apt update.",
                "Upgrade to %s (official 2-phase)\nUpdates sources.list with /etc/apt backup and automatic rollback if apt update fails.",
                DebianUpgradeManager.codenameDisplayLabel(state.targetCodename)));
            rbRelease.setPadding(0, dp(4), 0, dp(6));
            modeGroup.addView(rbRelease);
        } else {
            rbRelease = null;
            TextView latestNote = new TextView(this);
            latestNote.setText(trf(
                "✓ Ya estás en %s (rama estable más reciente soportada).",
                "✓ Already on %s (latest supported stable branch).",
                DebianUpgradeManager.codenameDisplayLabel(state.currentCodename)));
            latestNote.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            latestNote.setTextColor(Color.parseColor("#3FB950"));
            latestNote.setPadding(0, dp(4), 0, dp(6));
            content.addView(latestNote);
        }
        content.addView(modeGroup);

        final LinearLayout safetyBox = new LinearLayout(this);
        safetyBox.setOrientation(LinearLayout.VERTICAL);
        safetyBox.setPadding(0, dp(6), 0, 0);

        final CheckBox cbBackup = new CheckBox(this);
        final boolean largeRootHome = isRootMode && state.isRootHomeLarge();
        if (!isRootMode) {
            cbBackup.setText(tr("Crear respaldo temporal PRoot (.tar.gz) antes de actualizar", "Create temporary PRoot backup (.tar.gz) before upgrading"));
            cbBackup.setChecked(true);
        } else if (largeRootHome) {
            String sizeNote = state.rootHomeTooLarge
                ? "> 2 GB"
                : BackupManager.formatByteSize(state.rootHomeBytes);
            cbBackup.setText(trf("Respaldar /root (.tar.gz) antes de actualizar (opcional: %s; apt no modifica /root)",
                "Backup /root (.tar.gz) before upgrading (optional: %s; apt does not modify /root)", sizeNote));
            cbBackup.setChecked(false);
        } else {
            cbBackup.setText(tr("Respaldar /root (.tar.gz) antes de actualizar", "Backup /root (.tar.gz) before upgrading"));
            cbBackup.setChecked(true);
        }
        safetyBox.addView(cbBackup);

        final CheckBox cbAutoCleanBackup = new CheckBox(this);
        cbAutoCleanBackup.setText(tr("Eliminar respaldo temporal automáticamente si termina sin errores", "Auto-delete temporary backup if upgrade succeeds"));
        cbAutoCleanBackup.setChecked(true);
        safetyBox.addView(cbAutoCleanBackup);

        final CheckBox cbDisableRepos = new CheckBox(this);
        cbDisableRepos.setText(tr("Pausar repos de terceros durante el salto (y reactivar los compatibles al terminar)",
            "Pause third-party repos during upgrade (and re-enable compatible ones afterward)"));
        cbDisableRepos.setChecked(!state.thirdPartyRepoFiles.isEmpty());
        cbDisableRepos.setVisibility(state.thirdPartyRepoFiles.isEmpty() ? View.GONE : View.VISIBLE);
        safetyBox.addView(cbDisableRepos);

        TextView safetyHint = new TextView(this);
        safetyHint.setText(tr(
            "Conserva tus archivos de configuración (--force-confold), inyecta policy-rc.d temporal y abre una pestaña en vivo con el progreso.",
            "Preserves your config files (--force-confold), injects temporary policy-rc.d, and opens a live progress tab."));
        safetyHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        safetyHint.setTextColor(Color.parseColor("#8B949E"));
        safetyHint.setPadding(0, dp(6), 0, 0);
        safetyBox.addView(safetyHint);

        content.addView(safetyBox);

        final Runnable refreshVisibility = () -> {
            boolean isRelease = rbRelease != null && rbRelease.isChecked();
            cbBackup.setVisibility(isRelease ? View.VISIBLE : View.GONE);
            cbAutoCleanBackup.setVisibility(isRelease && cbBackup.isChecked() ? View.VISIBLE : View.GONE);
            cbDisableRepos.setVisibility(isRelease && !state.thirdPartyRepoFiles.isEmpty() ? View.VISIBLE : View.GONE);
        };
        modeGroup.setOnCheckedChangeListener((g, id) -> refreshVisibility.run());
        cbBackup.setOnCheckedChangeListener((btn, checked) -> refreshVisibility.run());
        refreshVisibility.run();

        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);

        new AlertDialog.Builder(this)
            .setTitle(tr("⬆ Actualizar Debian", "⬆ Upgrade Debian"))
            .setView(scroll)
            .setPositiveButton(tr("Iniciar actualización", "Start upgrade"), (d, w) -> {
                final boolean isRelease = rbRelease != null && rbRelease.isChecked();
                final boolean doBackup = isRelease && cbBackup.isChecked();
                final boolean autoCleanBackup = doBackup && cbAutoCleanBackup.isChecked();
                final boolean disableThirdParty = isRelease && cbDisableRepos.isChecked();

                if (isRelease && !state.hasEnoughSpaceForRelease()) {
                    new AlertDialog.Builder(MainActivity.this)
                        .setTitle(tr("Espacio libre bajo", "Low free space"))
                        .setMessage(trf(
                            "Se recomiendan al menos 2 GB libres para subir a %s (disponibles: %s).\n\n¿Continuar de todas formas?",
                            "At least 2 GB free is recommended to upgrade to %s (available: %s).\n\nContinue anyway?",
                            DebianUpgradeManager.codenameDisplayLabel(state.targetCodename),
                            BackupManager.formatByteSize(state.freeStorageBytes)))
                        .setPositiveButton(tr("Continuar", "Continue"), (d2, w2) ->
                            proceedWithDebianUpgrade(isRootMode, rootContainer, prootSpace, state, true, doBackup, autoCleanBackup, disableThirdParty))
                        .setNegativeButton(tr("Cancelar", "Cancel"), null)
                        .show();
                } else {
                    proceedWithDebianUpgrade(isRootMode, rootContainer, prootSpace, state, isRelease, doBackup, autoCleanBackup, disableThirdParty);
                }
            })
            .setNegativeButton(tr("Cancelar", "Cancel"), null)
            .show();
    }

    private void proceedWithDebianUpgrade(
        final boolean isRootMode,
        final RootContainerManager.ContainerSpec rootContainer,
        final ProotSpaceManager.ProotSpaceSpec prootSpace,
        final DebianUpgradeManager.UpgradeState state,
        final boolean isReleaseUpgrade,
        final boolean doBackupFirst,
        final boolean autoCleanBackupOnSuccess,
        final boolean disableThirdPartyRepos
    ) {
        final String upgradeCmd = isReleaseUpgrade
            ? DebianUpgradeManager.generateReleaseUpgradeCommand(
                state.currentCodename, state.targetCodename, disableThirdPartyRepos)
            : DebianUpgradeManager.generatePackageUpgradeCommand();
        String targetTag = !isRootMode
            ? (prootSpace != null && !prootSpace.isDefaultLegacy ? (" (" + prootSpace.name + ")") : " (PRoot)")
            : (rootContainer != null && !rootContainer.isDefaultLegacy
                ? (" (" + rootContainer.name + ")")
                : " (Root)");
        final String sessionLabel = isReleaseUpgrade
            ? (tr("Subir a ", "Upgrade to ") + DebianUpgradeManager.shortDisplayName(state.targetCodename) + targetTag)
            : (tr("Actualizar paquetes", "Upgrade packages") + targetTag);

        if (!doBackupFirst) {
            startDebianUpgradeInTerminal(isRootMode, rootContainer, prootSpace, upgradeCmd, sessionLabel, null);
            return;
        }

        final File outDir = BackupManager.getDefaultBackupDir(this);
        final String prefix = !isRootMode
            ? (prootSpace != null && !prootSpace.isDefaultLegacy
                ? ("proot-" + prootSpace.id + "-pre-upgrade")
                : "proot-pre-upgrade")
            : (rootContainer != null && !rootContainer.isDefaultLegacy
                ? ("container-" + rootContainer.id + "-pre-upgrade-home")
                : "root-pre-upgrade-home");
        final File outFile = new File(outDir, BackupManager.buildArchiveFilename(prefix));

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(18), dp(14), dp(18), dp(10));

        final TextView msgTv = new TextView(this);
        msgTv.setText(tr("Creando respaldo previo en:\n", "Creating pre-upgrade backup at:\n") + outFile.getAbsolutePath());
        msgTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        layout.addView(msgTv);

        layout.addView(new ProgressBar(this));

        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final AlertDialog progDlg = new AlertDialog.Builder(this)
            .setTitle(tr("Respaldo previo de seguridad...", "Safety backup in progress..."))
            .setView(layout)
            .setCancelable(false)
            .setNegativeButton(tr("Cancelar", "Cancel"), null)
            .create();

        progDlg.setOnShowListener(d -> progDlg.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v -> {
            cancelled.set(true);
            msgTv.setText(tr("Cancelando respaldo...", "Cancelling backup..."));
            progDlg.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
        }));
        progDlg.show();

        final byte[] metaBytes = mSettings.exportMetadataBytes();
        final String chrootPath = (rootContainer != null) ? rootContainer.rootfsPath : mSettings.getChrootPath();
        final File prootBackupRootfs = (prootSpace != null)
            ? prootSpace.getRootfsDir(MainActivity.this)
            : ProotManager.getRootfsDir(MainActivity.this);
        mBgExecutor.execute(() -> {
            final BackupManager.BackupResult res;
            if (isRootMode) {
                res = BackupManager.backupRootHome(chrootPath, outFile);
            } else {
                res = BackupManager.createTarGz(
                    prootBackupRootfs,
                    outFile,
                    BackupManager.META_ENTRY_NAME,
                    metaBytes,
                    BackupManager.SKIP_ROOTFS_TOP_DIRS,
                    cancelled,
                    (entries, bytes, entry) -> runOnUiThread(() -> msgTv.setText(
                        trf("Entradas: %d (%s)\n%s", "Entries: %d (%s)\n%s", entries, BackupManager.formatByteSize(bytes), entry)))
                );
            }
            runOnUiThread(() -> {
                if (progDlg.isShowing()) progDlg.dismiss();
                if (cancelled.get()) {
                    Toast.makeText(MainActivity.this,
                        tr("Actualización cancelada (sin cambios en Debian).", "Upgrade cancelled (Debian unchanged)."), Toast.LENGTH_SHORT).show();
                    return;
                }
                if (!res.success) {
                    new AlertDialog.Builder(MainActivity.this)
                        .setTitle(tr("Error en respaldo previo", "Pre-upgrade backup error"))
                        .setMessage(trf("No se pudo crear el respaldo de seguridad:\n%s\n\nNo se modificó Debian.",
                            "Could not create safety backup:\n%s\n\nDebian was not modified.", res.message))
                        .setPositiveButton(tr("Entendido", "OK"), null)
                        .show();
                    return;
                }
                String cleanPath = (autoCleanBackupOnSuccess && res.outputFile != null)
                    ? res.outputFile.getAbsolutePath()
                    : null;
                Toast.makeText(MainActivity.this,
                    trf("✓ Respaldo guardado (%s). Iniciando actualización...",
                        "✓ Backup saved (%s). Starting upgrade...", BackupManager.formatByteSize(res.archiveBytes)),
                    Toast.LENGTH_LONG).show();
                startDebianUpgradeInTerminal(isRootMode, rootContainer, prootSpace, upgradeCmd, sessionLabel, cleanPath);
            });
        });
    }

    private void startDebianUpgradeInTerminal(
        boolean isRootMode,
        RootContainerManager.ContainerSpec rootContainer,
        ProotSpaceManager.ProotSpaceSpec prootSpace,
        String upgradeCmd,
        String sessionLabel,
        String autoDeleteBackupPath
    ) {
        if (mService == null) {
            Toast.makeText(this, tr("Servicio de terminal iniciando, inténtalo de nuevo.", "Terminal service starting, please try again."), Toast.LENGTH_SHORT).show();
            return;
        }
        String targetRootfs;
        String targetScript;
        if (isRootMode) {
            RootContainerManager.ContainerSpec spec = rootContainer != null
                ? rootContainer : mSettings.getActiveRootContainer();
            targetRootfs = spec.rootfsPath;
            targetScript = spec.entryScriptPath;
        } else {
            ProotSpaceManager.ProotSpaceSpec pspec = prootSpace != null
                ? prootSpace : mSettings.getActiveProotSpace();
            targetRootfs = pspec.getRootfsDir(this).getAbsolutePath();
            targetScript = pspec.getLauncherScript(this).getAbsolutePath();
        }
        showTerminalView();
        TerminalSession session = mService.createDebianUpgradeSession(
            isRootMode,
            targetRootfs,
            targetScript,
            upgradeCmd,
            sessionLabel,
            autoDeleteBackupPath,
            this
        );
        switchToSession(session);
        mPendingDesktopInstallRefresh = true;
        ChrootManager.invalidateStatusCache();
        refreshDrawerSessions();
        updateDashboardResumeBar();
    }

    private void startInstallWithProgress(
        final boolean isRootMode,
        final String release,
        final String chrootPath,
        final String scriptPath
    ) {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(18), dp(14), dp(18), dp(10));

        final TextView stageTv = new TextView(this);
        String modeLabel = isRootMode ? tr("Con Root (Chroot)", "Root (Chroot)") : tr("Sin Root (PRoot)", "Rootless (PRoot)");
        stageTv.setText(trf("Iniciando instalación de Debian %s (%s)...", "Starting Debian %s installation (%s)...", release, modeLabel));
        stageTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        stageTv.setTypeface(Typeface.DEFAULT_BOLD);
        layout.addView(stageTv);

        final ProgressBar progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setProgress(0);
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pbLp.setMargins(0, dp(10), 0, dp(10));
        layout.addView(progressBar, pbLp);

        final ScrollView logScroll = new ScrollView(this);
        final TextView logTv = new TextView(this);
        logTv.setTypeface(Typeface.MONOSPACE);
        logTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        logTv.setBackgroundColor(Color.parseColor("#0D1117"));
        logTv.setTextColor(Color.parseColor("#C9D1D9"));
        logTv.setPadding(dp(8), dp(8), dp(8), dp(8));
        logScroll.addView(logTv);
        layout.addView(logScroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(190)));

        final AtomicBoolean cancelled = new AtomicBoolean(false);

        final AlertDialog dlg = new AlertDialog.Builder(this)
            .setTitle(trf("Instalando Debian %s • %s", "Installing Debian %s • %s", release, modeLabel))
            .setView(layout)
            .setCancelable(false)
            .setNegativeButton(tr("Cancelar", "Cancel"), null)
            .create();

        dlg.setOnShowListener(d -> {
            final Button btn = dlg.getButton(AlertDialog.BUTTON_NEGATIVE);
            btn.setOnClickListener(v -> {
                cancelled.set(true);
                stageTv.setText(tr("Cancelando...", "Cancelling..."));
                btn.setEnabled(false);
            });
        });
        dlg.show();

        mBgExecutor.execute(() -> {
            ChrootInstaller.ProgressListener listener = new ChrootInstaller.ProgressListener() {
                @Override
                public void onProgress(int percent, String stage) {
                    runOnUiThread(() -> {
                        progressBar.setProgress(percent);
                        stageTv.setText(percent + "% — " + stage);
                    });
                }

                @Override
                public void onLog(String line) {
                    runOnUiThread(() -> {
                        logTv.append(line + "\n");
                        logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
                    });
                }
            };

            final ChrootInstaller.InstallResult res = isRootMode
                ? ChrootInstaller.installRoot(MainActivity.this, release, chrootPath, scriptPath, cancelled, listener)
                : ChrootInstaller.installProot(MainActivity.this, release, cancelled, listener);

            final SystemRequirements.Report fresh = SystemRequirements.runCheck(MainActivity.this, mSettings);
            runOnUiThread(() -> {
                mLastReport = fresh;
                renderDashboardReport(fresh);
                updateChrootStatusBadges(fresh);
                Button btn = dlg.getButton(AlertDialog.BUTTON_NEGATIVE);
                btn.setEnabled(true);
                if (res.success) {
                    stageTv.setText(tr("100% — ¡Instalación completada!", "100% — Installation complete!"));
                    btn.setText(tr("▶ Abrir Debian 12", "▶ Open Debian 12"));
                    btn.setOnClickListener(v -> {
                        dlg.dismiss();
                        mSettings.setInstallMode(isRootMode ? TerminalSettings.MODE_ROOT : TerminalSettings.MODE_PROOT);
                        if (isRootMode) {
                            openNewRootDebianSession();
                        } else {
                            openNewProotDebianSession();
                        }
                    });
                } else {
                    stageTv.setText(tr("Error / Cancelado: ", "Error / Cancelled: ") + res.message);
                    btn.setText(tr("Cerrar", "Close"));
                    btn.setOnClickListener(v -> dlg.dismiss());
                }
            });
        });
    }

    // -------------------------------------------------------------------------
    // Quick Settings UI
    // -------------------------------------------------------------------------

    private void showSettingsDialog() {
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackgroundColor(Color.parseColor("#0D1117"));
        outer.setPadding(dp(12), dp(12), dp(12), dp(8));

        final AlertDialog[] settingsDlgHolder = new AlertDialog[1];

        // Segmented 3-tab bar: [ Apariencia | Terminal | Sistema ]
        LinearLayout tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setBackground(makeRoundedBg("#161B22", "#30363D", 10));
        tabRow.setPadding(dp(3), dp(3), dp(3), dp(3));
        LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        trLp.bottomMargin = dp(10);

        final Button tabAppear = new Button(this);
        final Button tabTerm = new Button(this);
        final Button tabSys = new Button(this);
        Button[] tabBtns = { tabAppear, tabTerm, tabSys };
        String[] tabLabels = {
            tr("Apariencia", "Appearance"),
            tr("Terminal", "Terminal"),
            tr("Sistema", "System")
        };
        for (int i = 0; i < tabBtns.length; i++) {
            Button tb = tabBtns[i];
            tb.setText(tabLabels[i]);
            tb.setAllCaps(false);
            tb.setSingleLine(true);
            tb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            tb.setTypeface(Typeface.DEFAULT_BOLD);
            tb.setMinHeight(0);
            tb.setMinimumHeight(dp(32));
            tb.setPadding(dp(6), dp(5), dp(6), dp(5));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) lp.leftMargin = dp(3);
            tabRow.addView(tb, lp);
        }
        outer.addView(tabRow, trLp);

        ScrollView scroll = new ScrollView(this);
        FrameLayout tabBodyHost = new FrameLayout(this);

        // =====================================================================
        // TAB 0: APARIENCIA (Idioma, Fuente, Esquema de colores, Material You)
        // =====================================================================
        final LinearLayout appearTab = new LinearLayout(this);
        appearTab.setOrientation(LinearLayout.VERTICAL);

        LinearLayout langCard = makeDialogSectionCard(appearTab, tr("IDIOMA", "LANGUAGE"));
        RadioGroup langGroup = new RadioGroup(this);
        langGroup.setOrientation(LinearLayout.HORIZONTAL);
        final String[] langIds = { AppI18n.LANG_SYSTEM, AppI18n.LANG_ES, AppI18n.LANG_EN };
        final String[] langLabels = { tr("Sistema", "System"), "Español", "English" };
        final String currentLang = mSettings.getAppLanguage();
        for (int i = 0; i < langIds.length; i++) {
            final String lid = langIds[i];
            RadioButton rb = new RadioButton(this);
            rb.setText(langLabels[i]);
            rb.setTextColor(Color.parseColor("#E6EDF3"));
            rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            rb.setId(View.generateViewId());
            langGroup.addView(rb);
            if (lid.equals(currentLang)) rb.setChecked(true);
            rb.setOnClickListener(v -> {
                if (lid.equals(mSettings.getAppLanguage())) return;
                mSettings.setAppLanguage(lid);
                if (mService != null) mService.refreshNotificationLocale();
                if (settingsDlgHolder[0] != null && settingsDlgHolder[0].isShowing()) {
                    settingsDlgHolder[0].dismiss();
                }
                recreate();
            });
        }
        langCard.addView(langGroup);

        LinearLayout fontCard = makeDialogSectionCard(appearTab, tr("TIPOGRAFÍA Y TAMAÑO", "FONT & SIZE"));
        LinearLayout fontRow = new LinearLayout(this);
        fontRow.setOrientation(LinearLayout.HORIZONTAL);
        fontRow.setGravity(Gravity.CENTER_VERTICAL);
        fontRow.setPadding(0, 0, 0, dp(8));

        TextView sizeLbl = new TextView(this);
        sizeLbl.setText(tr("Tamaño:", "Size:"));
        sizeLbl.setTextColor(Color.parseColor("#C9D1D9"));
        sizeLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        fontRow.addView(sizeLbl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TextView fontValTv = new TextView(this);
        fontValTv.setText(mSettings.getFontSizePx() + " px");
        fontValTv.setTextColor(Color.parseColor("#E6EDF3"));
        fontValTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        fontValTv.setGravity(Gravity.CENTER);
        fontValTv.setPadding(dp(12), 0, dp(12), 0);

        Button decBtn = makeOutlinedActionButton("−", "#E6EDF3", v -> {
            int next = TerminalSettings.clampFontSize(mSettings.getFontSizePx() - 2);
            mSettings.setFontSizePx(next);
            mTerminalView.setTextSize(next);
            fontValTv.setText(next + " px");
        });
        decBtn.setMinimumWidth(dp(40));
        decBtn.setMinimumHeight(dp(34));

        Button incBtn = makeOutlinedActionButton("+", "#E6EDF3", v -> {
            int next = TerminalSettings.clampFontSize(mSettings.getFontSizePx() + 2);
            mSettings.setFontSizePx(next);
            mTerminalView.setTextSize(next);
            fontValTv.setText(next + " px");
        });
        incBtn.setMinimumWidth(dp(40));
        incBtn.setMinimumHeight(dp(34));

        fontRow.addView(decBtn, new LinearLayout.LayoutParams(dp(40), dp(34)));
        fontRow.addView(fontValTv);
        fontRow.addView(incBtn, new LinearLayout.LayoutParams(dp(40), dp(34)));
        fontCard.addView(fontRow);

        RadioGroup fontGroup = new RadioGroup(this);
        String currentFont = mSettings.getFontId();
        for (int i = 0; i < TerminalSettings.ALL_FONT_IDS.length; i++) {
            final String fid = TerminalSettings.ALL_FONT_IDS[i];
            RadioButton rb = new RadioButton(this);
            rb.setText(TerminalSettings.getFontDisplayName(fid));
            rb.setTextColor(Color.parseColor("#E6EDF3"));
            rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            rb.setId(View.generateViewId());
            fontGroup.addView(rb);
            if (fid.equals(currentFont)) rb.setChecked(true);
            rb.setOnClickListener(v -> {
                if (TerminalSettings.FONT_CUSTOM.equals(fid)
                    && !new File(getFilesDir(), CUSTOM_FONT_FILE_NAME).isFile()) {
                    Toast.makeText(this, tr("Selecciona un archivo .ttf o .otf para usar fuente personalizada.", "Select a .ttf or .otf file to use a custom font."), Toast.LENGTH_SHORT).show();
                    launchCustomFontPicker();
                    return;
                }
                mSettings.setFontId(fid);
                applyTerminalFont();
            });
        }
        fontCard.addView(fontGroup);

        final Button importFontBtn = makeOutlinedActionButton(
            tr("Importar fuente (.ttf / .otf)", "Import font (.ttf / .otf)"), "#C9D1D9", null);
        LinearLayout.LayoutParams fontImpLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fontImpLp.topMargin = dp(6);
        fontCard.addView(importFontBtn, fontImpLp);

        LinearLayout colorCard = makeDialogSectionCard(appearTab, tr("ESQUEMA DE COLORES", "COLOR SCHEME"));
        RadioGroup schemeGroup = new RadioGroup(this);
        String currentScheme = mSettings.getColorSchemeId();
        for (int i = 0; i < TerminalSettings.ALL_SCHEME_IDS.length; i++) {
            final String id = TerminalSettings.ALL_SCHEME_IDS[i];
            RadioButton rb = new RadioButton(this);
            rb.setText(TerminalSettings.getSchemeDisplayName(id));
            rb.setTextColor(Color.parseColor("#E6EDF3"));
            rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            rb.setId(View.generateViewId());
            schemeGroup.addView(rb);
            if (id.equals(currentScheme)) rb.setChecked(true);
            rb.setOnClickListener(v -> {
                mSettings.setColorSchemeId(id);
                applyColorScheme(id);
            });
        }
        colorCard.addView(schemeGroup);

        Switch matYouSwitch = new Switch(this);
        boolean supportsMonet = Build.VERSION.SDK_INT >= 31;
        matYouSwitch.setText(supportsMonet
            ? tr("Tema dinámico Material You (Android 12+)", "Material You dynamic theme (Android 12+)")
            : tr("Material You (requiere Android 12+)", "Material You (requires Android 12+)"));
        matYouSwitch.setTextColor(Color.parseColor("#C9D1D9"));
        matYouSwitch.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        matYouSwitch.setPadding(0, dp(8), 0, 0);
        matYouSwitch.setEnabled(supportsMonet);
        matYouSwitch.setChecked(supportsMonet && mSettings.isMaterialYouEnabled());
        matYouSwitch.setOnCheckedChangeListener((btn, isChecked) -> {
            mSettings.setMaterialYouEnabled(isChecked);
            applyMaterialYouTheme();
        });
        colorCard.addView(matYouSwitch);

        // =====================================================================
        // TAB 1: TERMINAL (Teclas extra, Pan teclado, Háptica, Sixel)
        // =====================================================================
        final LinearLayout termTab = new LinearLayout(this);
        termTab.setOrientation(LinearLayout.VERTICAL);
        termTab.setVisibility(View.GONE);

        LinearLayout keysCard = makeDialogSectionCard(termTab, tr("BARRA DE TECLAS EXTRA", "EXTRA KEYS BAR"));
        RadioGroup keysGroup = new RadioGroup(this);
        String[] keyModeIds = {
            TerminalSettings.EXTRA_KEYS_FULL,
            TerminalSettings.EXTRA_KEYS_COMPACT,
            TerminalSettings.EXTRA_KEYS_HIDDEN
        };
        String[] keyModeNames = {
            tr("2 filas (Completa)", "2 rows (Full)"),
            tr("1 fila (Compacta)", "1 row (Compact)"),
            tr("Oculta", "Hidden")
        };
        String currentKeysMode = mSettings.getExtraKeysMode();
        for (int i = 0; i < keyModeIds.length; i++) {
            final String modeId = keyModeIds[i];
            RadioButton rb = new RadioButton(this);
            rb.setText(keyModeNames[i]);
            rb.setTextColor(Color.parseColor("#E6EDF3"));
            rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            rb.setId(View.generateViewId());
            keysGroup.addView(rb);
            if (modeId.equals(currentKeysMode)) rb.setChecked(true);
            rb.setOnClickListener(v -> {
                mSettings.setExtraKeysMode(modeId);
                applyExtraKeysMode(modeId, true);
            });
        }
        keysCard.addView(keysGroup);

        final Button editKeysBtn = makeOutlinedActionButton(
            tr("Editor visual y presets de teclas extra", "Visual extra keys editor & presets"), "#E6EDF3", null);
        LinearLayout.LayoutParams editKeysLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        editKeysLp.topMargin = dp(6);
        keysCard.addView(editKeysBtn, editKeysLp);

        LinearLayout behavCard = makeDialogSectionCard(termTab, tr("TECLADO Y COMPORTAMIENTO", "KEYBOARD & BEHAVIOR"));
        final Switch panSwitch = new Switch(this);
        panSwitch.setText(tr("Evitar rebobinado al abrir teclado (modo Pan)", "Prevent rewind on keyboard open (Pan mode)"));
        panSwitch.setTextColor(Color.parseColor("#E6EDF3"));
        panSwitch.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        panSwitch.setChecked(mSettings.isSoftKeyboardPanMainScreen());
        panSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            mSettings.setSoftKeyboardPanMainScreen(isChecked);
            mTerminalView.setSoftKeyboardPansMainScreen(isChecked);
            mTerminalView.updateSize();
        });
        behavCard.addView(panSwitch);

        TextView panHint = new TextView(this);
        panHint.setText(tr("Mantiene fijo el tamaño de filas del PTY al abrir/cerrar el teclado virtual.",
            "Keeps PTY row count fixed when opening/closing the soft keyboard."));
        panHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        panHint.setTextColor(Color.parseColor("#8B949E"));
        panHint.setPadding(0, dp(2), 0, dp(10));
        behavCard.addView(panHint);

        Switch hapticSwitch = new Switch(this);
        hapticSwitch.setText(tr("Vibración háptica en teclas extra", "Haptic feedback on extra keys"));
        hapticSwitch.setTextColor(Color.parseColor("#E6EDF3"));
        hapticSwitch.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        hapticSwitch.setChecked(mSettings.isHapticEnabled());
        hapticSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            mSettings.setHapticEnabled(isChecked);
            mExtraKeys.setHapticEnabled(isChecked);
        });
        behavCard.addView(hapticSwitch);

        LinearLayout sixelCard = makeDialogSectionCard(termTab, tr("GRÁFICOS EN TERMINAL", "TERMINAL GRAPHICS"));
        Switch sixelSwitch = new Switch(this);
        sixelSwitch.setText(tr("Gráficos Sixel inline (img2sixel, chafa)", "Inline Sixel graphics (img2sixel, chafa)"));
        sixelSwitch.setTextColor(Color.parseColor("#E6EDF3"));
        sixelSwitch.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        sixelSwitch.setChecked(mSettings.isSixelEnabled());
        sixelSwitch.setOnCheckedChangeListener((btn, isChecked) -> {
            mSettings.setSixelEnabled(isChecked);
            applySixelSettingToAllSessions();
        });
        sixelCard.addView(sixelSwitch);

        final Button testSixelBtn = makeOutlinedActionButton(
            tr("Probar imagen Sixel en terminal", "Test Sixel image in terminal"), "#C9D1D9", null);
        LinearLayout.LayoutParams sxLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sxLp.topMargin = dp(8);
        sixelCard.addView(testSixelBtn, sxLp);

        // =====================================================================
        // TAB 2: SISTEMA (WakeLock, Permisos, Datos/SAF/Backup, Boot, Acerca)
        // =====================================================================
        final LinearLayout sysTab = new LinearLayout(this);
        sysTab.setOrientation(LinearLayout.VERTICAL);
        sysTab.setVisibility(View.GONE);

        LinearLayout powerCard = makeDialogSectionCard(sysTab, tr("SEGUNDO PLANO Y PERMISOS", "BACKGROUND & PERMISSIONS"));
        Switch autoWakeSwitch = new Switch(this);
        autoWakeSwitch.setText(tr("Wake Lock automático (CPU + Wi-Fi)", "Auto Wake Lock (CPU + Wi-Fi)"));
        autoWakeSwitch.setTextColor(Color.parseColor("#E6EDF3"));
        autoWakeSwitch.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        autoWakeSwitch.setChecked(mSettings.isAutoWakeLockEnabled());
        autoWakeSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            mSettings.setAutoWakeLockEnabled(isChecked);
            if (mService != null && !mService.getSessions().isEmpty()) {
                mService.setWakeLockEnabled(isChecked);
                updateWakeLockUi();
            }
        });
        powerCard.addView(autoWakeSwitch);

        final boolean dozeOk = DebianTermService.isIgnoringBatteryOptimizations(this);
        Button batBtn = makeOutlinedActionButton(
            dozeOk ? tr("✓ Batería sin restricciones (Sin Doze)", "✓ Unrestricted battery (No Doze)")
                   : tr("Desactivar optimización de batería (Doze)", "Disable battery optimization (Doze)"),
            dozeOk ? "#3FB950" : "#E3B341",
            v -> requestIgnoreBatteryOptimizations()
        );
        batBtn.setEnabled(!dozeOk);
        LinearLayout.LayoutParams batSettingsLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        batSettingsLp.topMargin = dp(8);
        powerCard.addView(batBtn, batSettingsLp);

        if (!DebianTermService.areNotificationsEnabled(this)) {
            Button notifBtn = makeOutlinedActionButton(
                tr("Activar notificaciones (Android 13+)", "Enable notifications (Android 13+)"),
                "#79C0FF",
                v -> requestNotificationsPermissionIfNeeded(true)
            );
            LinearLayout.LayoutParams notifSettingsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            notifSettingsLp.topMargin = dp(6);
            powerCard.addView(notifBtn, notifSettingsLp);
        }

        final boolean storageOk = ProotManager.hasSharedStorageAccess(this);
        Button storageBtn = makeOutlinedActionButton(
            storageOk ? tr("✓ Almacenamiento (/sdcard) concedido", "✓ Storage (/sdcard) granted")
                      : tr("Configurar almacenamiento (setup-storage)", "Setup shared storage (setup-storage)"),
            storageOk ? "#3FB950" : "#79C0FF",
            v -> runSetupStorageFlow()
        );
        LinearLayout.LayoutParams storSettingsLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        storSettingsLp.topMargin = dp(6);
        powerCard.addView(storageBtn, storSettingsLp);

        if (Build.VERSION.SDK_INT >= PhantomProcessManager.MIN_AFFECTED_API) {
            boolean phantomOk = mLastReport.phantomStatus != null && mLastReport.phantomStatus.knownMitigated;
            Button phantomBtn = makeOutlinedActionButton(
                phantomOk ? tr("✓ Phantom Process Killer mitigado", "✓ Phantom Process Killer mitigated")
                          : tr("Corregir Phantom Killer (signal 9)", "Fix Phantom Killer (signal 9)"),
                phantomOk ? "#3FB950" : "#E3B341",
                v -> showPhantomKillerDialog()
            );
            LinearLayout.LayoutParams phLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            phLp.topMargin = dp(6);
            powerCard.addView(phantomBtn, phLp);
        }

        LinearLayout dataCard = makeDialogSectionCard(sysTab, tr("DATOS Y ARRANQUE", "DATA & STARTUP"));
        Button safBtn = makeOutlinedActionButton(
            tr("Abrir /root en Gestor de Archivos (SAF)", "Open /root in File Manager (SAF)"),
            "#E6EDF3",
            v -> openDocumentsProvider()
        );
        dataCard.addView(safBtn, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final Button backupBtn = makeOutlinedActionButton(
            tr("Respaldo y restauración (.tar.gz)", "Backup & restore (.tar.gz)"), "#E6EDF3", null);
        LinearLayout.LayoutParams bakLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bakLp.topMargin = dp(6);
        dataCard.addView(backupBtn, bakLp);

        final boolean bootActive = mSettings.isBootAutostartEnabled();
        final Button bootBtn = makeOutlinedActionButton(
            bootActive ? tr("● Autoarranque al iniciar: ACTIVO", "● Boot autostart: ACTIVE")
                       : tr("Configurar autoarranque al iniciar", "Configure boot autostart"),
            bootActive ? "#3FB950" : "#C9D1D9",
            null
        );
        LinearLayout.LayoutParams btLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        btLp.topMargin = dp(6);
        dataCard.addView(bootBtn, btLp);

        final Button diagBtn = makeOutlinedActionButton(
            tr("Diagnóstico del sistema", "System diagnostics"), "#79C0FF", null);
        LinearLayout.LayoutParams dgLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dgLp.topMargin = dp(6);
        dataCard.addView(diagBtn, dgLp);

        final Button aboutBtn = makeOutlinedActionButton(
            tr("Acerca de DebianTerm", "About DebianTerm"), "#8B949E", null);
        LinearLayout.LayoutParams abLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        abLp.topMargin = dp(6);
        dataCard.addView(aboutBtn, abLp);

        tabBodyHost.addView(appearTab);
        tabBodyHost.addView(termTab);
        tabBodyHost.addView(sysTab);
        scroll.addView(tabBodyHost);
        outer.addView(scroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final LinearLayout[] tabViews = { appearTab, termTab, sysTab };
        final Runnable[] selectTab = new Runnable[3];
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            selectTab[i] = () -> {
                for (int j = 0; j < 3; j++) {
                    boolean active = (j == idx);
                    tabViews[j].setVisibility(active ? View.VISIBLE : View.GONE);
                    tabBtns[j].setBackground(active ? makeRoundedBg("#21262D", "#388BFD", 7) : makePillBg("#00000000"));
                    tabBtns[j].setTextColor(active ? Color.parseColor("#E6EDF3") : Color.parseColor("#8B949E"));
                }
                scroll.scrollTo(0, 0);
            };
            tabBtns[i].setOnClickListener(v -> selectTab[idx].run());
        }
        selectTab[0].run();

        final AlertDialog settingsDlg = new AlertDialog.Builder(this)
            .setTitle(tr("Ajustes", "Settings"))
            .setView(outer)
            .setPositiveButton(tr("Listo", "Done"), null)
            .create();
        settingsDlgHolder[0] = settingsDlg;

        importFontBtn.setOnClickListener(v -> {
            settingsDlg.dismiss();
            launchCustomFontPicker();
        });
        editKeysBtn.setOnClickListener(v -> {
            settingsDlg.dismiss();
            showExtraKeysEditorDialog();
        });
        backupBtn.setOnClickListener(v -> {
            settingsDlg.dismiss();
            showBackupRestoreDialog();
        });
        testSixelBtn.setOnClickListener(v -> {
            settingsDlg.dismiss();
            testDemoSixelInTerminal();
        });
        bootBtn.setOnClickListener(v -> {
            settingsDlg.dismiss();
            showBootAutostartDialog();
        });
        diagBtn.setOnClickListener(v -> {
            settingsDlg.dismiss();
            showSystemDiagnosticsDialog();
        });
        aboutBtn.setOnClickListener(v -> {
            settingsDlg.dismiss();
            showAboutDialog();
        });

        settingsDlg.show();
    }

    private void applyColorScheme(String schemeId) {
        Properties props = TerminalSettings.getColorProperties(schemeId);
        TerminalColors.COLOR_SCHEME.updateWith(props);
        if (mService != null) {
            for (TerminalSession s : mService.getSessions()) {
                TerminalEmulator em = s.getEmulator();
                if (em != null) {
                    em.resetColorsFromScheme();
                }
            }
        }
        int bgColor = TerminalSettings.getBackgroundColorInt(schemeId);
        mTerminalView.setBackgroundColor(bgColor);
        mTerminalView.invalidate();
        mExtraKeys.applyTheme(TerminalSettings.isLightScheme(schemeId));
        applyMaterialYouTheme();
    }

    private void applyExtraKeysMode(String mode, boolean notifyGeometry) {
        mExtraKeys.setMode(mode);
        boolean hidden = TerminalSettings.EXTRA_KEYS_HIDDEN.equals(mode);
        if (mBottomExtraRow != null) {
            mBottomExtraRow.setVisibility((!hidden && !mTextInputMode) ? View.VISIBLE : View.GONE);
        }
        if (mTextInputBar != null) {
            mTextInputBar.setVisibility((!hidden && mTextInputMode) ? View.VISIBLE : View.GONE);
        }
        if (notifyGeometry && mTerminalView != null) {
            mTerminalView.onToolbarGeometryChanged();
            mTerminalView.post(() -> mTerminalView.updateSize());
        }
    }

    // -------------------------------------------------------------------------
    // Phase 1 UX: Terminal Search, Gboard Text Input, Snippets & Phantom Killer
    // -------------------------------------------------------------------------

    private LinearLayout buildSearchBarView() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(Color.parseColor("#161B22"));
        bar.setPadding(dp(6), dp(4), dp(6), dp(4));

        mSearchInput = new EditText(this);
        mSearchInput.setHint(tr("Buscar en terminal...", "Search in terminal..."));
        mSearchInput.setHintTextColor(Color.parseColor("#8B949E"));
        mSearchInput.setTextColor(Color.parseColor("#E6EDF3"));
        mSearchInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        mSearchInput.setSingleLine(true);
        mSearchInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        mSearchInput.setBackground(makeRoundedBg("#0D1117", "#30363D", 6));
        mSearchInput.setPadding(dp(8), dp(5), dp(8), dp(5));
        mSearchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                performTerminalSearch(false);
            }
        });
        mSearchInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH
                || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER && event.getAction() == KeyEvent.ACTION_DOWN)) {
                navigateSearchMatch(-1);
                return true;
            }
            return false;
        });
        bar.addView(mSearchInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        mSearchCountTv = new TextView(this);
        mSearchCountTv.setText("0/0");
        mSearchCountTv.setTextColor(Color.parseColor("#8B949E"));
        mSearchCountTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        mSearchCountTv.setTypeface(Typeface.MONOSPACE);
        mSearchCountTv.setPadding(dp(6), 0, dp(4), 0);
        bar.addView(mSearchCountTv);

        mSearchCaseBtn = makeSearchBarBtn("Aa", "#21262D", v -> {
            mSearchCaseSensitive = !mSearchCaseSensitive;
            mSearchCaseBtn.setBackground(makePillBg(mSearchCaseSensitive ? "#1F6FEB" : "#21262D"));
            performTerminalSearch(false);
        });
        bar.addView(mSearchCaseBtn);
        bar.addView(makeSearchBarBtn("▲", "#21262D", v -> navigateSearchMatch(-1)));
        bar.addView(makeSearchBarBtn("▼", "#21262D", v -> navigateSearchMatch(1)));
        bar.addView(makeSearchBarBtn("📋", "#21262D", v -> copyCurrentSearchLine()));
        bar.addView(makeSearchBarBtn("✕", "#30363D", v -> hideSearchBar()));
        return bar;
    }

    private TextView makeSearchBarBtn(String label, String bgHex, View.OnClickListener listener) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(7), dp(5), dp(7), dp(5));
        tv.setBackground(makePillBg(bgHex));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(2), 0, dp(2), 0);
        tv.setLayoutParams(lp);
        tv.setOnClickListener(listener);
        return tv;
    }

    private boolean isSearchBarVisible() {
        return mSearchBar != null && mSearchBar.getVisibility() == View.VISIBLE;
    }

    private void toggleSearchBar() {
        if (isSearchBarVisible()) {
            hideSearchBar();
        } else {
            showSearchBar();
        }
    }

    private void showSearchBar() {
        if (mSearchBar == null) return;
        mSearchBar.setVisibility(View.VISIBLE);
        if (mTerminalView != null) {
            mTerminalView.post(() -> mTerminalView.updateSize());
        }
        if (mSearchInput != null) {
            mSearchInput.requestFocus();
            mSearchInput.selectAll();
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showSoftInput(mSearchInput, 0);
            }
            performTerminalSearch(true);
        }
    }

    private void hideSearchBar() {
        if (mSearchBar != null) {
            mSearchBar.setVisibility(View.GONE);
        }
        mSearchMatches = Collections.emptyList();
        mSearchMatchIndex = -1;
        if (mSearchCountTv != null) {
            mSearchCountTv.setText("0/0");
        }
        if (mTerminalView != null) {
            mTerminalView.clearSearchHighlight();
            mTerminalView.post(() -> mTerminalView.updateSize());
            mTerminalView.requestFocus();
        }
    }

    private void performTerminalSearch(boolean jumpToLatest) {
        if (mSearchInput == null || mTerminalView == null) return;
        String query = mSearchInput.getText() != null ? mSearchInput.getText().toString() : "";
        TerminalEmulator em = (mCurrentSession != null) ? mCurrentSession.getEmulator() : null;
        if (query.isEmpty() || em == null) {
            mSearchMatches = Collections.emptyList();
            mSearchMatchIndex = -1;
            if (mSearchCountTv != null) mSearchCountTv.setText("0/0");
            mTerminalView.clearSearchHighlight();
            return;
        }
        mSearchMatches = TerminalSearch.search(em, query, mSearchCaseSensitive);
        if (mSearchMatches.isEmpty()) {
            mSearchMatchIndex = -1;
            if (mSearchCountTv != null) mSearchCountTv.setText("0/0");
            mTerminalView.clearSearchHighlight();
            return;
        }
        mSearchMatchIndex = jumpToLatest || mSearchMatchIndex < 0 || mSearchMatchIndex >= mSearchMatches.size()
            ? (mSearchMatches.size() - 1)
            : mSearchMatchIndex;
        applyCurrentSearchMatch();
    }

    private void navigateSearchMatch(int delta) {
        if (mSearchMatches.isEmpty()) {
            performTerminalSearch(true);
            return;
        }
        int total = mSearchMatches.size();
        mSearchMatchIndex = (mSearchMatchIndex + delta + total) % total;
        applyCurrentSearchMatch();
    }

    private void applyCurrentSearchMatch() {
        if (mSearchMatches.isEmpty() || mSearchMatchIndex < 0 || mSearchMatchIndex >= mSearchMatches.size()) return;
        TerminalSearch.Match m = mSearchMatches.get(mSearchMatchIndex);
        if (mSearchCountTv != null) {
            mSearchCountTv.setText((mSearchMatchIndex + 1) + "/" + mSearchMatches.size());
        }
        if (mTerminalView != null) {
            mTerminalView.setSearchHighlight(m.absoluteRow, m.startCol, m.endCol);
            mTerminalView.scrollToAbsoluteRow(m.absoluteRow);
        }
    }

    private void copyCurrentSearchLine() {
        if (mSearchMatches.isEmpty() || mSearchMatchIndex < 0 || mSearchMatchIndex >= mSearchMatches.size()) {
            Toast.makeText(this, tr("No hay coincidencia seleccionada.", "No match selected."), Toast.LENGTH_SHORT).show();
            return;
        }
        TerminalSearch.Match m = mSearchMatches.get(mSearchMatchIndex);
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            String cleanLine = com.termux.view.textselection.TextSelectionCursorController.cleanSelectedText(
                m.lineText, m.lineText, 0, 0, 0);
            cm.setPrimaryClip(ClipData.newPlainText("DebianTerm Search", cleanLine));
            Toast.makeText(this, tr("Línea copiada al portapapeles.", "Line copied to clipboard."), Toast.LENGTH_SHORT).show();
        }
    }

    private LinearLayout buildTextInputBarView() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(Color.parseColor("#161B22"));
        bar.setPadding(dp(4), dp(4), dp(4), dp(4));

        TextView backBtn = makeSearchBarBtn(tr("⌨ Teclas", "⌨ Keys"), "#21262D", v -> setTextInputMode(false));
        bar.addView(backBtn);

        mTextInputEdit = new EditText(this);
        mTextInputEdit.setHint(tr("Escribe o dicta comando (Gboard)...", "Type or dictate command (Gboard)..."));
        mTextInputEdit.setHintTextColor(Color.parseColor("#8B949E"));
        mTextInputEdit.setTextColor(Color.parseColor("#E6EDF3"));
        mTextInputEdit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        mTextInputEdit.setSingleLine(true);
        mTextInputEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_AUTO_CORRECT);
        mTextInputEdit.setImeOptions(EditorInfo.IME_ACTION_SEND);
        mTextInputEdit.setBackground(makeRoundedBg("#0D1117", "#30363D", 6));
        mTextInputEdit.setPadding(dp(8), dp(6), dp(8), dp(6));
        mTextInputEdit.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND
                || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER && event.getAction() == KeyEvent.ACTION_DOWN)) {
                sendTextInputToSession(true);
                return true;
            }
            return false;
        });
        bar.addView(mTextInputEdit, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView sendBtn = makeSearchBarBtn(tr("↵ Enviar", "↵ Send"), "#238636", v -> sendTextInputToSession(true));
        sendBtn.setOnLongClickListener(v -> {
            sendTextInputToSession(false);
            return true;
        });
        bar.addView(sendBtn);
        return bar;
    }

    private boolean isTextInputVisible() {
        return mTextInputMode && mTextInputBar != null && mTextInputBar.getVisibility() == View.VISIBLE;
    }

    private void setTextInputMode(boolean enabled) {
        mTextInputMode = enabled;
        boolean hidden = TerminalSettings.EXTRA_KEYS_HIDDEN.equals(mSettings.getExtraKeysMode());
        if (enabled && mBottomExtraRow != null && mBottomExtraRow.getHeight() > 0) {
            mLastExtraRowHeightPx = mBottomExtraRow.getHeight();
        }
        if (mBottomExtraRow != null) {
            mBottomExtraRow.setVisibility((!enabled && !hidden) ? View.VISIBLE : View.GONE);
        }
        if (mTextInputBar != null) {
            if (enabled && mLastExtraRowHeightPx > 0) {
                mTextInputBar.setMinimumHeight(mLastExtraRowHeightPx);
            }
            mTextInputBar.setVisibility(enabled ? View.VISIBLE : View.GONE);
        }
        if (mTerminalView != null) {
            mTerminalView.post(() -> mTerminalView.updateSize());
        }
        if (enabled && mTextInputEdit != null) {
            mTextInputEdit.requestFocus();
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showSoftInput(mTextInputEdit, 0);
            }
        } else if (mTerminalView != null) {
            mTerminalView.requestFocus();
        }
    }

    private void sendTextInputToSession(boolean executeEnter) {
        if (mCurrentSession == null || mTextInputEdit == null) return;
        String text = mTextInputEdit.getText() != null ? mTextInputEdit.getText().toString() : "";
        if (text.isEmpty() && !executeEnter) return;
        if (!text.isEmpty()) {
            mCurrentSession.write(text);
        }
        if (executeEnter) {
            mCurrentSession.write("\r");
        }
        mTextInputEdit.setText("");
    }

    private void showSnippetsDialog() {
        final List<SnippetManager.Snippet> snippets = new ArrayList<>(mSettings.getSnippets());

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(12), dp(16), dp(8));

        TextView hint = new TextView(this);
        hint.setText(tr("Toca un comando para enviarlo a la terminal activa:", "Tap a command to send it to the active terminal:"));
        hint.setTextColor(Color.parseColor("#8B949E"));
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        hint.setPadding(0, 0, 0, dp(8));
        root.addView(hint);

        LinearLayout listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(listContainer);
        root.addView(scroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(290)));

        final AlertDialog dlg = new AlertDialog.Builder(this)
            .setTitle(tr("⚡ Snippets / Comandos rápidos", "⚡ Snippets / Quick commands"))
            .setView(root)
            .setPositiveButton(tr("+ Nuevo snippet", "+ New snippet"), null)
            .setNeutralButton(tr("Restaurar", "Reset"), null)
            .setNegativeButton(tr("Cerrar", "Close"), null)
            .create();

        final Runnable rebuildRows = new Runnable() {
            @Override
            public void run() {
                listContainer.removeAllViews();
                if (snippets.isEmpty()) {
                    TextView emptyTv = new TextView(MainActivity.this);
                    emptyTv.setText(tr("No hay snippets guardados. Pulsa '+ Nuevo snippet'.", "No saved snippets. Tap '+ New snippet'."));
                    emptyTv.setTextColor(Color.parseColor("#8B949E"));
                    emptyTv.setPadding(dp(4), dp(12), dp(4), dp(12));
                    listContainer.addView(emptyTv);
                    return;
                }
                for (int i = 0; i < snippets.size(); i++) {
                    final int idx = i;
                    final SnippetManager.Snippet sn = snippets.get(i);

                    LinearLayout row = new LinearLayout(MainActivity.this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setBackground(makeRoundedBg("#161B22", "#30363D", 6));
                    row.setPadding(dp(10), dp(8), dp(6), dp(8));
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    rlp.setMargins(0, 0, 0, dp(6));
                    row.setLayoutParams(rlp);

                    LinearLayout textCol = new LinearLayout(MainActivity.this);
                    textCol.setOrientation(LinearLayout.VERTICAL);
                    TextView titleTv = new TextView(MainActivity.this);
                    titleTv.setText(sn.title + (sn.autoExecute ? " ↵" : ""));
                    titleTv.setTextColor(Color.parseColor("#E6EDF3"));
                    titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
                    titleTv.setTypeface(Typeface.DEFAULT_BOLD);
                    textCol.addView(titleTv);

                    TextView cmdTv = new TextView(MainActivity.this);
                    cmdTv.setText(sn.command);
                    cmdTv.setTextColor(Color.parseColor("#8B949E"));
                    cmdTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                    cmdTv.setTypeface(Typeface.MONOSPACE);
                    cmdTv.setSingleLine(true);
                    cmdTv.setEllipsize(TextUtils.TruncateAt.END);
                    textCol.addView(cmdTv);

                    row.addView(textCol, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                    TextView editBtn = makeSearchBarBtn("✎", "#21262D", v -> {
                        dlg.dismiss();
                        showEditSnippetDialog(snippets, idx);
                    });
                    row.addView(editBtn);

                    TextView delBtn = makeSearchBarBtn("✕", "#30363D", v -> {
                        snippets.remove(idx);
                        mSettings.saveSnippets(snippets);
                        this.run();
                    });
                    row.addView(delBtn);

                    row.setOnClickListener(v -> {
                        dlg.dismiss();
                        if (mCurrentSession == null) {
                            Toast.makeText(MainActivity.this,
                                tr("Abre una terminal primero para ejecutar el snippet.", "Open a terminal first to run the snippet."), Toast.LENGTH_SHORT).show();
                            return;
                        }
                        showTerminalView();
                        mCurrentSession.write(sn.command + (sn.autoExecute ? "\r" : ""));
                        if (mTerminalView != null) {
                            mTerminalView.requestFocus();
                        }
                    });

                    listContainer.addView(row);
                }
            }
        };

        rebuildRows.run();

        dlg.setOnShowListener(d -> {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                dlg.dismiss();
                showEditSnippetDialog(snippets, -1);
            });
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
                snippets.clear();
                snippets.addAll(SnippetManager.getDefaultSnippets());
                mSettings.saveSnippets(snippets);
                rebuildRows.run();
                Toast.makeText(MainActivity.this, tr("Snippets restaurados.", "Snippets reset to defaults."), Toast.LENGTH_SHORT).show();
            });
        });

        dlg.show();
    }

    private void showEditSnippetDialog(final List<SnippetManager.Snippet> allSnippets, final int editIndex) {
        final boolean isEdit = editIndex >= 0 && editIndex < allSnippets.size();
        final SnippetManager.Snippet existing = isEdit ? allSnippets.get(editIndex) : null;

        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(18), dp(14), dp(18), dp(8));

        final EditText titleEt = new EditText(this);
        titleEt.setHint(tr("Nombre del snippet (ej. Reiniciar nginx)", "Snippet name (e.g. Restart nginx)"));
        titleEt.setSingleLine(true);
        if (existing != null) titleEt.setText(existing.title);
        form.addView(titleEt);

        final EditText cmdEt = new EditText(this);
        cmdEt.setHint(tr("Comando shell (ej. apt update)", "Shell command (e.g. apt update)"));
        cmdEt.setTypeface(Typeface.MONOSPACE);
        if (existing != null) cmdEt.setText(existing.command);
        form.addView(cmdEt);

        final CheckBox autoExecCb = new CheckBox(this);
        autoExecCb.setText(tr("Ejecutar automáticamente (enviar Enter)", "Auto-execute (send Enter)"));
        autoExecCb.setChecked(existing == null || existing.autoExecute);
        form.addView(autoExecCb);

        new AlertDialog.Builder(this)
            .setTitle(isEdit ? tr("Editar snippet", "Edit snippet") : tr("Nuevo snippet", "New snippet"))
            .setView(form)
            .setPositiveButton(tr("Guardar", "Save"), (d, w) -> {
                String t = titleEt.getText().toString().trim();
                String c = cmdEt.getText().toString();
                if (t.isEmpty() && c.trim().isEmpty()) return;
                if (t.isEmpty()) t = c.trim();
                SnippetManager.Snippet updated = new SnippetManager.Snippet(
                    existing != null ? existing.id : null, t, c, autoExecCb.isChecked());
                if (isEdit) {
                    allSnippets.set(editIndex, updated);
                } else {
                    allSnippets.add(updated);
                }
                mSettings.saveSnippets(allSnippets);
                showSnippetsDialog();
            })
            .setNegativeButton(tr("Cancelar", "Cancel"), (d, w) -> showSnippetsDialog())
            .show();
    }

    private void showPhantomKillerDialog() {
        PhantomProcessManager.Status st = mLastReport.phantomStatus;
        String current = st != null ? st.summary : tr("Estado desconocido", "Unknown status");

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18), dp(12), dp(18), dp(8));

        TextView info = new TextView(this);
        info.setText(trf(
            "En Android 12–15, el sistema limita los procesos hijos en segundo plano (por defecto 32) y los cierra abruptamente con 'signal 9'.\n\nEstado actual: %s",
            "On Android 12–15, the system limits background child processes (default 32) and abruptly kills them with 'signal 9'.\n\nCurrent status: %s",
            current));
        info.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        content.addView(info);

        TextView adbLabel = new TextView(this);
        adbLabel.setText(tr("\nComandos ADB (para equipos Sin Root):", "\nADB commands (for non-root devices):"));
        adbLabel.setTypeface(Typeface.DEFAULT_BOLD);
        adbLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        content.addView(adbLabel);

        TextView adbBox = new TextView(this);
        adbBox.setText(PhantomProcessManager.getAdbFixCommands());
        adbBox.setTypeface(Typeface.MONOSPACE);
        adbBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        adbBox.setTextColor(Color.parseColor("#C9D1D9"));
        adbBox.setBackgroundColor(Color.parseColor("#0D1117"));
        adbBox.setPadding(dp(8), dp(8), dp(8), dp(8));
        content.addView(adbBox);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);

        AlertDialog.Builder b = new AlertDialog.Builder(this)
            .setTitle("🛡 Phantom Process Killer (Android 12+)")
            .setView(scroll)
            .setNeutralButton(tr("Opciones desarrollador", "Developer options"), (d, w) -> {
                Toast.makeText(this,
                    tr("Activa 'Desactivar restricciones de procesos secundarios' si aparece en Opciones de desarrollador.",
                       "Enable 'Disable child process restrictions' if shown in Developer options."),
                    Toast.LENGTH_LONG).show();
                try {
                    startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
                } catch (ActivityNotFoundException | SecurityException e) {
                    try {
                        startActivity(new Intent(Settings.ACTION_SETTINGS));
                    } catch (ActivityNotFoundException ignored) {
                    }
                }
            })
            .setNegativeButton(tr("Cerrar", "Close"), null);

        if (mLastReport.hasRoot) {
            b.setPositiveButton(tr("Corregir con Root", "Fix with Root"), (d, w) -> {
                mBgExecutor.execute(() -> {
                    ChrootManager.ExecResult res = PhantomProcessManager.applyRootFix();
                    final SystemRequirements.Report fresh = SystemRequirements.runCheck(MainActivity.this, mSettings);
                    runOnUiThread(() -> {
                        mLastReport = fresh;
                        renderDashboardReport(fresh);
                        boolean ok = res.stdout != null && res.stdout.contains("PHANTOM_FIX_OK");
                        Toast.makeText(MainActivity.this,
                            ok ? tr("✓ Phantom Process Killer desactivado / límite elevado con root.", "✓ Phantom Process Killer disabled / limit raised with root.")
                               : tr("Aviso aplicando fix: ", "Warning applying fix: ") + res.stderr,
                            Toast.LENGTH_LONG).show();
                    });
                });
            });
        } else {
            b.setPositiveButton(tr("Copiar comandos ADB", "Copy ADB commands"), (d, w) -> {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("ADB Phantom Fix", PhantomProcessManager.getAdbFixCommands()));
                    Toast.makeText(MainActivity.this, tr("Comandos ADB copiados al portapapeles.", "ADB commands copied to clipboard."), Toast.LENGTH_SHORT).show();
                }
            });
        }
        b.show();
    }

    // -------------------------------------------------------------------------
    // Phase 2: Fonts, Material You, Extra Keys Visual Editor, SAF & Backups
    // -------------------------------------------------------------------------

    private void applyTerminalFont() {
        if (mTerminalView == null || mSettings == null) return;
        String fontId = mSettings.getFontId();
        Typeface tf = Typeface.MONOSPACE;
        if (TerminalSettings.FONT_CUSTOM.equals(fontId)) {
            File custom = new File(getFilesDir(), CUSTOM_FONT_FILE_NAME);
            if (custom.isFile() && custom.length() > 0) {
                try {
                    Typeface loaded = Typeface.createFromFile(custom);
                    if (loaded != null) {
                        tf = loaded;
                    }
                } catch (Throwable ignored) {
                }
            }
        } else if (TerminalSettings.FONT_NERD_MESLO.equals(fontId)) {
            try {
                Typeface loaded = Typeface.createFromAsset(getAssets(), "fonts/MesloLGS_NF_Regular.ttf");
                if (loaded != null) {
                    tf = loaded;
                }
            } catch (Throwable ignored) {
            }
        }
        mTerminalView.setTypeface(tf);
        mTerminalView.invalidate();
    }

    private void launchCustomFontPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        try {
            startActivityForResult(intent, REQ_PICK_FONT);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, tr("No se encontró selector de archivos en Android.", "No Android file picker found."), Toast.LENGTH_LONG).show();
        }
    }

    private void launchBackupFilePicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        try {
            startActivityForResult(intent, REQ_PICK_BACKUP);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, tr("No se encontró selector de archivos en Android.", "No Android file picker found."), Toast.LENGTH_LONG).show();
        }
    }

    private void handleCustomFontPicked(final Uri uri) {
        mBgExecutor.execute(() -> {
            final int maxBytes = 20 * 1024 * 1024;
            File tmp = new File(getFilesDir(), CUSTOM_FONT_FILE_NAME + ".tmp");
            File dst = new File(getFilesDir(), CUSTOM_FONT_FILE_NAME);
            try (InputStream is = getContentResolver().openInputStream(uri)) {
                if (is == null) {
                    throw new IOException(tr("No se pudo abrir el archivo de fuente.", "Could not open font file."));
                }
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int total = 0;
                int n;
                while ((n = is.read(buf)) != -1) {
                    total += n;
                    if (total > maxBytes) {
                        throw new IOException(tr("La fuente supera el límite máximo de 20 MB.", "Font exceeds the 20 MB maximum limit."));
                    }
                    baos.write(buf, 0, n);
                }
                byte[] bytes = baos.toByteArray();
                if (!isValidFontMagic(bytes)) {
                    throw new IOException(tr("El archivo no es una fuente .ttf u .otf válida.", "File is not a valid .ttf or .otf font."));
                }
                try (FileOutputStream fos = new FileOutputStream(tmp)) {
                    fos.write(bytes);
                }
                if (dst.exists() && !dst.delete()) {
                    throw new IOException(tr("No se pudo actualizar custom_font.ttf", "Could not update custom_font.ttf"));
                }
                if (!tmp.renameTo(dst)) {
                    throw new IOException(tr("No se pudo guardar custom_font.ttf", "Could not save custom_font.ttf"));
                }
                Typeface.createFromFile(dst);
                runOnUiThread(() -> {
                    mSettings.setFontId(TerminalSettings.FONT_CUSTOM);
                    applyTerminalFont();
                    Toast.makeText(MainActivity.this, tr("✓ Fuente personalizada aplicada.", "✓ Custom font applied."), Toast.LENGTH_SHORT).show();
                });
            } catch (Throwable t) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                runOnUiThread(() -> Toast.makeText(
                    MainActivity.this, tr("Error importando fuente: ", "Error importing font: ") + t.getMessage(), Toast.LENGTH_LONG).show());
            }
        });
    }

    private static boolean isValidFontMagic(byte[] b) {
        if (b == null || b.length < 4) return false;
        // TrueType 00 01 00 00 | 'OTTO' | 'true' | 'ttcf'
        return (b[0] == 0x00 && b[1] == 0x01 && b[2] == 0x00 && b[3] == 0x00)
            || (b[0] == 'O' && b[1] == 'T' && b[2] == 'T' && b[3] == 'O')
            || (b[0] == 't' && b[1] == 'r' && b[2] == 'u' && b[3] == 'e')
            || (b[0] == 't' && b[1] == 't' && b[2] == 'c' && b[3] == 'f');
    }

    private int resolveAndroidColor(String resName, int fallback) {
        try {
            int resId = getResources().getIdentifier(resName, "color", "android");
            if (resId != 0) {
                return getResources().getColor(resId, getTheme());
            }
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    private void applyMaterialYouTheme() {
        boolean light = TerminalSettings.isLightScheme(mSettings.getColorSchemeId());
        boolean enabled = mSettings.isMaterialYouEnabled() && Build.VERSION.SDK_INT >= 31;

        int defaultDarkChrome = Color.parseColor("#161B22");
        int defaultAccent = Color.parseColor("#D70A53");
        int chromeColor = defaultDarkChrome;
        int accent = defaultAccent;
        int extraSurface = light ? Color.parseColor("#EEE8D5") : defaultDarkChrome;

        if (enabled) {
            chromeColor = resolveAndroidColor("system_neutral1_900", defaultDarkChrome);
            int pickedAccent = resolveAndroidColor("system_accent1_500",
                resolveAndroidColor("system_accent1_600", defaultAccent));
            if (Color.luminance(pickedAccent) > 0.45f) {
                pickedAccent = resolveAndroidColor("system_accent1_600", pickedAccent);
            }
            accent = pickedAccent;
            if (!light) {
                extraSurface = chromeColor;
            }
        }

        mActiveAccentColor = accent;
        if (mTopBar != null) mTopBar.setBackgroundColor(chromeColor);
        if (mSearchBar != null) mSearchBar.setBackgroundColor(chromeColor);
        if (mTextInputBar != null) mTextInputBar.setBackgroundColor(chromeColor);
        if (mBottomExtraRow != null) mBottomExtraRow.setBackgroundColor(extraSurface);
        if (mExtraKeys != null) {
            mExtraKeys.setBarSurfaceColor(extraSurface);
            mExtraKeys.setAccentColor(accent);
        }
        refreshDrawerSessions();
    }

    private void showExtraKeysEditorDialog() {
        String currentSpec = mSettings.getCustomExtraKeysSpec();
        String[] existingLines = currentSpec.split("\\r?\\n");
        String initRow1 = existingLines.length >= 1 ? existingLines[0].trim() : "";
        String initRow2 = existingLines.length >= 2 ? existingLines[1].trim() : "";

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(12), dp(16), dp(8));

        TextView presetLbl = new TextView(this);
        presetLbl.setText(tr("Presets rápidos:", "Quick presets:"));
        presetLbl.setTypeface(Typeface.DEFAULT_BOLD);
        presetLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        content.addView(presetLbl);

        LinearLayout presetRow = new LinearLayout(this);
        presetRow.setOrientation(LinearLayout.HORIZONTAL);
        presetRow.setPadding(0, dp(4), 0, dp(10));

        final EditText row1Et = new EditText(this);
        final EditText row2Et = new EditText(this);
        final TextView previewTv = new TextView(this);

        TextView pStd = makeSearchBarBtn(tr("Estándar", "Standard"), "#21262D", v -> {
            String[] lines = ExtraKeysBarView.PRESET_STANDARD.split("\\r?\\n");
            row1Et.setText(lines[0]);
            row2Et.setText(lines.length > 1 ? lines[1] : "");
        });
        TextView pProg = makeSearchBarBtn(tr("Programación", "Programming"), "#1F6FEB", v -> {
            String[] lines = ExtraKeysBarView.PRESET_PROGRAMMING.split("\\r?\\n");
            row1Et.setText(lines[0]);
            row2Et.setText(lines.length > 1 ? lines[1] : "");
        });
        TextView pVim = makeSearchBarBtn("Tmux / Vim", "#238636", v -> {
            String[] lines = ExtraKeysBarView.PRESET_TMUX_VIM.split("\\r?\\n");
            row1Et.setText(lines[0]);
            row2Et.setText(lines.length > 1 ? lines[1] : "");
        });
        presetRow.addView(pStd);
        presetRow.addView(pProg);
        presetRow.addView(pVim);
        content.addView(presetRow);

        TextView r1Lbl = new TextView(this);
        r1Lbl.setText(tr("Fila 1 (separa teclas con coma o espacio; usa KEY:ALT para pulsación larga):",
            "Row 1 (separate keys with comma or space; use KEY:ALT for long-press):"));
        r1Lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        r1Lbl.setTextColor(Color.parseColor("#8B949E"));
        content.addView(r1Lbl);

        row1Et.setText(initRow1);
        row1Et.setTypeface(Typeface.MONOSPACE);
        row1Et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        row1Et.setSingleLine(true);
        content.addView(row1Et);

        TextView r2Lbl = new TextView(this);
        r2Lbl.setText(tr("Fila 2 (opcional):", "Row 2 (optional):"));
        r2Lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        r2Lbl.setTextColor(Color.parseColor("#8B949E"));
        r2Lbl.setPadding(0, dp(6), 0, 0);
        content.addView(r2Lbl);

        row2Et.setText(initRow2);
        row2Et.setTypeface(Typeface.MONOSPACE);
        row2Et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        row2Et.setSingleLine(true);
        content.addView(row2Et);

        previewTv.setTypeface(Typeface.MONOSPACE);
        previewTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        previewTv.setTextColor(Color.parseColor("#3FB950"));
        previewTv.setPadding(0, dp(4), 0, dp(8));
        content.addView(previewTv);

        Runnable updatePreview = () -> {
            String combined = row1Et.getText().toString().trim() + "\n" + row2Et.getText().toString().trim();
            List<List<ExtraKeysBarView.KeySpec>> parsed = ExtraKeysBarView.parseCustomSpec(combined);
            StringBuilder sb = new StringBuilder(tr("Vista previa: ", "Preview: "));
            for (int r = 0; r < parsed.size(); r++) {
                if (r > 0) sb.append(" | ");
                sb.append(tr("F", "R")).append(r + 1).append(": ");
                List<ExtraKeysBarView.KeySpec> keys = parsed.get(r);
                for (int c = 0; c < keys.size(); c++) {
                    if (c > 0) sb.append(' ');
                    ExtraKeysBarView.KeySpec k = keys.get(c);
                    sb.append(k.altLabel != null ? (k.label + "·" + k.altLabel) : k.label);
                }
            }
            previewTv.setText(sb.toString());
        };
        updatePreview.run();

        TextWatcher watcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                updatePreview.run();
            }
        };
        row1Et.addTextChangedListener(watcher);
        row2Et.addTextChangedListener(watcher);

        TextView chipLbl = new TextView(this);
        chipLbl.setText(tr("Toca para añadir tecla a la fila activa:", "Tap to append key to active row:"));
        chipLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        chipLbl.setTypeface(Typeface.DEFAULT_BOLD);
        chipLbl.setPadding(0, dp(4), 0, dp(4));
        content.addView(chipLbl);

        final EditText[] activeTarget = { row1Et };
        row1Et.setOnFocusChangeListener((v, hasFocus) -> { if (hasFocus) activeTarget[0] = row1Et; });
        row2Et.setOnFocusChangeListener((v, hasFocus) -> { if (hasFocus) activeTarget[0] = row2Et; });

        String[] tokens = {
            "ESC:~", "/:|", "-:_", "TAB:BACKTAB", "CTRL", "ALT",
            "HOME", "END", "PGUP", "PGDN", "UP", "DOWN",
            "LEFT", "RIGHT", "{:[", "}:]", "(:)", "=:+",
            "$:;", "COLON", "ENTER", "BKSP"
        };
        for (int i = 0; i < tokens.length; i += 6) {
            LinearLayout chipRow = new LinearLayout(this);
            chipRow.setOrientation(LinearLayout.HORIZONTAL);
            chipRow.setPadding(0, dp(2), 0, dp(2));
            for (int j = i; j < Math.min(tokens.length, i + 6); j++) {
                final String tok = tokens[j];
                TextView chip = makeSearchBarBtn(tok, "#21262D", v -> {
                    EditText target = activeTarget[0];
                    String cur = target.getText().toString().trim();
                    target.setText(cur.isEmpty() ? tok : (cur + ", " + tok));
                    target.setSelection(target.getText().length());
                });
                chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
                chipRow.addView(chip);
            }
            content.addView(chipRow);
        }

        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);

        AlertDialog dlg = new AlertDialog.Builder(this)
            .setTitle(tr("⌨ Editor visual de teclas extra", "⌨ Visual extra keys editor"))
            .setView(scroll)
            .setPositiveButton(tr("Guardar y aplicar", "Save & apply"), (d, w) -> {
                String r1 = row1Et.getText().toString().trim();
                String r2 = row2Et.getText().toString().trim();
                String spec = r2.isEmpty() ? r1 : (r1.isEmpty() ? r2 : (r1 + "\n" + r2));
                if (spec.isEmpty()) spec = ExtraKeysBarView.PRESET_STANDARD;
                mSettings.setCustomExtraKeysSpec(spec);
                mSettings.setExtraKeysMode(TerminalSettings.EXTRA_KEYS_FULL);
                mExtraKeys.setCustomSpec(spec);
                applyExtraKeysMode(TerminalSettings.EXTRA_KEYS_FULL, true);
                Toast.makeText(MainActivity.this, tr("✓ Teclas extra actualizadas.", "✓ Extra keys updated."), Toast.LENGTH_SHORT).show();
            })
            .setNeutralButton(tr("Estándar", "Standard"), null)
            .setNegativeButton(tr("Cancelar", "Cancel"), null)
            .create();

        dlg.setOnShowListener(d -> dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
            String[] lines = ExtraKeysBarView.PRESET_STANDARD.split("\\r?\\n");
            row1Et.setText(lines[0]);
            row2Et.setText(lines.length > 1 ? lines[1] : "");
        }));
        dlg.show();
    }

    private void openDocumentsProvider() {
        Uri rootUri = DocumentsContract.buildRootUri(
            DebianDocumentsProvider.AUTHORITY,
            DebianDocumentsProvider.ROOT_ID_HOME
        );
        try {
            Intent viewIntent = new Intent(Intent.ACTION_VIEW, rootUri);
            viewIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            startActivity(viewIntent);
            return;
        } catch (ActivityNotFoundException | SecurityException ignored) {
        }
        try {
            Intent browseIntent = new Intent("android.provider.action.BROWSE", rootUri);
            browseIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            startActivity(browseIntent);
            return;
        } catch (ActivityNotFoundException | SecurityException ignored) {
        }

        new AlertDialog.Builder(this)
            .setTitle("📂 Storage Access Framework (SAF)")
            .setMessage(trf(
                "El proveedor de archivos \"DebianTerm (Home)\" (%s) ya está activo.\n\n"
                    + "Puedes abrir, editar y guardar archivos de /root (Debian Sin Root) directamente sin copiar por /sdcard desde:\n"
                    + "• Material Files (Menú lateral → Añadir almacenamiento → Proveedor externo)\n"
                    + "• Acode / QuickEdit (Abrir archivo / Abrir carpeta → Menú lateral → DebianTerm (Home))\n"
                    + "• La app Archivos de Android",
                "The file provider \"DebianTerm (Home)\" (%s) is already active.\n\n"
                    + "You can open, edit, and save /root files (Rootless Debian) directly without copying through /sdcard from:\n"
                    + "• Material Files (Sidebar → Add storage → External provider)\n"
                    + "• Acode / QuickEdit (Open file / Open folder → Sidebar → DebianTerm (Home))\n"
                    + "• Android Files app",
                DebianDocumentsProvider.AUTHORITY))
            .setPositiveButton(tr("Entendido", "OK"), null)
            .show();
    }

    private void showBackupRestoreDialog() {
        File prootRootfs = ProotManager.getRootfsDir(this);
        File prootHome = new File(prootRootfs, "root");
        final boolean hasProot = prootRootfs.isDirectory() && new File(prootRootfs, "bin/bash").exists();
        final boolean hasProotHome = prootHome.isDirectory();
        final boolean hasRootDebian = mLastReport.hasRoot && mLastReport.rootStatus.rootfsExists;

        File defaultDir = BackupManager.getDefaultBackupDir(this);
        final List<File> archives = BackupManager.listBackupArchives(this);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(12), dp(16), dp(8));

        TextView pathTv = new TextView(this);
        pathTv.setText(tr("Carpeta de respaldos:\n", "Backup folder:\n") + defaultDir.getAbsolutePath());
        pathTv.setTypeface(Typeface.MONOSPACE);
        pathTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        pathTv.setTextColor(Color.parseColor("#C9D1D9"));
        pathTv.setBackgroundColor(Color.parseColor("#0D1117"));
        pathTv.setPadding(dp(10), dp(8), dp(10), dp(8));
        content.addView(pathTv);

        final AlertDialog[] dlgHolder = new AlertDialog[1];

        Button bakHomeBtn = makeActionButton(
            tr("💾 Respaldar Home PRoot + Ajustes (.tar.gz)", "💾 Backup PRoot Home + Settings (.tar.gz)"),
            hasProotHome ? "#238636" : "#30363D",
            v -> {
                if (dlgHolder[0] != null) dlgHolder[0].dismiss();
                runBackupTask(false);
            }
        );
        bakHomeBtn.setEnabled(hasProotHome);
        bakHomeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        LinearLayout.LayoutParams b1Lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        b1Lp.setMargins(0, dp(10), 0, 0);
        content.addView(bakHomeBtn, b1Lp);

        Button bakFullBtn = makeActionButton(
            tr("📦 Respaldar Debian 12 PRoot completo (.tar.gz)", "📦 Backup full Debian 12 PRoot (.tar.gz)"),
            hasProot ? "#1F6FEB" : "#30363D",
            v -> {
                if (dlgHolder[0] != null) dlgHolder[0].dismiss();
                runBackupTask(true);
            }
        );
        bakFullBtn.setEnabled(hasProot);
        bakFullBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        LinearLayout.LayoutParams b2Lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        b2Lp.setMargins(0, dp(6), 0, 0);
        content.addView(bakFullBtn, b2Lp);

        if (hasRootDebian) {
            Button bakRootBtn = makeActionButton(
                tr("🔐 Respaldar /root (Chroot Root) a .tar.gz", "🔐 Backup /root (Root Chroot) to .tar.gz"),
                "#D70A53",
                v -> {
                    if (dlgHolder[0] != null) dlgHolder[0].dismiss();
                    runRootHomeBackupTask(mSettings.getChrootPath());
                }
            );
            bakRootBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            LinearLayout.LayoutParams b3Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            b3Lp.setMargins(0, dp(6), 0, 0);
            content.addView(bakRootBtn, b3Lp);
        }

        Button pickRestoreBtn = makeActionButton(
            tr("📂 Restaurar desde archivo (.tar.gz)...", "📂 Restore from archive (.tar.gz)..."),
            "#21262D",
            v -> {
                if (dlgHolder[0] != null) dlgHolder[0].dismiss();
                launchBackupFilePicker();
            }
        );
        pickRestoreBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        LinearLayout.LayoutParams b4Lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        b4Lp.setMargins(0, dp(6), 0, dp(10));
        content.addView(pickRestoreBtn, b4Lp);

        TextView listHdr = new TextView(this);
        listHdr.setText(trf("Respaldos encontrados (%d):", "Backups found (%d):", archives.size()));
        listHdr.setTypeface(Typeface.DEFAULT_BOLD);
        listHdr.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        listHdr.setPadding(0, dp(4), 0, dp(6));
        content.addView(listHdr);

        if (archives.isEmpty()) {
            TextView emptyTv = new TextView(this);
            emptyTv.setText(tr("Aún no hay archivos .tar.gz guardados en las carpetas de respaldo.", "No .tar.gz backup archives found yet."));
            emptyTv.setTextColor(Color.parseColor("#8B949E"));
            emptyTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            content.addView(emptyTv);
        } else {
            SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
            for (final File arch : archives) {
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setBackground(makeRoundedBg("#161B22", "#30363D", 6));
                row.setPadding(dp(10), dp(8), dp(10), dp(8));
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rlp.setMargins(0, 0, 0, dp(6));
                row.setLayoutParams(rlp);

                TextView nameTv = new TextView(this);
                nameTv.setText(arch.getName());
                nameTv.setTextColor(Color.parseColor("#E6EDF3"));
                nameTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
                nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                row.addView(nameTv);

                TextView metaTv = new TextView(this);
                metaTv.setText(BackupManager.formatByteSize(arch.length())
                    + " • " + sdf.format(new Date(arch.lastModified())));
                metaTv.setTextColor(Color.parseColor("#8B949E"));
                metaTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
                row.addView(metaTv);

                row.setOnClickListener(v -> {
                    String[] opts = {
                        tr("Restaurar en Home PRoot (/root)", "Restore to PRoot Home (/root)"),
                        tr("Restaurar en Rootfs PRoot completo", "Restore full PRoot Rootfs"),
                        tr("Eliminar respaldo", "Delete backup")
                    };
                    new AlertDialog.Builder(MainActivity.this)
                        .setTitle(arch.getName())
                        .setItems(opts, (d2, idx) -> {
                            if (idx == 0) {
                                if (dlgHolder[0] != null) dlgHolder[0].dismiss();
                                confirmAndRunRestore(arch, null, false);
                            } else if (idx == 1) {
                                if (dlgHolder[0] != null) dlgHolder[0].dismiss();
                                confirmAndRunRestore(arch, null, true);
                            } else if (idx == 2) {
                                new AlertDialog.Builder(MainActivity.this)
                                    .setTitle(tr("Eliminar respaldo", "Delete backup"))
                                    .setMessage(trf("¿Eliminar permanentemente %s?", "Permanently delete %s?", arch.getName()))
                                    .setPositiveButton(tr("Eliminar", "Delete"), (d3, w3) -> {
                                        //noinspection ResultOfMethodCallIgnored
                                        arch.delete();
                                        if (dlgHolder[0] != null) dlgHolder[0].dismiss();
                                        showBackupRestoreDialog();
                                    })
                                    .setNegativeButton(tr("Cancelar", "Cancel"), null)
                                    .show();
                            }
                        })
                        .show();
                });
                content.addView(row);
            }
        }

        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);

        dlgHolder[0] = new AlertDialog.Builder(this)
            .setTitle(tr("💾 Respaldo y Restauración (.tar.gz)", "💾 Backup & Restore (.tar.gz)"))
            .setView(scroll)
            .setNegativeButton(tr("Cerrar", "Close"), null)
            .create();
        dlgHolder[0].show();
    }

    private void showRestoreTargetChooser(final File archiveFile, final Uri uri) {
        String[] opts = {
            tr("Restaurar Home PRoot (/root) + Ajustes", "Restore PRoot Home (/root) + Settings"),
            tr("Restaurar Debian 12 PRoot completo", "Restore full Debian 12 PRoot")
        };
        new AlertDialog.Builder(this)
            .setTitle(tr("¿Dónde restaurar este respaldo?", "Where should this backup be restored?"))
            .setItems(opts, (d, idx) -> confirmAndRunRestore(archiveFile, uri, idx == 1))
            .setNegativeButton(tr("Cancelar", "Cancel"), null)
            .show();
    }

    private void confirmAndRunRestore(final File archiveFile, final Uri uri, final boolean fullRootfs) {
        String name = archiveFile != null ? archiveFile.getName() : tr("archivo seleccionado", "selected archive");
        String msg = fullRootfs
            ? trf("Se extraerá '%s' encima del rootfs PRoot completo (Sin Root).\n\nCierra primero sesiones PRoot activas para evitar archivos bloqueados.",
                  "'%s' will be extracted over the full PRoot rootfs (Rootless).\n\nClose active PRoot sessions first to avoid locked files.", name)
            : trf("Se restaurará '%s' dentro de /root (Home PRoot) y se detectarán ajustes incluidos.",
                  "'%s' will be restored into /root (PRoot Home) and any bundled settings will be detected.", name);
        new AlertDialog.Builder(this)
            .setTitle(tr("Confirmar restauración", "Confirm restore"))
            .setMessage(msg)
            .setPositiveButton(tr("Restaurar ahora", "Restore now"), (d, w) -> runRestoreTask(archiveFile, uri, fullRootfs))
            .setNegativeButton(tr("Cancelar", "Cancel"), null)
            .show();
    }

    private void runBackupTask(final boolean fullRootfs) {
        File rootfs = ProotManager.getRootfsDir(this);
        final File sourceDir = fullRootfs ? rootfs : new File(rootfs, "root");
        final File outDir = BackupManager.getDefaultBackupDir(this);
        final File outFile = new File(outDir, BackupManager.buildArchiveFilename(fullRootfs ? "proot-full" : "proot-home"));
        final byte[] metaBytes = mSettings.exportMetadataBytes();
        final java.util.Set<String> skipSet = fullRootfs
            ? BackupManager.SKIP_ROOTFS_TOP_DIRS
            : BackupManager.SKIP_HOME_TOP_DIRS;

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(18), dp(14), dp(18), dp(10));

        final TextView msgTv = new TextView(this);
        msgTv.setText(tr("Creando respaldo en:\n", "Creating backup at:\n") + outFile.getAbsolutePath());
        msgTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        layout.addView(msgTv);

        final ProgressBar pb = new ProgressBar(this);
        layout.addView(pb);

        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final AlertDialog progDlg = new AlertDialog.Builder(this)
            .setTitle(fullRootfs ? tr("Respaldando PRoot completo...", "Backing up full PRoot...") : tr("Respaldando Home + Ajustes...", "Backing up Home + Settings..."))
            .setView(layout)
            .setCancelable(false)
            .setNegativeButton(tr("Cancelar", "Cancel"), null)
            .create();

        progDlg.setOnShowListener(d -> progDlg.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v -> {
            cancelled.set(true);
            msgTv.setText(tr("Cancelando respaldo...", "Cancelling backup..."));
            progDlg.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
        }));
        progDlg.show();

        mBgExecutor.execute(() -> {
            final BackupManager.BackupResult res = BackupManager.createTarGz(
                sourceDir,
                outFile,
                BackupManager.META_ENTRY_NAME,
                metaBytes,
                skipSet,
                cancelled,
                (entries, bytes, entry) -> runOnUiThread(() -> msgTv.setText(
                    trf("Entradas: %d (%s)\n%s", "Entries: %d (%s)\n%s", entries, BackupManager.formatByteSize(bytes), entry)))
            );
            runOnUiThread(() -> {
                if (progDlg.isShowing()) progDlg.dismiss();
                if (res.success) {
                    new AlertDialog.Builder(MainActivity.this)
                        .setTitle(tr("✓ Respaldo completado", "✓ Backup completed"))
                        .setMessage(trf(
                            "Archivo guardado:\n%s\n\nEntradas: %d\nTamaño comprimido: %s",
                            "Archive saved:\n%s\n\nEntries: %d\nCompressed size: %s",
                            res.outputFile.getAbsolutePath(), res.entriesCount, BackupManager.formatByteSize(res.archiveBytes)))
                        .setPositiveButton(tr("Listo", "Done"), null)
                        .show();
                } else {
                    Toast.makeText(MainActivity.this, res.message, Toast.LENGTH_LONG).show();
                }
            });
        });
    }

    private void runRootHomeBackupTask(final String chrootPath) {
        final File outDir = BackupManager.getDefaultBackupDir(this);
        final File outFile = new File(outDir, BackupManager.buildArchiveFilename("root-home"));
        Toast.makeText(this, trf("Generando respaldo de %s/root...", "Creating backup of %s/root...", chrootPath), Toast.LENGTH_SHORT).show();
        mBgExecutor.execute(() -> {
            final BackupManager.BackupResult res = BackupManager.backupRootHome(chrootPath, outFile);
            runOnUiThread(() -> {
                if (res.success) {
                    new AlertDialog.Builder(MainActivity.this)
                        .setTitle(tr("✓ Respaldo Root /root listo", "✓ Root /root backup ready"))
                        .setMessage(trf("Archivo guardado:\n%s\nTamaño: %s", "Archive saved:\n%s\nSize: %s",
                            res.outputFile.getAbsolutePath(), BackupManager.formatByteSize(res.archiveBytes)))
                        .setPositiveButton(tr("Listo", "Done"), null)
                        .show();
                } else {
                    Toast.makeText(MainActivity.this, res.message, Toast.LENGTH_LONG).show();
                }
            });
        });
    }

    private void runRestoreTask(final File archiveFile, final Uri uri, final boolean fullRootfs) {
        final File rootfs = ProotManager.getRootfsDir(this);
        final File targetDir = fullRootfs ? rootfs : new File(rootfs, "root");

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(18), dp(14), dp(18), dp(10));

        final TextView msgTv = new TextView(this);
        msgTv.setText(trf("Extrayendo respaldo en %s...", "Extracting backup to %s...", targetDir.getAbsolutePath()));
        msgTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        layout.addView(msgTv);

        ProgressBar pb = new ProgressBar(this);
        layout.addView(pb);

        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final AlertDialog progDlg = new AlertDialog.Builder(this)
            .setTitle(tr("Restaurando respaldo...", "Restoring backup..."))
            .setView(layout)
            .setCancelable(false)
            .setNegativeButton(tr("Cancelar", "Cancel"), null)
            .create();

        progDlg.setOnShowListener(d -> progDlg.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v -> {
            cancelled.set(true);
            msgTv.setText(tr("Cancelando restauración...", "Cancelling restore..."));
            progDlg.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
        }));
        progDlg.show();

        mBgExecutor.execute(() -> {
            BackupManager.RestoreResult res;
            if (archiveFile != null) {
                res = BackupManager.restoreTarGz(archiveFile, targetDir, cancelled,
                    (entries, bytes, entry) -> runOnUiThread(() ->
                        msgTv.setText(trf("Entradas restauradas: %d (%s)", "Restored entries: %d (%s)",
                            entries, BackupManager.formatByteSize(bytes)))));
            } else {
                try (InputStream is = getContentResolver().openInputStream(uri)) {
                    res = BackupManager.restoreTarGz(is, targetDir, cancelled,
                        (entries, bytes, entry) -> runOnUiThread(() ->
                            msgTv.setText(trf("Entradas restauradas: %d (%s)", "Restored entries: %d (%s)",
                                entries, BackupManager.formatByteSize(bytes)))));
                } catch (IOException e) {
                    res = new BackupManager.RestoreResult(false, 0L, null,
                        tr("Error abriendo URI: ", "Error opening URI: ") + e.getMessage());
                }
            }

            if (res.success) {
                try {
                    if (fullRootfs && rootfs.isDirectory()) {
                        ProotManager.configureRootfs(rootfs);
                        ProotManager.installLauncherScript(MainActivity.this, mSettings.isProotDisableSeccomp());
                    } else if (rootfs.isDirectory() && ProotManager.hasSharedStorageAccess(MainActivity.this)) {
                        ProotManager.setupStorageLinks(rootfs);
                    }
                } catch (IOException ignored) {
                }
            }

            final SystemRequirements.Report fresh = SystemRequirements.runCheck(MainActivity.this, mSettings);
            final BackupManager.RestoreResult finalRes = res;

            runOnUiThread(() -> {
                if (progDlg.isShowing()) progDlg.dismiss();
                mLastReport = fresh;
                renderDashboardReport(fresh);
                updateChrootStatusBadges(fresh);
                if (!finalRes.success) {
                    Toast.makeText(MainActivity.this, finalRes.message, Toast.LENGTH_LONG).show();
                    return;
                }
                if (finalRes.metadataBytes != null && finalRes.metadataBytes.length > 0) {
                    new AlertDialog.Builder(MainActivity.this)
                        .setTitle(trf("✓ Respaldo restaurado (%d entradas)", "✓ Backup restored (%d entries)", finalRes.entriesCount))
                        .setMessage(tr(
                            "Este respaldo contiene tu configuración previa de DebianTerm (tema, fuente, tamaño, teclas extra y snippets).\n\n¿Deseas restaurar también esos ajustes?",
                            "This backup includes your previous DebianTerm settings (theme, font, size, extra keys, and snippets).\n\nRestore those settings as well?"))
                        .setPositiveButton(tr("Aplicar ajustes", "Apply settings"), (d2, w2) -> {
                            String prevLang = mSettings.getAppLanguage();
                            if (mSettings.importMetadataBytes(finalRes.metadataBytes)) {
                                applyColorScheme(mSettings.getColorSchemeId());
                                applyTerminalFont();
                                mTerminalView.setTextSize(mSettings.getFontSizePx());
                                mExtraKeys.setCustomSpec(mSettings.getCustomExtraKeysSpec());
                                applyExtraKeysMode(mSettings.getExtraKeysMode(), true);
                                mExtraKeys.setHapticEnabled(mSettings.isHapticEnabled());
                                applySixelSettingToAllSessions();
                                Toast.makeText(MainActivity.this,
                                    tr("✓ Archivos y ajustes restaurados.", "✓ Files and settings restored."), Toast.LENGTH_SHORT).show();
                                if (!prevLang.equals(mSettings.getAppLanguage())) {
                                    if (mService != null) mService.refreshNotificationLocale();
                                    recreate();
                                }
                            }
                        })
                        .setNegativeButton(tr("Solo archivos", "Files only"), null)
                        .show();
                } else {
                    Toast.makeText(MainActivity.this,
                        trf("✓ Restauración completada (%d entradas).", "✓ Restore completed (%d entries).", finalRes.entriesCount),
                        Toast.LENGTH_LONG).show();
                }
            });
        });
    }

    private void applySixelSettingToAllSessions() {
        boolean enabled = mSettings.isSixelEnabled();
        if (mService != null) {
            for (TerminalSession s : mService.getSessions()) {
                TerminalEmulator em = s.getEmulator();
                if (em != null) {
                    em.setSixelEnabled(enabled);
                }
            }
        }
    }

    private void testDemoSixelInTerminal() {
        if (mCurrentSession == null || mCurrentSession.getEmulator() == null) {
            Toast.makeText(this, tr("Abre una sesión de terminal primero para visualizar Sixel.", "Open a terminal session first to view Sixel."), Toast.LENGTH_LONG).show();
            return;
        }
        if (!mSettings.isSixelEnabled()) {
            mSettings.setSixelEnabled(true);
            applySixelSettingToAllSessions();
        }
        TerminalEmulator em = mCurrentSession.getEmulator();
        em.setSixelEnabled(true);
        showTerminalView();
        String payload = "\r\n\033[1;35m[DebianTerm Sixel Demo 240x72]\033[0m\r\n"
            + SixelDecoder.generateDemoSixelSequence()
            + "\r\n";
        byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
        em.append(bytes, bytes.length);
        if (mTerminalView != null) {
            mTerminalView.onScreenUpdated();
            mTerminalView.requestFocus();
        }
    }

    private void showBootAutostartDialog() {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(12), dp(16), dp(8));

        final Switch enableSwitch = new Switch(this);
        enableSwitch.setText(tr("Ejecutar script automáticamente al encender Android (BOOT_COMPLETED)", "Run script automatically on Android boot (BOOT_COMPLETED)"));
        enableSwitch.setChecked(mSettings.isBootAutostartEnabled());
        content.addView(enableSwitch);

        TextView tgtHdr = new TextView(this);
        tgtHdr.setText(tr("Entorno objetivo al arrancar:", "Target environment on boot:"));
        tgtHdr.setTypeface(Typeface.DEFAULT_BOLD);
        tgtHdr.setPadding(0, dp(10), 0, dp(4));
        content.addView(tgtHdr);

        RadioGroup targetGroup = new RadioGroup(this);
        final RadioButton rbAuto = new RadioButton(this);
        rbAuto.setText(tr("Automático (según entorno preferido instalado)", "Automatic (based on preferred installed space)"));
        rbAuto.setId(View.generateViewId());
        final RadioButton rbRoot = new RadioButton(this);
        rbRoot.setText(tr("Camino 1 • Con Root (Chroot)", "Path 1 • Root (Chroot)"));
        rbRoot.setId(View.generateViewId());
        final RadioButton rbProot = new RadioButton(this);
        rbProot.setText(tr("Camino 2 • Sin Root (PRoot)", "Path 2 • Rootless (PRoot)"));
        rbProot.setId(View.generateViewId());
        targetGroup.addView(rbAuto);
        targetGroup.addView(rbRoot);
        targetGroup.addView(rbProot);

        String curTarget = mSettings.getBootAutostartTarget();
        if (TerminalSettings.BOOT_TARGET_ROOT.equals(curTarget)) {
            rbRoot.setChecked(true);
        } else if (TerminalSettings.BOOT_TARGET_PROOT.equals(curTarget)) {
            rbProot.setChecked(true);
        } else {
            rbAuto.setChecked(true);
        }
        content.addView(targetGroup);

        final Switch wakeSwitch = new Switch(this);
        wakeSwitch.setText(tr("Activar Wake Lock (CPU + WiFi) en autoarranque", "Enable Wake Lock (CPU + WiFi) on autostart"));
        wakeSwitch.setPadding(0, dp(8), 0, dp(4));
        wakeSwitch.setChecked(mSettings.isBootAutostartWakeLock());
        content.addView(wakeSwitch);

        final Switch keepSwitch = new Switch(this);
        keepSwitch.setText(tr("Mantener sesión abierta al finalizar (/bin/bash)", "Keep session open when finished (/bin/bash)"));
        keepSwitch.setPadding(0, dp(4), 0, dp(8));
        keepSwitch.setChecked(mSettings.isBootAutostartKeepSession());
        content.addView(keepSwitch);

        TextView scriptHdr = new TextView(this);
        scriptHdr.setText(tr("Script POSIX de arranque (/root/.debianterm/boot/*.sh también se ejecuta):", "POSIX boot script (/root/.debianterm/boot/*.sh also runs):"));
        scriptHdr.setTypeface(Typeface.DEFAULT_BOLD);
        scriptHdr.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        content.addView(scriptHdr);

        final EditText scriptEt = new EditText(this);
        scriptEt.setText(mSettings.getBootAutostartScript());
        scriptEt.setTypeface(Typeface.MONOSPACE);
        scriptEt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        scriptEt.setTextColor(Color.parseColor("#E6EDF3"));
        scriptEt.setBackground(makeRoundedBg("#0D1117", "#30363D", 6));
        scriptEt.setPadding(dp(10), dp(8), dp(10), dp(8));
        scriptEt.setMinLines(5);
        scriptEt.setMaxLines(10);
        scriptEt.setGravity(Gravity.TOP | Gravity.START);
        scriptEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        LinearLayout.LayoutParams etLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        etLp.setMargins(0, dp(6), 0, dp(8));
        content.addView(scriptEt, etLp);

        TextView hintTv = new TextView(this);
        String dozeNote = DebianTermService.isIgnoringBatteryOptimizations(this)
            ? tr("✓ Batería sin restricciones (listo para segundo plano).", "✓ Unrestricted battery (ready for background execution).")
            : tr("⚠ Recomendado desactivar optimización de batería (Doze) para evitar cierres en segundo plano.",
                 "⚠ Disabling battery optimization (Doze) is recommended to prevent background kills.");
        hintTv.setText(tr("Logs en: ~/.debianterm/logs/boot-*.log\n", "Logs at: ~/.debianterm/logs/boot-*.log\n") + dozeNote);
        hintTv.setTextColor(Color.parseColor("#8B949E"));
        hintTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        content.addView(hintTv);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);

        Runnable saveBootPrefs = () -> {
            mSettings.setBootAutostartEnabled(enableSwitch.isChecked());
            String chosenTarget = rbRoot.isChecked()
                ? TerminalSettings.BOOT_TARGET_ROOT
                : (rbProot.isChecked() ? TerminalSettings.BOOT_TARGET_PROOT : TerminalSettings.BOOT_TARGET_AUTO);
            mSettings.setBootAutostartTarget(chosenTarget);
            mSettings.setBootAutostartWakeLock(wakeSwitch.isChecked());
            mSettings.setBootAutostartKeepSession(keepSwitch.isChecked());
            mSettings.setBootAutostartScript(scriptEt.getText().toString());
        };

        AlertDialog dlg = new AlertDialog.Builder(this)
            .setTitle(tr("🚀 Autoarranque al encender Android", "🚀 Autostart on Android boot"))
            .setView(scroll)
            .setPositiveButton(tr("Guardar", "Save"), (d, w) -> {
                saveBootPrefs.run();
                Toast.makeText(MainActivity.this,
                    mSettings.isBootAutostartEnabled()
                        ? tr("✓ Autoarranque activado y guardado.", "✓ Autostart enabled and saved.")
                        : tr("✓ Configuración guardada (Autoarranque desactivado).", "✓ Settings saved (Autostart disabled)."),
                    Toast.LENGTH_SHORT).show();
            })
            .setNeutralButton(tr("▶ Probar ahora", "▶ Test now"), null)
            .setNegativeButton(tr("Cerrar", "Close"), null)
            .create();

        dlg.setOnShowListener(d -> dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
            saveBootPrefs.run();
            dlg.dismiss();
            testBootAutostartNow();
        }));
        dlg.show();
    }

    private void testBootAutostartNow() {
        if (mService == null) {
            Toast.makeText(this, tr("Servicio no enlazado aún.", "Service not bound yet."), Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(this, tr("Iniciando prueba de script de autoarranque...", "Starting boot autostart script test..."), Toast.LENGTH_SHORT).show();
        final String targetPref = mSettings.getBootAutostartTarget();
        final String preferredInstallMode = mSettings.getInstallMode();
        final String chrootPath = mSettings.getChrootPath();
        final String scriptPath = mSettings.getEntryScriptPath();

        mBgExecutor.execute(() -> {
            boolean hasRoot = false;
            boolean rootInstalled = false;
            if (!TerminalSettings.BOOT_TARGET_PROOT.equals(targetPref)) {
                ChrootManager.ChrootStatus rootSt = ChrootManager.inspectStatus(chrootPath, scriptPath);
                hasRoot = rootSt.hasRoot;
                rootInstalled = rootSt.rootfsExists;
            }
            File prootDir = ProotManager.getRootfsDir(MainActivity.this);
            boolean prootInstalled = prootDir.isDirectory() && new File(prootDir, "bin/bash").exists();

            final Boolean useRoot = BootReceiver.resolveBootMode(
                targetPref, preferredInstallMode, hasRoot, rootInstalled, prootInstalled);
            runOnUiThread(() -> {
                if (useRoot == null) {
                    Toast.makeText(MainActivity.this,
                        trf("No hay entorno Debian 12 listo para el modo seleccionado (%s).", "No Debian 12 environment ready for selected mode (%s).", targetPref),
                        Toast.LENGTH_LONG).show();
                    return;
                }
                String bootCmd = BootReceiver.buildBootCommand(
                    mSettings.getBootAutostartScript(), mSettings.isBootAutostartKeepSession());
                String label = tr("Autoarranque (", "Autostart (") + (useRoot ? "Root" : tr("Sin Root", "Rootless")) + ")";
                showTerminalView();
                TerminalSession session = mService.createDebianCommandSession(
                    useRoot, chrootPath, scriptPath, bootCmd, label, MainActivity.this);
                switchToSession(session);
                if (mSettings.isBootAutostartWakeLock() && !mService.isWakeLockHeld()) {
                    mService.setWakeLockEnabled(true);
                }
                refreshDrawerSessions();
                updateWakeLockUi();
            });
        });
    }

    // -------------------------------------------------------------------------
    // Extra Keys & Soft Keyboard Helpers
    // -------------------------------------------------------------------------

    private void dispatchExtraKey(String keyCode, boolean ctrl, boolean alt) {
        if (mTerminalView == null || mCurrentSession == null) return;
        int mod = (ctrl ? KeyHandler.KEYMOD_CTRL : 0) | (alt ? KeyHandler.KEYMOD_ALT : 0);
        switch (keyCode) {
            case "ESC":
                mTerminalView.handleKeyCode(KeyEvent.KEYCODE_ESCAPE, mod);
                break;
            case "TAB":
                mTerminalView.handleKeyCode(KeyEvent.KEYCODE_TAB, mod);
                break;
            case "BACKTAB":
                mTerminalView.handleKeyCode(KeyEvent.KEYCODE_TAB, mod | KeyHandler.KEYMOD_SHIFT);
                break;
            case "HOME":
                mTerminalView.handleKeyCode(KeyEvent.KEYCODE_MOVE_HOME, mod);
                break;
            case "END":
                mTerminalView.handleKeyCode(KeyEvent.KEYCODE_MOVE_END, mod);
                break;
            case "PGUP":
                mTerminalView.handleKeyCode(KeyEvent.KEYCODE_PAGE_UP, mod);
                break;
            case "PGDN":
                mTerminalView.handleKeyCode(KeyEvent.KEYCODE_PAGE_DOWN, mod);
                break;
            case "UP":
                mTerminalView.handleKeyCode(KeyEvent.KEYCODE_DPAD_UP, mod);
                break;
            case "DOWN":
                mTerminalView.handleKeyCode(KeyEvent.KEYCODE_DPAD_DOWN, mod);
                break;
            case "LEFT":
                mTerminalView.handleKeyCode(KeyEvent.KEYCODE_DPAD_LEFT, mod);
                break;
            case "RIGHT":
                mTerminalView.handleKeyCode(KeyEvent.KEYCODE_DPAD_RIGHT, mod);
                break;
            case "ENTER":
                mTerminalView.handleKeyCode(KeyEvent.KEYCODE_ENTER, mod);
                break;
            case "BKSP":
                mTerminalView.handleKeyCode(KeyEvent.KEYCODE_DEL, mod);
                break;
            default:
                if (keyCode.length() == 1) {
                    mTerminalView.inputCodePoint(keyCode.charAt(0), ctrl, alt);
                }
                break;
        }
        mTerminalView.requestFocus();
    }

    private void toggleSoftKeyboard() {
        mTerminalView.requestFocus();
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.toggleSoftInput(InputMethodManager.SHOW_FORCED, 0);
        }
    }

    private void showSoftKeyboard() {
        mTerminalView.requestFocus();
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.showSoftInput(mTerminalView, 0);
        }
    }

    private void hideSoftKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null && mRootFrame != null) {
            imm.hideSoftInputFromWindow(mRootFrame.getWindowToken(), 0);
        }
    }

    private void pasteFromClipboard() {
        if (mCurrentSession == null) return;
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) return;
        ClipData clip = cm.getPrimaryClip();
        CharSequence text = (clip != null && clip.getItemCount() > 0)
            ? clip.getItemAt(0).coerceToText(this)
            : null;
        if (TextUtils.isEmpty(text)) {
            Toast.makeText(this, tr("Portapapeles vacío", "Clipboard is empty"), Toast.LENGTH_SHORT).show();
            return;
        }
        if (mTerminalView != null) {
            mTerminalView.snapToBottomIfUnlocked();
        }
        TerminalEmulator em = mCurrentSession.getEmulator();
        if (em != null) {
            em.paste(text.toString());
        } else {
            mCurrentSession.write(text.toString());
        }
    }

    private void copyVisibleScreenText() {
        if (mCurrentSession == null || mTerminalView == null) return;
        TerminalEmulator em = mCurrentSession.getEmulator();
        if (em == null) return;
        int topRow = mTerminalView.getTopRow();
        int endRow = Math.min(em.mRows - 1, topRow + em.getVisualRows() - 1);
        String raw = em.getSelectedText(0, topRow, em.mColumns - 1, endRow);
        String cleaned = com.termux.view.textselection.TextSelectionCursorController.cleanSelectedText(
            raw, null, 0, topRow, endRow);
        if (TextUtils.isEmpty(cleaned)) {
            Toast.makeText(this, tr("Sin texto visible para copiar", "No visible text to copy"), Toast.LENGTH_SHORT).show();
            return;
        }
        onCopyTextToClipboard(mCurrentSession, cleaned);
    }

    private void copyFullTranscriptText() {
        if (mCurrentSession == null) return;
        TerminalEmulator em = mCurrentSession.getEmulator();
        if (em == null) return;
        String text = em.getTranscriptTextWithFullLinesJoined();
        if (TextUtils.isEmpty(text)) {
            Toast.makeText(this, tr("Historial vacío", "History is empty"), Toast.LENGTH_SHORT).show();
            return;
        }
        onCopyTextToClipboard(mCurrentSession, text);
    }

    // -------------------------------------------------------------------------
    // Context Menu ("Más..." during Text Selection)
    // -------------------------------------------------------------------------

    @Override
    public void onCreateContextMenu(ContextMenu menu, View v, ContextMenu.ContextMenuInfo menuInfo) {
        super.onCreateContextMenu(menu, v, menuInfo);
        String stored = mTerminalView.getStoredSelectedText();
        mPendingContextUrl = extractFirstUrl(stored);
        if (mPendingContextUrl != null) {
            menu.add(Menu.NONE, CTX_COPY_URL, Menu.NONE, tr("Abrir URL", "Open URL"));
        }
        if (!TextUtils.isEmpty(stored)) {
            menu.add(Menu.NONE, CTX_SHARE_TEXT, Menu.NONE, tr("Compartir selección", "Share selection"));
        }
        menu.add(Menu.NONE, CTX_COPY_VISIBLE, Menu.NONE, tr("Copiar pantalla visible", "Copy visible screen"));
        menu.add(Menu.NONE, CTX_COPY_ALL, Menu.NONE, tr("Copiar historial completo", "Copy full history"));
        menu.add(Menu.NONE, CTX_PASTE, Menu.NONE, tr("Pegar", "Paste"));
        menu.add(Menu.NONE, CTX_RESET_TERM, Menu.NONE, tr("Reiniciar estado de terminal", "Reset terminal state"));
    }

    @Override
    public boolean onContextItemSelected(MenuItem item) {
        int id = item.getItemId();
        if (id == CTX_COPY_URL && mPendingContextUrl != null) {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(mPendingContextUrl)));
            } catch (Exception e) {
                Toast.makeText(this, tr("No se pudo abrir la URL", "Could not open URL"), Toast.LENGTH_SHORT).show();
            }
            return true;
        } else if (id == CTX_SHARE_TEXT) {
            String stored = mTerminalView.getStoredSelectedText();
            if (!TextUtils.isEmpty(stored)) {
                Intent share = new Intent(Intent.ACTION_SEND);
                share.setType("text/plain");
                share.putExtra(Intent.EXTRA_TEXT, stored);
                startActivity(Intent.createChooser(share, tr("Compartir texto", "Share text")));
            }
            return true;
        } else if (id == CTX_COPY_VISIBLE) {
            copyVisibleScreenText();
            return true;
        } else if (id == CTX_COPY_ALL) {
            copyFullTranscriptText();
            return true;
        } else if (id == CTX_PASTE) {
            pasteFromClipboard();
            return true;
        } else if (id == CTX_RESET_TERM && mCurrentSession != null) {
            mCurrentSession.reset();
            return true;
        }
        return super.onContextItemSelected(item);
    }

    @Override
    public void onContextMenuClosed(Menu menu) {
        super.onContextMenuClosed(menu);
        mTerminalView.onContextMenuClosed(menu);
        mPendingContextUrl = null;
    }

    private static String extractFirstUrl(String text) {
        if (text == null) return null;
        Matcher m = Pattern.compile("https?://[^\\s\\]\\)>\"']+").matcher(text);
        return m.find() ? m.group() : null;
    }

    // -------------------------------------------------------------------------
    // TerminalViewClient
    // -------------------------------------------------------------------------

    @Override
    public float onScale(float scale) {
        if (scale < 0.9f || scale > 1.1f) {
            boolean increase = scale > 1.0f;
            int cur = mSettings.getFontSizePx();
            int next = TerminalSettings.clampFontSize(cur + (increase ? 2 : -2));
            if (next != cur) {
                mSettings.setFontSizePx(next);
                mTerminalView.setTextSize(next);
            }
            return 1.0f;
        }
        return scale;
    }

    @Override
    public void onSingleTapUp(MotionEvent e) {
        showSoftKeyboard();
    }

    @Override
    public boolean shouldBackButtonBeMappedToEscape() {
        return false;
    }

    @Override
    public boolean shouldEnforceCharBasedInput() {
        return true;
    }

    @Override
    public boolean shouldUseCtrlSpaceWorkaround() {
        return false;
    }

    @Override
    public boolean isTerminalViewSelected() {
        return isTerminalVisible()
            && (mDrawerLayout == null || !mDrawerLayout.isDrawerOpen())
            && !isSearchBarVisible()
            && !isTextInputVisible();
    }

    @Override
    public void copyModeChanged(boolean copyMode) {
        // Handled by TerminalView floating ActionMode
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent e, TerminalSession session) {
        if (keyCode == KeyEvent.KEYCODE_ENTER && session != null && !session.isRunning()) {
            closeSession(session, false);
            return true;
        }
        if (e != null && e.isCtrlPressed() && e.isShiftPressed()) {
            if (keyCode == KeyEvent.KEYCODE_C) {
                if (mTerminalView != null && mTerminalView.isSelectingText()) {
                    String sel = mTerminalView.getSelectedText();
                    if (!TextUtils.isEmpty(sel)) {
                        onCopyTextToClipboard(session, sel);
                    }
                    mTerminalView.stopTextSelectionMode(true);
                } else {
                    Toast.makeText(this, tr("Sin texto seleccionado", "No text selected"), Toast.LENGTH_SHORT).show();
                }
                return true;
            } else if (keyCode == KeyEvent.KEYCODE_V) {
                if (mTerminalView != null && mTerminalView.isSelectingText()) {
                    mTerminalView.stopTextSelectionMode(true);
                }
                pasteFromClipboard();
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent e) {
        return false;
    }

    @Override
    public boolean onLongPress(MotionEvent event) {
        return false;
    }

    @Override
    public boolean readControlKey() {
        return mExtraKeys != null && mExtraKeys.readAndConsumeCtrl();
    }

    @Override
    public boolean readAltKey() {
        return mExtraKeys != null && mExtraKeys.readAndConsumeAlt();
    }

    @Override
    public boolean readShiftKey() {
        return false;
    }

    @Override
    public boolean readFnKey() {
        return false;
    }

    @Override
    public boolean onCodePoint(int codePoint, boolean ctrlDown, TerminalSession session) {
        return false;
    }

    @Override
    public void onEmulatorSet() {
        if (mCurrentSession != null && mCurrentSession.getEmulator() != null) {
            mCurrentSession.getEmulator().setSixelEnabled(mSettings.isSixelEnabled());
        }
        if (mTerminalView != null && isTerminalVisible()) {
            mTerminalView.setTerminalCursorBlinkerRate(500);
            mTerminalView.setTerminalCursorBlinkerState(true, true);
        }
    }

    // -------------------------------------------------------------------------
    // TerminalSessionClient
    // -------------------------------------------------------------------------

    @Override
    public void onTextChanged(TerminalSession changedSession) {
        if (changedSession == mCurrentSession && mTerminalView != null) {
            mTerminalView.onScreenUpdated();
        }
    }

    @Override
    public void onTitleChanged(TerminalSession changedSession) {
        if (changedSession == mCurrentSession) {
            updateSessionTitle();
        }
        refreshDrawerSessions();
    }

    @Override
    public void onSessionFinished(TerminalSession finishedSession) {
        if (finishedSession == mActiveDesktopSession) {
            disconnectDesktopBackends();
            mActiveDesktopSession = null;
        }
        if (mService != null && mService.hasSession(finishedSession)) {
            int exitStatus = finishedSession.getExitStatus();
            if (exitStatus == 0) {
                mPendingDesktopInstallRefresh = true;
                closeSession(finishedSession, false);
                return;
            }
            if (exitStatus == -9 && Build.VERSION.SDK_INT >= PhantomProcessManager.MIN_AFFECTED_API && isTerminalVisible()) {
                new AlertDialog.Builder(this)
                    .setTitle(tr("Sesión cerrada por Android (signal 9)", "Session killed by Android (signal 9)"))
                    .setMessage(tr(
                        "Es muy probable que el Phantom Process Killer de Android haya detenido esta sesión en segundo plano.\n\n¿Quieres ver cómo desactivarlo?",
                        "Android's Phantom Process Killer likely terminated this background session.\n\nView how to disable it?"))
                    .setPositiveButton(tr("Corregir / Ver guía", "Fix / View guide"), (d, w) -> showPhantomKillerDialog())
                    .setNegativeButton(tr("Cerrar aviso", "Dismiss"), null)
                    .show();
            }
            mService.onSessionStateChanged();
        }
        refreshDrawerSessions();
        updatePathButtonsForMode();
    }

    @Override
    public void onCopyTextToClipboard(TerminalSession session, String text) {
        if (TextUtils.isEmpty(text)) return;
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("DebianTerm", text));
            Toast.makeText(this, tr("Copiado al portapapeles", "Copied to clipboard"), Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onPasteTextFromClipboard(TerminalSession session) {
        pasteFromClipboard();
    }

    @Override
    public void onBell(TerminalSession session) {
        // Quiet bell
    }

    @Override
    public void onColorsChanged(TerminalSession session) {
        if (session == mCurrentSession && mTerminalView != null) {
            mTerminalView.invalidate();
        }
    }

    @Override
    public void onTerminalCursorStateChange(boolean state) {
        if (mTerminalView != null) {
            mTerminalView.setTerminalCursorBlinkerState(state, true);
        }
    }

    @Override
    public Integer getTerminalCursorStyle() {
        return TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK;
    }

    // -------------------------------------------------------------------------
    // Logging (shared by TerminalViewClient & TerminalSessionClient)
    // -------------------------------------------------------------------------

    @Override
    public void logError(String tag, String message) {
        Log.e(tag != null ? tag : LOG_TAG, message != null ? message : "");
    }

    @Override
    public void logWarn(String tag, String message) {
        Log.w(tag != null ? tag : LOG_TAG, message != null ? message : "");
    }

    @Override
    public void logInfo(String tag, String message) {
        Log.i(tag != null ? tag : LOG_TAG, message != null ? message : "");
    }

    @Override
    public void logDebug(String tag, String message) {
        Log.d(tag != null ? tag : LOG_TAG, message != null ? message : "");
    }

    @Override
    public void logVerbose(String tag, String message) {
        Log.v(tag != null ? tag : LOG_TAG, message != null ? message : "");
    }

    @Override
    public void logStackTraceWithMessage(String tag, String message, Exception e) {
        Log.e(tag != null ? tag : LOG_TAG, message != null ? message : "", e);
    }

    @Override
    public void logStackTrace(String tag, Exception e) {
        Log.e(tag != null ? tag : LOG_TAG, "Exception", e);
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
