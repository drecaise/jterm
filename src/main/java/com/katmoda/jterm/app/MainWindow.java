/*
 * jterm — a Java terminal emulator.
 * Copyright (C) 2026 Mark Moses
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.katmoda.jterm.app;

import com.formdev.flatlaf.util.UIScale;
import com.katmoda.jterm.config.AppSettings;
import com.katmoda.jterm.icon.IconLibrary;
import com.katmoda.jterm.keymap.Keymap;
import com.katmoda.jterm.keymap.TermAction;
import com.katmoda.jterm.macro.Macro;
import com.katmoda.jterm.macro.MacroCrypto;
import com.katmoda.jterm.macro.MacroLibrary;
import com.katmoda.jterm.macro.MacroRunner;
import com.katmoda.jterm.security.CredentialResolver;
import com.katmoda.jterm.security.CredentialVault;
import com.katmoda.jterm.security.VaultException;
import com.katmoda.jterm.security.VaultManager;
import com.katmoda.jterm.session.FolderNode;
import com.katmoda.jterm.session.SessionNode;
import com.katmoda.jterm.session.SessionStore;
import com.katmoda.jterm.session.RdpSessionConfig;
import com.katmoda.jterm.session.SshSessionConfig;
import com.katmoda.jterm.session.TunnelConfig;
import com.katmoda.jterm.session.TunnelStore;
import com.katmoda.jterm.terminal.ConnectionService;
import com.katmoda.jterm.terminal.SessionFactory;
import com.katmoda.jterm.terminal.rdp.OpenH264;
import com.katmoda.jterm.terminal.rdp.RdpHelperLocator;
import com.katmoda.jterm.terminal.rdp.RdpKeyMap;
import com.katmoda.jterm.terminal.rdp.RdpKnownHosts;
import com.katmoda.jterm.terminal.TerminalSession;
import com.katmoda.jterm.terminal.ssh.LocalForward;
import com.katmoda.jterm.terminal.ssh.SshConnect;
import com.katmoda.jterm.terminal.ssh.SshSession;
import com.katmoda.jterm.terminal.ssh.TunnelManager;
import com.katmoda.jterm.terminal.ssh.agent.AgentSupport;
import com.katmoda.jterm.ui.AgentKeysDialog;
import com.katmoda.jterm.ui.ErrorDialog;
import com.katmoda.jterm.ui.grid.GridContent;
import com.katmoda.jterm.ui.grid.PaneGrid;
import com.katmoda.jterm.ui.macro.MacroManagerDialog;
import com.katmoda.jterm.ui.macro.MacroTransfer;
import com.katmoda.jterm.ui.pane.TerminalPane;
import com.katmoda.jterm.ui.preferences.PreferencesDialog;
import com.katmoda.jterm.ui.preferences.ShortcutsDialog;
import com.katmoda.jterm.ui.security.MasterPasswordDialog;
import com.katmoda.jterm.ui.rdp.RdpPane;
import com.katmoda.jterm.ui.sftp.SftpLauncher;
import com.katmoda.jterm.ui.sftp.SftpPane;
import com.katmoda.jterm.ui.sidebar.FolderOpenMode;
import com.katmoda.jterm.ui.sidebar.OpenMode;
import com.katmoda.jterm.ui.sidebar.SessionSidebar;
import com.katmoda.jterm.ui.sidebar.SidebarSplit;
import com.katmoda.jterm.ui.tabs.TabPane;
import com.katmoda.jterm.ui.theme.ThemeManager;
import com.katmoda.jterm.ui.tunnel.TunnelManagerDialog;
import com.katmoda.jterm.ui.update.UpdateAvailableDialog;
import com.katmoda.jterm.ui.windowing.TerminalServices;
import com.katmoda.jterm.ui.windowing.TerminalWindow;
import com.katmoda.jterm.update.AppVersion;
import com.katmoda.jterm.update.ReleaseInfo;
import com.katmoda.jterm.update.UpdateChecker;
import com.katmoda.jterm.update.UpdateScheduler;

import javax.swing.Icon;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JEditorPane;
import javax.swing.JFrame;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.JDialog;
import javax.swing.JOptionPane;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.KeyStroke;
import javax.swing.SwingWorker;
import javax.swing.UIManager;
import javax.swing.event.HyperlinkEvent;
import javax.swing.text.JTextComponent;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.Taskbar;
import java.awt.KeyboardFocusManager;
import java.awt.event.KeyEvent;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.io.InputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Top-level window: sidebar on the left, a tab strip of {@link PaneGrid}s on the right.
 *
 * <p>Terminal shortcuts (split/close/new-tab/theme/…) are handled by a single
 * {@link KeyboardFocusManager} dispatcher that runs before normal key dispatch, so they
 * work even while a terminal has keyboard focus (JediTerm would otherwise consume them).
 * The dispatcher consumes matching events, preventing duplicate firing via menu
 * accelerators (which are shown only for discoverability).</p>
 */
public final class MainWindow implements TerminalWindow, TerminalServices {

    private static final Logger LOG = LoggerFactory.getLogger(MainWindow.class);

    private final JFrame frame = new JFrame("jterm");
    private final SessionStore sessionStore = new SessionStore();
    private final Keymap keymap = Keymap.loadOrDefaults();
    private final CredentialResolver credentialResolver;
    private final ConnectionService connectionService;
    private RdpPane.Services rdpServices;
    private final TabPane tabPane;

    /** While true, the global terminal-shortcut dispatcher stands down so the editor can capture keys. */
    private boolean shortcutCaptureActive = false;
    private SessionSidebar sidebar;
    private SidebarSplit split;
    /** The View menu's sidebar checkbox, kept so a shortcut/drag toggle can re-check it. */
    private JCheckBoxMenuItem sidebarMenuItem;
    /** The window's most recent restored-down (non-maximized) bounds, tracked so a maximized exit
     *  still persists the monitor + size to reopen at when un-maximized. */
    private Rectangle lastNormalBounds;
    /** Background GitHub release check; armed after the window is shown, null when opted out. */
    private UpdateScheduler updateScheduler;
    /** Set by {@link #shutdown()} so the teardown runs once, whichever way out came first. */
    private boolean shutDown;
    /** The macOS quit handler, or {@code null} where the platform has none (Windows, Linux). */
    private AppQuitHandler quitHandler;

    public MainWindow() {
        // Register before building the tab pane: the WindowManager is the shared registry every
        // window (and the global shortcut dispatcher) consults.
        WindowManager.get().registerMain(this);
        // Wire the credential/connection subsystem: the vault + prompt adapters here are the only
        // Swing-aware pieces; CredentialResolver and ConnectionService themselves are headless.
        CredentialResolver.VaultAccess vaultAccess = new CredentialResolver.VaultAccess() {
            @Override
            public boolean ensureUnlocked() {
                return VaultManager.get().ensureUnlocked(frame);
            }

            @Override
            public CredentialVault vault() {
                return VaultManager.get().vault();
            }
        };
        CredentialResolver.Prompts prompts = new CredentialResolver.Prompts() {
            @Override
            public CredentialResolver.SessionPassword promptSessionPassword(String sessionName,
                    String hostLabel, String error, boolean allowRemember) {
                MasterPasswordDialog.SessionPasswordResult result =
                        MasterPasswordDialog.promptSessionPassword(frame, sessionName, hostLabel,
                                error, allowRemember);
                return result == null ? null
                        : new CredentialResolver.SessionPassword(result.password(), result.remember());
            }

            @Override
            public CredentialResolver.KeyPassphrase promptKeyPassphrase(String keyPath, String error,
                    boolean allowRemember) {
                MasterPasswordDialog.KeyPassphraseResult result =
                        MasterPasswordDialog.promptKeyPassphrase(frame, keyPath, error, allowRemember);
                return result == null ? null
                        : new CredentialResolver.KeyPassphrase(result.passphrase(), result.remember());
            }

            @Override
            public String[] promptChallenge(String hostLabel, String instruction, String[] prompts,
                    boolean[] echo) {
                return MasterPasswordDialog.promptChallenge(frame, hostLabel, instruction, prompts, echo);
            }
        };
        this.credentialResolver = new CredentialResolver(sessionStore, vaultAccess, prompts);
        this.connectionService = new ConnectionService(sessionStore, credentialResolver,
                (msg, cause) -> ErrorDialog.show(frame, "jterm", msg, cause));
        this.tabPane = new TabPane(this, this, WindowManager.get());
    }

    public void show() {
        sidebar = new SessionSidebar(sessionStore, this::openSshSession,
                this::openLocalInCurrent, this::openWslSession, this::openSftpForConfig,
                this::openFolderSessions, this::openRdpSession);

        split = new SidebarSplit(sidebar, tabPane, AppSettings.get().getSidebarWidth(),
                AppSettings.get().isSidebarVisible());
        // Keep the View menu's checkmark honest when the sidebar is closed by a shortcut or by
        // dragging the divider to the edge, not by the menu item itself.
        split.onVisibilityChanged(visible -> {
            if (sidebarMenuItem != null) {
                sidebarMenuItem.setSelected(visible);
            }
        });

        frame.setJMenuBar(buildMenuBar());
        frame.setLayout(new BorderLayout());
        frame.add(split, BorderLayout.CENTER);
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        // Tear down sessions and tunnels cleanly before the process exits.
        frame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                shutdown();
            }
        });
        restoreWindowBounds();
        // Track the restored-down bounds so a maximized exit still records which monitor (and what
        // size) to reopen at; updated only while not maximized.
        frame.addComponentListener(new ComponentAdapter() {
            @Override
            public void componentMoved(ComponentEvent e) {
                rememberNormalBounds();
            }

            @Override
            public void componentResized(ComponentEvent e) {
                rememberNormalBounds();
            }
        });
        // Restore the maximized state from the previous session (the bounds above become the
        // restored-down geometry once the user un-maximizes).
        if (AppSettings.get().isWindowMaximized()) {
            frame.setExtendedState(frame.getExtendedState() | JFrame.MAXIMIZED_BOTH);
        }
        applyAppIcon();

        installShortcutDispatcher();
        installQuitHandler();

        // Refresh active-pane accent borders and re-decorate tabs (so the themed local-terminal
        // icon swaps) across every window's tabs when the theme switches.
        ThemeManager.get().addListener(theme -> {
            for (TerminalWindow window : WindowManager.get().windows()) {
                window.tabPane().refreshThemeAllTabs(theme);
            }
        });

        // Open the initial local terminal unless the user opted out (then the window starts with
        // only the "+" placeholder; the selection guard recreates a tab once one is closed to zero).
        if (AppSettings.get().isOpenTerminalOnStartup()) {
            tabPane.addTab();
        }

        frame.setVisible(true);

        // Claim the initial keyboard focus for the terminal. The focus request inside addTab() above
        // ran while the frame was still invisible and so had no effect, leaving Swing to hand focus
        // to the first component in the sidebar's traversal order — which is now the Quick Connect
        // text field, where startup keystrokes would silently land.
        tabPane.focusCurrentPane();

        // Bring up any tunnels the user marked auto-start (resolves credentials as needed).
        startAutoStartTunnels();

        // Arm the update check last: it is the only thing here that touches the network and it
        // must not delay the first frame. Armed even when the user has opted out — it makes no
        // request in that state, but stays ready so re-enabling the setting works without a
        // restart.
        updateScheduler = new UpdateScheduler(AppInfo.version(),
                release -> UpdateAvailableDialog.show(frame, AppInfo.version(), release));
        updateScheduler.start();

        // A codec downloaded under an older pin is not loaded; fetch the current one now rather
        // than at the first RDP connect, which would otherwise run without H.264.
        OpenH264.updateInBackground(AppSettings.get().isOpenH264Enabled(), OpenH264.defaultDir(),
                OpenH264.assetForThisMachine());
    }

    /**
     * Restores the window to its previous bounds (size + monitor) when those still fall on a
     * connected screen; otherwise centers a default-sized window on the primary screen. The saved
     * location can become off-screen if a monitor was disconnected or rearranged since last run.
     */
    private void restoreWindowBounds() {
        AppSettings s = AppSettings.get();
        Rectangle bounds = new Rectangle(s.getWindowX(), s.getWindowY(),
                s.getWindowWidth(), s.getWindowHeight());
        if (s.hasWindowLocation() && isOnScreen(bounds)) {
            frame.setBounds(bounds);
        } else {
            // No usable saved geometry. With no saved location at all (a fresh install) the size is
            // the built-in default, so scale it — a first launch at a large UI scale shouldn't be
            // cramped. A saved window that has merely gone off-screen keeps its own size, which is
            // already in scaled pixels.
            int width = s.getWindowWidth();
            int height = s.getWindowHeight();
            if (!s.hasWindowLocation()) {
                width = UIScale.scale(width);
                height = UIScale.scale(height);
            }
            frame.setSize(width, height);
            frame.setLocationRelativeTo(null);
        }
        lastNormalBounds = frame.getBounds();
    }

    /** True if a meaningful portion of {@code bounds} lands on some connected screen device. */
    private static boolean isOnScreen(Rectangle bounds) {
        for (GraphicsDevice device : GraphicsEnvironment.getLocalGraphicsEnvironment()
                .getScreenDevices()) {
            Rectangle visible = device.getDefaultConfiguration().getBounds().intersection(bounds);
            if (visible.width >= 100 && visible.height >= 100) {
                return true;
            }
        }
        return false;
    }

    /** Captures the current bounds as the restored-down geometry, unless the window is maximized. */
    private void rememberNormalBounds() {
        if ((frame.getExtendedState() & JFrame.MAXIMIZED_BOTH) != JFrame.MAXIMIZED_BOTH) {
            lastNormalBounds = frame.getBounds();
        }
    }

    /**
     * Persists the window's maximized state, restored-down bounds (so it reopens on the same
     * monitor at the same size), and the sidebar's open/closed state plus its width. Called from
     * {@link #shutdown()}, i.e. on every way out. The divider location is the sidebar's pixel width
     * regardless of window size (a left-anchored horizontal split), so it's captured the same way
     * whether or not the window is maximized; the bounds come from the tracked restored-down
     * geometry so a maximized exit doesn't persist the maximized size.
     */
    private void saveWindowState() {
        AppSettings settings = AppSettings.get();
        boolean maximized = (frame.getExtendedState() & JFrame.MAXIMIZED_BOTH) == JFrame.MAXIMIZED_BOTH;
        settings.setWindowMaximized(maximized);
        if (split != null) {
            // expandedWidth() rather than the divider location, so quitting with the sidebar
            // closed still persists the width to reopen at.
            settings.setSidebarWidth(split.expandedWidth());
            settings.setSidebarVisible(split.isSidebarVisible());
        }
        Rectangle b = (lastNormalBounds != null) ? lastNormalBounds : frame.getBounds();
        settings.setWindowBounds(b.x, b.y, b.width, b.height);
        settings.save();
    }

    /**
     * The one teardown for every way out: the window's close button, File → Quit, and the macOS
     * quit handler (Cmd+Q, the Dock, logging out; {@link AppQuitHandler}), which then exits with
     * {@code System.exit} and so never reaches {@code windowClosing}. Runs once: a held Alt+F4 sends
     * {@code windowClosing} repeatedly. EDT.
     */
    private void shutdown() {
        if (shutDown) {
            return;
        }
        shutDown = true;
        saveWindowState();
        shutdownSessions();
        TunnelManager.get().stopAll();
        if (updateScheduler != null) {
            updateScheduler.stop();
        }
    }

    /**
     * The AOT training run ({@link AotTraining}): polls until the first terminal pane has settled,
     * then leaves through {@link #shutdown()} like File → Quit, without the question. Exits with
     * {@link AotTraining#FAILED_EXIT_STATUS} when no pane opened in time, so the packaging step
     * fails instead of recording a cache of a broken start. Called by {@link Main} after
     * {@link #show()}, only when the switch is set. EDT.
     */
    void exitAfterTraining() {
        long startedAt = System.currentTimeMillis();
        Long[] paneSince = {null};
        javax.swing.Timer timer = new javax.swing.Timer(AotTraining.POLL_MILLIS, null);
        timer.addActionListener(e -> {
            long now = System.currentTimeMillis();
            PaneGrid grid = tabPane.currentGrid();
            boolean open = grid != null && grid.activePane() != null;
            paneSince[0] = open ? (paneSince[0] == null ? now : paneSince[0]) : null;
            AotTraining.Verdict verdict = AotTraining.decide(startedAt, paneSince[0], now);
            if (verdict == AotTraining.Verdict.WAIT) {
                return;
            }
            timer.stop();
            LOG.info("AOT training run {}", verdict == AotTraining.Verdict.DONE ? "complete" : "failed: no terminal pane opened");
            shutdown();
            System.exit(verdict == AotTraining.Verdict.DONE ? 0 : AotTraining.FAILED_EXIT_STATUS);
        });
        timer.start();
    }

    /**
     * What quitting would end, across every window, for the macOS quit confirmation. A terminal pane
     * counts while its session is alive (not on its "session stopped" screen), an RDP pane while it is
     * connected or connecting, and an SFTP browser while it is open.
     */
    private QuitSummary openSessions() {
        int rdp = 0;
        int ssh = 0;
        int sftp = 0;
        int local = 0;
        for (TerminalWindow window : WindowManager.get().windows()) {
            for (GridContent content : window.tabPane().allContents()) {
                if (content instanceof RdpPane p) {
                    rdp += p.isSessionOpen() ? 1 : 0;
                } else if (content instanceof SftpPane) {
                    sftp++;
                } else if (content instanceof TerminalPane p && !p.isStopped()
                        && p.session() != null && p.session().isAlive()) {
                    if (p.session() instanceof SshSession) {
                        ssh++;
                    } else {
                        local++;
                    }
                }
            }
        }
        return new QuitSummary(rdp, ssh, sftp, TunnelManager.get().runningCount(), local);
    }

    /**
     * Before the quit confirmation: no RDP desktop may stay full screen behind it (the rule of
     * {@code RdpPane.dialogParent}). Returns the window to centre the question on: the one whose
     * desktop was full screen, since that is where the user was looking, else the focused window.
     */
    private java.awt.Component prepareQuitDialog() {
        java.awt.Component parent = null;
        for (TerminalWindow window : WindowManager.get().windows()) {
            for (GridContent content : window.tabPane().allContents()) {
                if (content instanceof RdpPane p && p.isFullScreen()) {
                    p.leaveFullScreen();
                    parent = window.frame();
                }
            }
        }
        return parent != null ? parent : WindowManager.get().focusedWindow().frame();
    }

    /** Installs the macOS quit handler (a no-op where the platform has none). */
    private void installQuitHandler() {
        quitHandler = AppQuitHandler.install(new AppQuitHandler.Host() {
            @Override
            public java.awt.Component prepareForDialog() {
                return prepareQuitDialog();
            }

            @Override
            public QuitSummary openSessions() {
                return MainWindow.this.openSessions();
            }

            @Override
            public boolean confirm(java.awt.Component parent, QuitSummary summary) {
                return AppQuitHandler.ask(parent, summary);
            }

            @Override
            public void shutdown() {
                MainWindow.this.shutdown();
            }
        });
        LOG.debug("application quit handler {}", quitHandler != null ? "installed" : "not supported here");
    }

    /**
     * On quit, close every open session across all windows so SSH channels get a clean teardown and
     * keep-alive futures are cancelled (otherwise only tunnels were stopped and sessions leaked).
     * Runs on the EDT: {@code session.close()} may do IO, but the SSH close is async/non-blocking
     * ({@code channel.close(false)}), matching the existing per-pane close behavior. Detached windows
     * dispose their own grids on close, but a Quit from the main window must reach all of them.
     */
    private void shutdownSessions() {
        for (TerminalWindow window : WindowManager.get().windows()) {
            LOG.debug("closing sessions for window {}", window);
            window.tabPane().disposeAllGrids();
        }
    }

    private void applyAppIcon() {
        frame.setIconImages(AppIcon.images());
        // Taskbar/dock icon where the platform supports it (macOS dock, some Linux WMs).
        if (Taskbar.isTaskbarSupported()) {
            try {
                Taskbar.getTaskbar().setIconImage(AppIcon.render(256));
            } catch (UnsupportedOperationException | SecurityException ignored) {
                // Not all platforms allow setting the taskbar image; the frame icon still applies.
            }
        }
    }

    // ---- TerminalWindow / TerminalServices ----

    @Override
    public JFrame frame() {
        return frame;
    }

    @Override
    public TabPane tabPane() {
        return tabPane;
    }

    @Override
    public boolean isMain() {
        return true;
    }

    @Override
    public Keymap keymap() {
        return keymap;
    }

    @Override
    public String effectiveTabColorHex(SshSessionConfig cfg) {
        return sessionStore.effectiveTabColorHex(cfg);
    }

    @Override
    public Icon iconFor(String iconId) {
        String id = (iconId != null && !iconId.isBlank()) ? iconId : "builtin/server";
        return IconLibrary.get().icon(id, 16);
    }

    // ---- session opening ----

    /** OPEN_LOCAL shortcut: open a local shell in the focused window. */
    private void openLocalInFocused() {
        TabPane active = WindowManager.get().focusedTabPane();
        if (active != null) {
            openLocalPreferringNewTab(active);
        }
    }

    /**
     * Open a local shell in a new tab — unless the focused cell is empty (a hole left by a closed
     * pane, or a tab whose async SSH connect never landed), in which case fill that hole rather
     * than stranding it. Never replaces a live session; that is what {@link OpenMode#ACTIVE} is for.
     */
    private static void openLocalPreferringNewTab(TabPane host) {
        PaneGrid grid = host.currentGrid();
        if (grid != null && grid.activeContent() == null) {
            grid.openLocalInActive();
        } else {
            // No open tab (e.g. the startup terminal was suppressed), or the focused cell is busy.
            host.addTab();
        }
    }

    private void openLocalInCurrent(OpenMode mode) {
        PaneGrid grid = tabPane.currentGrid();
        if (grid == null) {
            tabPane.addTab();
            return;
        }
        switch (mode) {
            case SPLIT_COLUMN -> grid.splitColumn();
            case SPLIT_ROW -> grid.splitRow();
            case ACTIVE -> grid.openLocalInActive();
            default -> openLocalPreferringNewTab(tabPane);
        }
    }

    /**
     * QUICK_CONNECT shortcut: put the caret in the sidebar's Quick Connect field. The sidebar lives
     * only on the main window, so a shortcut pressed in a detached window raises this one first,
     * and a closed sidebar is reopened — focusing a hidden field would silently swallow typing.
     */
    private void focusQuickConnect() {
        if (sidebar == null) {
            return;
        }
        if (split != null) {
            split.setSidebarVisible(true);
        }
        frame.toFront();
        sidebar.focusQuickConnect();
    }

    /** TOGGLE_SIDEBAR shortcut / View menu: open or close the sessions sidebar. */
    private void toggleSidebar() {
        if (split != null) {
            split.toggleSidebar();
        }
    }

    /** True when the sidebar is on screen, so its selection-driven actions have something to act on. */
    private boolean sidebarActive() {
        return sidebar != null && split != null && split.isSidebarVisible();
    }

    private void openSshSession(SshSessionConfig cfg, OpenMode mode) {
        if (mode == OpenMode.NEW_TAB) {
            tabPane.addSshTab(cfg);
            return;
        }
        PaneGrid grid = tabPane.currentGrid();
        if (grid == null) {
            return;
        }
        grid.openAsync((ready, failed) -> connectAsync(cfg, ready::accept, failed), session -> {
            SessionFactory factory = SessionFactory.ssh(cfg, connectionService);
            switch (mode) {
                case ACTIVE -> grid.placeSessionInActive(session, factory);
                case SPLIT_COLUMN -> grid.splitColumnAndOpen(session, factory);
                case SPLIT_ROW -> grid.splitRowAndOpen(session, factory);
                default -> { }
            }
        });
    }

    /**
     * Open every SSH and RDP session under {@code folder} (recursively), in tree order. In
     * {@code SEPARATE_TABS} each session gets its own tab; in {@code SPLIT_TABS} the SSH sessions
     * are packed into split-pane grids of up to {@link PaneGrid#MAX}² panes, spilling into
     * additional tabs, while each RDP session still gets a tab of its own: a remote desktop in one
     * ninth of a tab is unusable, and RDP opens in a new tab by default anyway. Opening more than 9
     * connections at once is confirmed first, since each may prompt for credentials.
     */
    private void openFolderSessions(FolderNode folder, FolderOpenMode mode) {
        List<SessionNode> all = SessionStore.collectOpenableSessions(folder);
        if (all.isEmpty()) {
            JOptionPane.showMessageDialog(frame, "This folder has no SSH or RDP connections.",
                    "Open Folder", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        if (all.size() > 9) {
            int ok = JOptionPane.showConfirmDialog(frame,
                    "Open " + all.size() + " connections from \"" + folder.getName() + "\"?",
                    "Open Folder", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
            if (ok != JOptionPane.OK_OPTION) {
                return;
            }
        }
        if (mode == FolderOpenMode.SEPARATE_TABS) {
            for (SessionNode node : all) {
                if (node instanceof SshSessionConfig ssh) {
                    tabPane.addSshTab(ssh);
                } else if (node instanceof RdpSessionConfig rdp) {
                    openRdpSession(rdp, OpenMode.NEW_TAB);
                }
            }
            return;
        }
        List<SshSessionConfig> sessions = new ArrayList<>();
        for (SessionNode node : all) {
            if (node instanceof SshSessionConfig ssh) {
                sessions.add(ssh);
            } else if (node instanceof RdpSessionConfig rdp) {
                openRdpSession(rdp, OpenMode.NEW_TAB);
            }
        }
        if (sessions.isEmpty()) {
            return;
        }
        int perTab = PaneGrid.MAX * PaneGrid.MAX;
        int tabCount = (sessions.size() + perTab - 1) / perTab;
        List<PaneGrid> grids = new ArrayList<>();
        for (int t = 0; t < tabCount; t++) {
            String title = tabCount > 1 ? folder.getName() + " (" + (t + 1) + ")" : folder.getName();
            grids.add(tabPane.addSplitTab(title));
        }
        // Each tab is held open until all of its connects are started, then closes itself only if
        // every one of them failed — starting a connect can block on a credential prompt while an
        // earlier one fails, and that failure must not close the tab under the rest.
        List<Runnable> releases = new ArrayList<>();
        grids.forEach(grid -> releases.add(grid.holdOpen()));
        try {
            for (int i = 0; i < sessions.size(); i++) {
                SshSessionConfig cfg = sessions.get(i);
                PaneGrid grid = grids.get(i / perTab);
                grid.openAsync((ready, failed) -> connectAsync(cfg, ready::accept, failed), session ->
                        grid.placeSessionInBestSplit(session, SessionFactory.ssh(cfg, connectionService)));
            }
        } finally {
            releases.forEach(Runnable::run);
        }
    }

    // ---- SFTP browser ----

    /**
     * Ctrl+Shift+F / SSH menu: open an SFTP browser on the active pane's live SSH connection (reusing its
     * authenticated session — no re-auth). No-op unless the active pane is an SSH terminal.
     *
     * @return {@code false} when nothing was opened because the active pane isn't an SSH
     *         terminal, so the shortcut dispatcher can hand the keystroke on to the terminal
     *         instead of swallowing it
     */
    private boolean openSftpForActivePane() {
        TabPane host = WindowManager.get().focusedTabPane();
        PaneGrid grid = host != null ? host.currentGrid() : null;
        if (grid == null || !(grid.activePane() instanceof TerminalPane pane)
                || !(pane.session() instanceof SshSession ssh)) {
            return false;
        }
        SftpLauncher.openOnLiveSession(ssh, this::placeSftp,
                cause -> ErrorDialog.show(frame, "SFTP", "Could not open SFTP:", cause));
        return true;
    }

    /**
     * Sidebar context menu: open an SFTP browser for a saved SSH session over a fresh, dedicated
     * connection (the session may not be open), reusing the normal password/vault resolution.
     */
    private void openSftpForConfig(SshSessionConfig cfg) {
        String password = credentialResolver.resolvePassword(cfg);
        String effectiveUser = sessionStore.effectiveUser(cfg);
        String effectiveKeyPath = sessionStore.effectiveKeyPath(cfg);
        String label = (!effectiveUser.isBlank() ? effectiveUser + "@" : "") + cfg.getHost();
        SftpLauncher.openFresh(cfg.getHost(), cfg.getPort(), effectiveUser, password,
                effectiveKeyPath, credentialResolver.keyPassphraseProvider(cfg, effectiveKeyPath),
                connectionService.interactiveAuth(cfg), cfg.getId(), label, cfg.getIconId(),
                this::placeSftp,
                cause -> ErrorDialog.show(frame, "SFTP", "SFTP connection failed:", cause));
    }

    /**
     * Places a freshly built SFTP browser: a split of the current grid (new column, else row, else
     * an empty cell), or a new tab when the grid is full.
     */
    private void placeSftp(GridContent content) {
        TabPane host = WindowManager.get().focusedTabPane();
        if (host == null) {
            host = tabPane;
        }
        PaneGrid grid = host.currentGrid();
        if (grid != null && grid.openContentInBestSplit(content)) {
            host.decorateTab(grid);
            return;
        }
        PaneGrid fresh = host.newGrid();
        host.insertGrid(fresh);
        fresh.initEmpty();
        fresh.placeContentInActive(content);
        host.decorateTab(fresh);
    }

    // ---- RDP ----

    /**
     * Opens a saved RDP session. The pane is placed at once (showing "Connecting…") and connects
     * itself, so unlike SSH there is no async connect-then-place: a failure leaves the pane in place
     * with Reconnect / Close rather than an error dialog over an empty tab. A new tab is the default,
     * since a desktop wants the room; a split falls back to a new tab when the grid is full.
     */
    private void openRdpSession(RdpSessionConfig cfg, OpenMode mode) {
        RdpPane pane = newRdpPane(cfg);
        PaneGrid grid = tabPane.currentGrid();
        switch (mode) {
            case ACTIVE -> {
                if (grid != null) {
                    grid.placeContentInActive(pane);
                    tabPane.decorateTab(grid);
                } else {
                    openContentInNewTab(pane);
                }
            }
            case SPLIT_COLUMN, SPLIT_ROW -> {
                if (grid != null && grid.openContentInBestSplit(pane)) {
                    tabPane.decorateTab(grid);
                } else {
                    openContentInNewTab(pane);
                }
            }
            default -> openContentInNewTab(pane);
        }
        pane.start();
    }

    private void openContentInNewTab(GridContent content) {
        tabPane.openContentInNewTab(content);
    }

    @Override
    public RdpPane newRdpPane(RdpSessionConfig cfg) {
        return new RdpPane(cfg, rdpServices());
    }

    /** Created on first RDP use, so nothing RDP-related is read or located at startup. */
    private RdpPane.Services rdpServices() {
        if (rdpServices == null) {
            rdpServices = new RdpPane.Services(credentialResolver, RdpKnownHosts.load(),
                    RdpHelperLocator::locate, this::openRdpSshForward,
                    () -> keymap.strokeFor(TermAction.TOGGLE_FULL_SCREEN));
        }
        return rdpServices;
    }

    /**
     * RDP through a saved SSH session: connects that session (its jump hosts, keys, agent and saved
     * password, exactly as a tunnel does; see {@link #startTunnel}) and opens a loopback forward to
     * {@code destHost:destPort} as seen from the SSH server. Credentials on the EDT, the connect
     * off it; one callback, on the EDT.
     */
    private void openRdpSshForward(String sshSessionId, String destHost, int destPort,
                                   Consumer<LocalForward> onReady, Consumer<Throwable> onFailure) {
        SshSessionConfig cfg = findSshSession(sshSessionId);
        if (cfg == null) {
            onFailure.accept(new IOException("The SSH session this RDP session connects through no "
                    + "longer exists. Choose another one on the Gateway tab of the session's settings."));
            return;
        }
        String password = credentialResolver.resolvePassword(cfg);
        List<SshConnect.HostHop> jumpHosts = credentialResolver.resolveJumpHosts(cfg);
        String effectiveUser = sessionStore.effectiveUser(cfg);
        String effectiveKeyPath = sessionStore.effectiveKeyPath(cfg);
        SshConnect.PassphraseProvider passphrases = credentialResolver.keyPassphraseProvider(cfg, effectiveKeyPath);
        SshConnect.InteractiveAuth interactive = connectionService.interactiveAuth(cfg);
        // The tunnel's only job is to stay up while a desktop may sit idle for a long time, so it
        // always gets a heartbeat: the SSH session's own interval, or a minute when that is off.
        int configured = sessionStore.effectiveKeepAliveSeconds(cfg);
        int keepAlive = configured > 0 ? configured : 60;
        new SwingWorker<LocalForward, Void>() {
            @Override
            protected LocalForward doInBackground() throws Exception {
                SshConnect.Connected connected = SshConnect.open(jumpHosts,
                        new SshConnect.HostHop(cfg.getHost(), cfg.getPort(), effectiveUser,
                                password, effectiveKeyPath, cfg.getId()),
                        passphrases, interactive, keepAlive);
                return LocalForward.open(connected, destHost, destPort);
            }

            @Override
            protected void done() {
                try {
                    onReady.accept(get());
                } catch (java.util.concurrent.ExecutionException e) {
                    onFailure.accept(e.getCause() != null ? e.getCause() : e);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    onFailure.accept(e);
                }
            }
        }.execute();
    }

    /** Opens a detected WSL2 distribution (synchronously — it's a local pty, no network connect). */
    private void openWslSession(String distro, OpenMode mode) {
        if (mode == OpenMode.NEW_TAB) {
            addWslTab(distro);
            return;
        }
        PaneGrid grid = tabPane.currentGrid();
        if (grid == null) {
            return;
        }
        SessionFactory factory = SessionFactory.wsl(distro, wslErrorReporter());
        factory.create(session -> {
            switch (mode) {
                case ACTIVE -> grid.placeSessionInActive(session, factory);
                case SPLIT_COLUMN -> grid.splitColumnAndOpen(session, factory);
                case SPLIT_ROW -> grid.splitRowAndOpen(session, factory);
                default -> { }
            }
        });
    }

    /** Opens a WSL2 distribution in a fresh tab titled with the distro name. */
    private void addWslTab(String distro) {
        SessionFactory factory = SessionFactory.wsl(distro, wslErrorReporter());
        factory.create(session -> {
            PaneGrid grid = tabPane.newGrid();
            tabPane.insertGrid(grid);
            // The tab keeps its generic "Terminal N" base title (for any plain shell split into it);
            // decorateTab names the WSL pane itself from the session (the distro).
            grid.initEmpty();
            grid.placeSessionInActive(session, factory);
        });
    }

    /** Reports a WSL-launch failure through the richer {@link ErrorDialog}, parented on the frame. */
    private BiConsumer<String, Throwable> wslErrorReporter() {
        return (header, error) -> ErrorDialog.show(frame, "jterm", header, error);
    }

    /** Connect an SSH session off the EDT, then hand the live session to {@code onConnected} on the EDT. */
    @Override
    public void connectAsync(SshSessionConfig cfg, Consumer<SshSession> onConnected, Runnable onError) {
        connectionService.connectAsync(cfg, onConnected, onError);
    }

    // ---- tunneling ----

    /** Opens the SSH tunnel manager, wiring start/stop back through this window's SSH connect path. */
    private void openTunnelManager() {
        TunnelManagerDialog.show(frame, sessionStore,
                this::startTunnel,
                id -> TunnelManager.get().stop(id));
    }

    /**
     * Starts {@code tunnel} by opening a dedicated SSH connection (no shell) to its referenced
     * session and attaching the forward. Credentials are resolved on the EDT (may prompt/unlock the
     * vault), then the blocking connect runs off it; {@code onDone} (may be {@code null}) runs on
     * the EDT once the attempt finishes, succeed or fail.
     */
    private void startTunnel(TunnelConfig tunnel, Runnable onDone) {
        SshSessionConfig cfg = findSshSession(tunnel.getSshSessionId());
        if (cfg == null) {
            JOptionPane.showMessageDialog(frame,
                    "The SSH session for tunnel \"" + tunnel.getName() + "\" no longer exists.",
                    "Tunneling", JOptionPane.WARNING_MESSAGE);
            if (onDone != null) {
                onDone.run();
            }
            return;
        }
        String password = credentialResolver.resolvePassword(cfg);
        List<SshConnect.HostHop> jumpHosts = credentialResolver.resolveJumpHosts(cfg);
        String effectiveUser = sessionStore.effectiveUser(cfg);
        String effectiveKeyPath = sessionStore.effectiveKeyPath(cfg);
        SshConnect.PassphraseProvider passphrases = credentialResolver.keyPassphraseProvider(cfg, effectiveKeyPath);
        SshConnect.InteractiveAuth interactive = connectionService.interactiveAuth(cfg);
        new SwingWorker<SshConnect.Connected, Void>() {
            @Override
            protected SshConnect.Connected doInBackground() throws Exception {
                return SshConnect.open(jumpHosts,
                        new SshConnect.HostHop(cfg.getHost(), cfg.getPort(), effectiveUser,
                                password, effectiveKeyPath, cfg.getId()),
                        passphrases, interactive);
            }

            @Override
            protected void done() {
                try {
                    TunnelManager.get().start(tunnel, get());
                } catch (Exception e) {
                    Throwable cause = e.getCause() != null ? e.getCause() : e;
                    ErrorDialog.show(frame, "Tunneling",
                            "Failed to start tunnel \"" + tunnel.getName() + "\":", cause);
                }
                if (onDone != null) {
                    onDone.run();
                }
            }
        }.execute();
    }

    /** Starts every tunnel flagged auto-start (best-effort, on launch). */
    private void startAutoStartTunnels() {
        for (TunnelConfig t : TunnelStore.get().tunnels()) {
            if (t.isAutoStart()) {
                startTunnel(t, null);
            }
        }
    }

    /** Finds a saved SSH session by id anywhere in the sidebar tree, or {@code null}. */
    private SshSessionConfig findSshSession(String id) {
        if (id == null) {
            return null;
        }
        return findSshSession(sessionStore.root(), id);
    }

    private static SshSessionConfig findSshSession(FolderNode folder, String id) {
        for (SessionNode node : folder.getChildren()) {
            if (node instanceof SshSessionConfig ssh && id.equals(ssh.getId())) {
                return ssh;
            }
            if (node instanceof FolderNode child) {
                SshSessionConfig found = findSshSession(child, id);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    // ---- shortcuts ----

    private void installShortcutDispatcher() {
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(e -> {
            if (e.getID() != KeyEvent.KEY_PRESSED || shortcutCaptureActive) {
                return false; // let the shortcut editor capture keys while it's recording
            }
            // An RDP pane owns the keyboard: jterm claims only Ctrl+Shift+… strokes there, so
            // Ctrl+T, Ctrl+W, Ctrl+C, the F-keys and macro hotkeys reach the remote desktop.
            java.awt.Component focusOwner = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
            if (RdpPane.forFocusOwner(focusOwner) != null && !RdpKeyMap.jtermMayClaim(e.getModifiersEx())) {
                return false;
            }
            // Full screen there is no visible tab or grid: only leaving full screen and Send
            // Ctrl+Alt+Del are claimed, and every other stroke (macro hotkeys too) goes to the remote
            // desktop instead of acting on a window out of sight.
            if (RdpPane.inFullScreen(focusOwner)) {
                TermAction fsAction = keymap.actionFor(KeyStroke.getKeyStrokeForEvent(e));
                return fsAction != null && fsAction.availableInRdpFullScreen() && handle(fsAction);
            }
            // A stopped pane claims bare Return / R / S so those actions work wherever focus sits in
            // the pane (e.g. on the dead terminal), not only on the small "Session stopped" strip.
            // Restricted to no Ctrl/Alt/Meta so real shortcuts (Ctrl+R, …) are untouched; only fires
            // while the active pane is genuinely stopped, so live typing is unaffected. Text fields
            // are exempt: this dispatcher sees every window, and swallowing bare letters would eat
            // them out of the Quick Connect field (or any dialog's inputs) whenever a pane is dead.
            if ((e.getModifiersEx() & (KeyEvent.CTRL_DOWN_MASK | KeyEvent.ALT_DOWN_MASK | KeyEvent.META_DOWN_MASK)) == 0
                    && !(KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner()
                            instanceof JTextComponent)) {
                int kc = e.getKeyCode();
                if (kc == KeyEvent.VK_R || kc == KeyEvent.VK_S || kc == KeyEvent.VK_ENTER) {
                    TabPane stoppedHost = WindowManager.get().focusedTabPane();
                    PaneGrid stoppedGrid = stoppedHost != null ? stoppedHost.currentGrid() : null;
                    if (stoppedGrid != null && stoppedGrid.activePane() instanceof TerminalPane p
                            && p.isStopped() && p.handleStoppedKey(kc)) {
                        return true; // consume so JediTerm / menu accelerators don't also fire
                    }
                }
            }
            KeyStroke stroke = KeyStroke.getKeyStrokeForEvent(e);
            TermAction action = keymap.actionFor(stroke);
            if (action == null) {
                // No keymap action: a macro may claim this stroke (conflicts are prevented at
                // assignment time, so a stroke never maps to both an action and a macro).
                Macro macro = MacroLibrary.get().byHotkey(stroke.toString());
                if (macro != null) {
                    runMacroOnActivePane(macro);
                    return true;
                }
                // Built-in main-row aliases for the numpad font shortcuts (Ctrl+= / Ctrl+- / Ctrl+0).
                // The numpad strokes above are the configurable defaults; these convenience aliases
                // are recognised in addition and aren't shown in the keymap editor.
                TermAction alias = mainRowFontAlias(e);
                if (alias != null) {
                    handle(alias);
                    return true;
                }
                return false;
            }
            // Consume so JediTerm / menu accelerators don't also fire — but only when the action
            // actually applied. A consumed KEY_PRESSED is gone for good: JediTerm encodes control
            // keys from KEY_PRESSED only and ignores ISO control characters on KEY_TYPED, so a
            // stroke swallowed here never reaches the program in the pane. Open SFTP, back when it
            // was on Ctrl+F, used to vanish that way on a local shell, leaving vim and less without
            // their page-down.
            return handle(action);
        });
    }

    /**
     * Maps the main-row font shortcuts (Ctrl+= / Ctrl++ to increase, Ctrl+- to decrease, Ctrl+0 to
     * reset) to their font actions, or {@code null} if {@code e} isn't one. These are fixed aliases
     * for the configurable numpad bindings; we match on key code so a US-layout Ctrl+= works without
     * Shift. Only fires with Ctrl held and no Alt/Meta, so it won't shadow other shortcuts.
     */
    private static TermAction mainRowFontAlias(KeyEvent e) {
        if (!e.isControlDown() || e.isAltDown() || e.isMetaDown()) {
            return null;
        }
        return switch (e.getKeyCode()) {
            case KeyEvent.VK_EQUALS, KeyEvent.VK_PLUS -> TermAction.FONT_INCREASE;
            case KeyEvent.VK_MINUS -> TermAction.FONT_DECREASE;
            case KeyEvent.VK_0 -> TermAction.FONT_RESET;
            default -> null;
        };
    }

    /**
     * Routes a bound action. Tab/pane/grid actions target whichever window currently has focus (the
     * main window or a detached one); the sidebar-only actions act on the main window's sidebar.
     *
     * @return whether the action applied to the current focus. {@code false} means the keystroke
     *         should be left for the focused component — today only {@link TermAction#OPEN_SFTP}
     *         on a non-SSH pane, where the key is meaningful to the program in the terminal. The
     *         other actions' silent no-ops (no focused grid, sidebar closed) are reported as
     *         handled: there is no terminal under focus for the key to be useful to.
     */
    private boolean handle(TermAction action) {
        TabPane active = WindowManager.get().focusedTabPane();
        PaneGrid grid = active != null ? active.currentGrid() : null;
        switch (action) {
            case NEW_TAB -> {
                if (active != null) {
                    active.addTab();
                }
            }
            case CLOSE_TAB -> {
                if (active != null) {
                    active.closeCurrentTab();
                }
            }
            case SPLIT_COLUMN -> {
                if (grid != null) {
                    grid.splitColumn();
                }
            }
            case SPLIT_ROW -> {
                if (grid != null) {
                    grid.splitRow();
                }
            }
            case CLOSE_PANE -> {
                if (grid != null) {
                    grid.closeActivePane();
                }
            }
            case OPEN_LOCAL -> openLocalInFocused();
            case QUICK_CONNECT -> focusQuickConnect();
            case OPEN_SFTP -> {
                return openSftpForActivePane();
            }
            case OPEN_TUNNELS -> openTunnelManager();
            case TOGGLE_THEME -> ThemeManager.get().toggle();
            case TOGGLE_SIDEBAR -> toggleSidebar();
            case TOGGLE_BROADCAST -> {
                if (grid != null) {
                    grid.toggleBroadcast();
                }
            }
            // Selection-driven sidebar actions: no-ops while the sidebar is closed, so they can't
            // reorder or duplicate against a selection the user can't see.
            case MOVE_SESSION_UP -> {
                if (sidebarActive()) {
                    sidebar.moveSelectedUp();
                }
            }
            case MOVE_SESSION_DOWN -> {
                if (sidebarActive()) {
                    sidebar.moveSelectedDown();
                }
            }
            case DUPLICATE_SESSION -> {
                if (sidebarActive()) {
                    sidebar.duplicateSelected();
                }
            }
            case DUPLICATE_PANE_SPLIT -> {
                if (grid != null) {
                    grid.duplicateActivePane(false);
                }
            }
            case DUPLICATE_PANE_TAB -> {
                if (grid != null) {
                    grid.duplicateActivePane(true);
                }
            }
            case RENAME_PANE -> {
                // A content that cannot be renamed (SFTP, an empty cell) lets the key through.
                GridContent c = grid != null ? grid.activeContent() : null;
                return c != null && c.canRename() && c.promptRename();
            }
            case MOVE_TAB_LEFT -> {
                if (active != null) {
                    active.moveSelectedTab(-1);
                }
            }
            case MOVE_TAB_RIGHT -> {
                if (active != null) {
                    active.moveSelectedTab(1);
                }
            }
            case DUPLICATE_TAB -> {
                if (active != null) {
                    active.duplicateSelectedTab();
                }
            }
            case DETACH_TAB -> {
                if (active != null) {
                    active.detachSelectedTab();
                }
            }
            case ATTACH_TAB -> {
                if (active != null) {
                    active.attachSelectedToMain();
                }
            }
            case FONT_INCREASE -> {
                if (grid != null && grid.activePane() instanceof TerminalPane p) {
                    p.increaseFontSize();
                }
            }
            case FONT_DECREASE -> {
                if (grid != null && grid.activePane() instanceof TerminalPane p) {
                    p.decreaseFontSize();
                }
            }
            case FONT_RESET -> {
                if (grid != null && grid.activePane() instanceof TerminalPane p) {
                    p.resetFontSize();
                }
            }
            case SEND_CTRL_ALT_DEL -> {
                // Only a connected RDP pane takes it; anywhere else the stroke is let through.
                RdpPane p = focusedRdpPane(grid);
                return p != null && p.sendCtrlAltDel();
            }
            case TOGGLE_FULL_SCREEN -> {
                // Likewise: only an RDP pane, connected (to enter) or full screen (to leave).
                RdpPane p = focusedRdpPane(grid);
                return p != null && p.toggleFullScreen();
            }
        }
        return true;
    }

    /**
     * The RDP pane an RDP action is for: the one holding keyboard focus (also when its desktop is in
     * a full-screen window, where there is no focused tab pane), else the active cell of the focused
     * grid (a menu click).
     */
    private static RdpPane focusedRdpPane(PaneGrid grid) {
        RdpPane p = RdpPane.forFocusOwner(KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner());
        if (p != null) {
            return p;
        }
        return grid != null && grid.activeContent() instanceof RdpPane active ? active : null;
    }

    // ---- menu ----

    private JMenuBar buildMenuBar() {
        JMenuBar bar = new JMenuBar();

        JMenu file = new JMenu("File");
        file.add(menuItem("New Tab", TermAction.NEW_TAB));
        file.add(menuItem("Close Tab", TermAction.CLOSE_TAB));
        file.add(menuItem("Duplicate Tab", TermAction.DUPLICATE_TAB));
        file.add(menuItem("Detach Tab to New Window", TermAction.DETACH_TAB));
        file.add(menuItem("Move Tab Left", TermAction.MOVE_TAB_LEFT));
        file.add(menuItem("Move Tab Right", TermAction.MOVE_TAB_RIGHT));
        file.addSeparator();
        JMenuItem exportSessions = new JMenuItem("Export Sessions…");
        exportSessions.addActionListener(e -> sidebar.exportRootSessions());
        file.add(exportSessions);
        JMenuItem importSessions = new JMenuItem("Import Sessions…");
        importSessions.addActionListener(e -> sidebar.importRootSessions());
        file.add(importSessions);
        JMenuItem exportMacros = new JMenuItem("Export Macros…");
        exportMacros.addActionListener(e -> MacroTransfer.export(frame,
                new ArrayList<>(MacroLibrary.get().macros())));
        file.add(exportMacros);
        JMenuItem importMacros = new JMenuItem("Import Macros…");
        importMacros.addActionListener(e -> {
            if (MacroTransfer.importMacros(frame, keymap)) {
                // The Macros menu lists every macro by name, so it has to be rebuilt after an import.
                frame.setJMenuBar(buildMenuBar());
                frame.revalidate();
            }
        });
        file.add(importMacros);
        file.addSeparator();
        JMenuItem quit = new JMenuItem("Quit");
        quit.addActionListener(e -> {
            if (quitHandler != null) {
                quitHandler.quitFromMenu(frame::dispose); // macOS: asks first, like Cmd+Q
                return;
            }
            shutdown();
            frame.dispose();
        });
        file.add(quit);

        JMenu terminal = new JMenu("Terminal");
        terminal.add(menuItem("Open Local Shell", TermAction.OPEN_LOCAL));
        terminal.add(menuItem("Split Column", TermAction.SPLIT_COLUMN));
        terminal.add(menuItem("Split Row", TermAction.SPLIT_ROW));
        terminal.add(menuItem("Close Pane", TermAction.CLOSE_PANE));
        terminal.addSeparator();
        terminal.add(menuItem("Duplicate Pane to Split", TermAction.DUPLICATE_PANE_SPLIT));
        terminal.add(menuItem("Duplicate Pane to Tab", TermAction.DUPLICATE_PANE_TAB));
        terminal.addSeparator();
        terminal.add(menuItem("Rename Connection…", TermAction.RENAME_PANE));
        terminal.addSeparator();
        terminal.add(menuItem("Send Ctrl+Alt+Del (RDP)", TermAction.SEND_CTRL_ALT_DEL));

        JMenu ssh = new JMenu("SSH");
        ssh.add(menuItem("Open SFTP Browser", TermAction.OPEN_SFTP));
        ssh.add(menuItem("Tunneling…", TermAction.OPEN_TUNNELS));
        ssh.addSeparator();
        JMenuItem agentKeys = new JMenuItem("Show Agent Keys…");
        agentKeys.addActionListener(e -> showAgentKeys());
        ssh.add(agentKeys);

        JMenu settings = new JMenu("Settings");
        settings.add(menuItem("Toggle Light/Dark", TermAction.TOGGLE_THEME));
        settings.addSeparator();
        JMenuItem shortcuts = new JMenuItem("Keyboard Shortcuts…");
        shortcuts.addActionListener(e -> openShortcutsEditor());
        settings.add(shortcuts);
        JMenuItem prefsDialog = new JMenuItem("Preferences…");
        prefsDialog.addActionListener(e -> PreferencesDialog.show(frame));
        settings.add(prefsDialog);

        JMenu view = new JMenu("View");
        // Seeded from the live split rather than a remembered field: buildMenuBar() is re-run
        // wholesale when the keymap or the macro list changes.
        sidebarMenuItem = checkMenuItem("Sessions Sidebar", TermAction.TOGGLE_SIDEBAR,
                split == null || split.isSidebarVisible());
        view.add(sidebarMenuItem);
        view.addSeparator();
        view.add(menuItem("Full Screen (RDP)", TermAction.TOGGLE_FULL_SCREEN));

        JMenu help = new JMenu("Help");
        JMenuItem manual = new JMenuItem("User Manual…");
        manual.addActionListener(e -> openInBrowser(MANUAL_URL));
        help.add(manual);
        JMenuItem checkUpdates = new JMenuItem("Check for Updates…");
        checkUpdates.addActionListener(e -> checkForUpdatesNow());
        help.add(checkUpdates);
        help.addSeparator();
        JMenuItem about = new JMenuItem("About " + AppInfo.name() + "…");
        about.addActionListener(e -> showAboutDialog());
        help.add(about);
        JMenuItem licenses = new JMenuItem("Third-Party Licenses…");
        licenses.addActionListener(e -> showThirdPartyLicenses());
        help.add(licenses);

        bar.add(file);
        bar.add(terminal);
        bar.add(ssh);
        bar.add(buildMacrosMenu());
        bar.add(settings);
        bar.add(view);
        bar.add(help);
        return bar;
    }

    /**
     * Help &rarr; Check for Updates: an explicit, one-off check.
     *
     * <p>Unlike the scheduled check this ignores the once-a-day throttle and any skipped version,
     * runs even when automatic checks are switched off, and <b>always reports a result</b> —
     * including "you're up to date" and network failures. The user asked, so silence would read
     * as the menu item being broken.</p>
     */
    private void checkForUpdatesNow() {
        String current = AppInfo.version();
        new SwingWorker<Optional<ReleaseInfo>, Void>() {
            @Override
            protected Optional<ReleaseInfo> doInBackground() throws IOException {
                return UpdateChecker.fetchLatest(current);
            }

            @Override
            protected void done() {
                Optional<ReleaseInfo> release;
                try {
                    release = get();
                } catch (Exception e) {
                    Throwable cause = e.getCause() != null ? e.getCause() : e;
                    ErrorDialog.show(frame, "Check for Updates",
                            "Could not reach GitHub to check for a newer release:", cause);
                    return;
                }
                if (release.isPresent()
                        && AppVersion.isUpgrade(current, release.get().tagName())) {
                    UpdateAvailableDialog.show(frame, current, release.get());
                } else {
                    JOptionPane.showMessageDialog(frame,
                            "You are running the latest version of " + AppInfo.name()
                                    + " (" + current + ").",
                            "Check for Updates", JOptionPane.INFORMATION_MESSAGE);
                }
            }
        }.execute();
    }

    /**
     * Modal "About" dialog: application name, build version, author, and the GNU GPL notice
     * the FSF recommends presenting in a GUI "about box".
     */
    private void showAboutDialog() {
        String message = "<html><b>" + AppInfo.name() + "</b><br>"
                + "Version " + AppInfo.version() + "<br><br>"
                + "Copyright &copy; 2026 " + AppInfo.author() + "<br><br>"
                + "This program is free software: you can redistribute it and/or modify it<br>"
                + "under the terms of the GNU General Public License as published by the<br>"
                + "Free Software Foundation, either version 3 of the License, or (at your<br>"
                + "option) any later version.<br><br>"
                + "This program comes with ABSOLUTELY NO WARRANTY. See the GNU General<br>"
                + "Public License for more details &lt;https://www.gnu.org/licenses/&gt;.<br><br>"
                + "Report issues at <a href=\"" + ISSUES_URL + "\">" + ISSUES_URL + "</a><br><br>"
                + "See <b>Help &rarr; Third-Party Licenses</b> for bundled components.</html>";
        JOptionPane.showMessageDialog(
                frame, hyperlinkPane(message), "About " + AppInfo.name(),
                JOptionPane.INFORMATION_MESSAGE);
    }

    /** Project issue tracker, linked from the About dialog. */
    private static final String ISSUES_URL = "https://github.com/drecaise/jterm/issues";

    /** Online user manual, linked from the Help menu. */
    private static final String MANUAL_URL = "https://drecaise.github.io/jterm/";

    /**
     * Builds an HTML-rendering component whose {@code <a href>} links open in the system browser.
     * A {@link JEditorPane} (unlike the {@link JLabel} {@link JOptionPane} uses for HTML strings)
     * supports hyperlink activation, while still inheriting the dialog's look via the label font.
     */
    private JEditorPane hyperlinkPane(String html) {
        JEditorPane pane = new JEditorPane("text/html", html);
        pane.setEditable(false);
        pane.setOpaque(false);
        pane.setBorder(null);
        Font font = UIManager.getFont("Label.font");
        if (font != null) {
            pane.putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, Boolean.TRUE);
            pane.setFont(font);
        }
        pane.addHyperlinkListener(e -> {
            if (e.getEventType() == HyperlinkEvent.EventType.ACTIVATED) {
                openInBrowser(e.getURL() != null ? e.getURL().toString() : e.getDescription());
            }
        });
        return pane;
    }

    /** Opens {@code url} in the host's default browser (see {@link BrowserLauncher}). */
    private void openInBrowser(String url) {
        BrowserLauncher.open(frame, url);
    }

    /**
     * Modal, scrollable dialog listing the bundled open-source libraries and their licenses.
     * The text is read from {@code /third-party-licenses.txt} on the classpath.
     */
    private void showThirdPartyLicenses() {
        String text;
        try (InputStream in = MainWindow.class.getResourceAsStream("/third-party-licenses.txt")) {
            text = in != null
                    ? new String(in.readAllBytes(), StandardCharsets.UTF_8)
                    : "Third-party license information is unavailable.";
        } catch (Exception ex) {
            text = "Third-party license information is unavailable.";
        }

        JTextArea area = new JTextArea(text);
        area.setEditable(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setFont(new Font(Font.MONOSPACED, Font.PLAIN, UIScale.scale(12)));
        area.setCaretPosition(0);

        JScrollPane scroll = new JScrollPane(area);
        scroll.setPreferredSize(UIScale.scale(new Dimension(640, 480)));

        JDialog dialog = new JDialog(frame, "Third-Party Licenses", true);
        dialog.getContentPane().add(scroll, BorderLayout.CENTER);
        dialog.pack();
        dialog.setLocationRelativeTo(frame);
        dialog.setVisible(true);
    }

    /**
     * The Macros menu: one item per saved macro (runs it on the active pane), then
     * "Manage Macros…" to edit the collection. Rebuilt with the menu bar so it reflects the
     * current {@link MacroLibrary}.
     */
    private JMenu buildMacrosMenu() {
        JMenu macros = new JMenu("Macros");
        List<Macro> all = MacroLibrary.get().macros();
        for (Macro macro : all) {
            JMenuItem item = new JMenuItem(macro.getName());
            item.addActionListener(e -> runMacroOnActivePane(macro));
            macros.add(item);
        }
        if (!all.isEmpty()) {
            macros.addSeparator();
        }
        JMenuItem manage = new JMenuItem("Manage Macros…");
        manage.addActionListener(e -> openMacroManager());
        macros.add(manage);
        return macros;
    }

    /**
     * Runs a macro on the focused window's active pane (broadcasting connector, so broadcast
     * applies). The single choke point for both the Macros menu and the global hotkey dispatcher,
     * which is why the decryption of an encrypted macro belongs here: it happens on the EDT, once
     * per invocation, and a cancelled unlock simply does nothing.
     */
    private void runMacroOnActivePane(Macro macro) {
        TabPane host = WindowManager.get().focusedTabPane();
        PaneGrid grid = host != null ? host.currentGrid() : null;
        if (grid == null) {
            return;
        }
        TerminalPane pane = grid.activePane();
        if (pane == null) {
            return;
        }
        Macro plain = resolveMacro(macro);
        if (plain != null) {
            MacroRunner.run(plain.getName(), plain.getSteps(), pane.inputConnector());
        }
    }

    /**
     * A decrypted copy of {@code macro}, unlocking the vault if needed. Returns {@code null} when the
     * user cancels the unlock — pressing a macro hotkey and then dismissing the password prompt
     * should be a no-op, not an error dialog.
     */
    private Macro resolveMacro(Macro macro) {
        if (!macro.isSealed()) {
            return macro;
        }
        if (!VaultManager.get().ensureUnlocked(frame)) {
            return null;
        }
        try {
            return MacroCrypto.resolved(macro, VaultManager.get().vault());
        } catch (VaultException e) {
            ErrorDialog.show(frame, "Macros", "Could not decrypt macro \"" + macro.getName() + "\":", e);
            return null;
        }
    }

    /**
     * Opens the macro manager with the global shortcut dispatcher suppressed, so the hotkey
     * recorder inside captures combinations instead of firing their actions (same mechanism as
     * the keyboard-shortcuts editor). Rebuilds the menu afterwards to reflect any changes.
     */
    private void openMacroManager() {
        shortcutCaptureActive = true;
        try {
            MacroManagerDialog.show(frame, keymap);
        } finally {
            shortcutCaptureActive = false;
        }
        frame.setJMenuBar(buildMenuBar());
        frame.revalidate();
    }

    /**
     * Opens the (modal) shortcut editor with the global terminal-shortcut dispatcher suppressed,
     * so pressing a bound combination is captured as the new binding instead of firing its action.
     */
    private void openShortcutsEditor() {
        shortcutCaptureActive = true;
        try {
            ShortcutsDialog.show(frame, keymap, this::onKeymapChanged);
        } finally {
            shortcutCaptureActive = false;
        }
    }

    /** After the keymap is edited: rebuild the menu (accelerators) and refresh the "+" tooltip. */
    private void onKeymapChanged() {
        frame.setJMenuBar(buildMenuBar());
        frame.revalidate();
        tabPane.refreshNewTabTooltip();
    }

    /** Lists the keys the app can use from the ssh-agent (read off the EDT, shown on it). */
    private void showAgentKeys() {
        new SwingWorker<List<AgentSupport.AgentKey>, Void>() {
            private Exception failure;

            @Override
            protected List<AgentSupport.AgentKey> doInBackground() {
                try {
                    return AgentSupport.listIdentities();
                } catch (Exception e) {
                    failure = e;
                    return null;
                }
            }

            @Override
            protected void done() {
                if (failure != null) {
                    ErrorDialog.show(frame, "SSH Agent",
                            "Could not read keys from the ssh-agent. Is it running, and have you "
                                    + "added a key (ssh-add)?", failure);
                    return;
                }
                try {
                    AgentKeysDialog.show(frame, get());
                } catch (Exception e) {
                    LOG.debug("failed to show agent keys dialog", e);
                }
            }
        }.execute();
    }

    /**
     * Menu item showing the bound accelerator for discoverability. The actual handling
     * is done by the global dispatcher (which consumes the event first), so no listener
     * is attached here to avoid double-firing.
     */
    private JMenuItem menuItem(String label, TermAction action) {
        JMenuItem item = new JMenuItem(label);
        item.setAccelerator(keymap.strokeFor(action));
        item.setEnabled(true);
        item.addActionListener(e -> handle(action));
        return item;
    }

    /**
     * Checkbox variant of {@link #menuItem} for actions that toggle a visible state. The check mark
     * is driven by the model — {@code selected} seeds it and the owning state's change callback
     * re-syncs it, so a toggle from the shortcut or the divider keeps the menu honest. Clicking the
     * item flips its own state first, but the callback then sets it from the model, so the two
     * always agree.
     */
    private JCheckBoxMenuItem checkMenuItem(String label, TermAction action, boolean selected) {
        JCheckBoxMenuItem item = new JCheckBoxMenuItem(label, selected);
        item.setAccelerator(keymap.strokeFor(action));
        item.addActionListener(e -> handle(action));
        return item;
    }
}
