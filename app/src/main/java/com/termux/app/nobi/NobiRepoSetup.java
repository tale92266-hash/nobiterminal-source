package com.termux.app.nobi;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;

import com.termux.R;
import com.termux.app.TermuxService;
import com.termux.shared.logger.Logger;
import com.termux.shared.shell.command.ExecutionCommand.Runner;
import com.termux.shared.termux.TermuxConstants;
import com.termux.shared.termux.TermuxConstants.TERMUX_APP.TERMUX_SERVICE;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * v23: "Auto repo setup on app open" — all nineteen Nobi repos, visible apt update.
 *
 * On app open, after bootstrap is complete, makes sure the NobiTerminal
 * apt repositories are configured, without ever blocking the UI thread
 * and without depending on the manual one-paste setup block:
 *
 * - $PREFIX/etc/apt/sources.list.d/nobi1.list .. nobi19.list must contain
 *   exactly the NobiTerminal repo lines below. Only a file that is missing
 *   or whose content differs is (re)written. All nineteen repos exist; v31.5 extends the v23 ten-repo setup to 1-19.
 * - Lines in $PREFIX/etc/apt/sources.list that serve the official
 *   Termux repositories (whose debs carry com.termux paths and can
 *   never install under NobiTerminal) are commented out with '#'.
 *   Before that first rewrite, the original file is copied to
 *   sources.list.nobi-backup; an existing backup is never overwritten.
 * - NEW in v23: official Termux lines in any other *.list file under
 *   sources.list.d (except the nobi files themselves) are commented out
 *   the same way. Those files are never deleted and no backup is made
 *   for them — the lines are only commented, so removing the '#' brings
 *   them back.
 *
 * State is derived from the files themselves on every open, plus one
 * boolean preference (apt update done): if all nineteen nobi files are already
 * correct, no official Termux line is left uncommented anywhere, and a
 * previous apt update already succeeded, nothing is written and no
 * `apt update` runs, so a normal app open costs only a few small reads.
 *
 * When anything was fixed (or a previous apt update never succeeded),
 * `apt update` runs VISIBLY: a new terminal session opens running a
 * small setup script that prints the setup steps and the live apt output,
 * exactly like the user running the command themselves. The script
 * retries a failed update 3 times on its own (5s, 15s, 30s gaps) and
 * reports the outcome back through marker files in $PREFIX/tmp. A
 * a single repo 404 is NOT a failure: the update counts as done as soon as
 * any Nobi repo index is fetched or confirmed current (a Hit:/Get: line
 * for tale92266-hash.github.io in the apt output). If all three retries
 * fail, a Retry / Later dialog is shown; Retry re-runs the whole setup,
 * Later dismisses it and the next app open retries.
 *
 * No new dependency, no existing preference key is changed, and every
 * user-visible string is English (string resources). This class is the
 * dex marker for the feature: its name, NobiRepoSetup, is what a later
 * dex check should look for.
 */
public final class NobiRepoSetup {

    private static final String LOG_TAG = "NobiRepoSetup";

    /** Guards one in-flight run; reset when the background run ends. */
    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);

    private static final String[] NOBI_FILE_NAMES = {
        "nobi1.list",
        "nobi2.list",
        "nobi3.list",
        "nobi4.list",
        "nobi5.list",
        "nobi6.list",
        "nobi7.list",
        "nobi8.list",
        "nobi9.list",
        "nobi10.list",
        "nobi11.list",
        "nobi12.list",
        "nobi13.list",
        "nobi14.list",
        "nobi15.list",
        "nobi16.list",
        "nobi17.list",
        "nobi18.list",
        "nobi19.list"
    };

    private static final String[] NOBI_FILE_LINES = {
        "deb [trusted=yes] https://tale92266-hash.github.io/nobiterminal-repo ./",
        "deb [trusted=yes] https://tale92266-hash.github.io/nobiterminal-repo-2 ./",
        "deb [trusted=yes] https://tale92266-hash.github.io/nobiterminal-repo-3 ./",
        "deb [trusted=yes] https://tale92266-hash.github.io/nobiterminal-repo-4 ./",
        "deb [trusted=yes] https://tale92266-hash.github.io/nobiterminal-repo-5 ./",
        "deb [trusted=yes] https://tale92266-hash.github.io/nobiterminal-repo-6 ./",
        "deb [trusted=yes] https://tale92266-hash.github.io/nobiterminal-repo-7 ./",
        "deb [trusted=yes] https://tale92266-hash.github.io/nobiterminal-repo-8 ./",
        "deb [trusted=yes] https://tale92266-hash.github.io/nobiterminal-repo-9 ./",
        "deb [trusted=yes] https://tale92266-hash.github.io/nobiterminal-repo-10 ./",
        "deb [trusted=yes] https://tale92266-hash.github.io/nobiterminal-repo-11 ./",
        "deb [trusted=yes] https://tale92266-hash.github.io/nobiterminal-repo-12 ./",
        "deb [trusted=yes] https://tale92266-hash.github.io/nobiterminal-repo-13 ./",
        "deb [trusted=yes] https://tale92266-hash.github.io/nobiterminal-repo-14 ./",
        "deb [trusted=yes] https://tale92266-hash.github.io/nobiterminal-repo-15 ./",
        "deb [trusted=yes] https://tale92266-hash.github.io/nobiterminal-repo-16 ./",
        "deb [trusted=yes] https://tale92266-hash.github.io/nobiterminal-repo-17 ./",
        "deb [trusted=yes] https://tale92266-hash.github.io/nobiterminal-repo-18 ./",
        "deb [trusted=yes] https://tale92266-hash.github.io/nobiterminal-repo-19 ./"
    };

    /**
     * Host/path fragments that identify an official Termux apt source,
     * including third-party mirrors of it (v31.6: a mirror line such as
     * mirrors.nju.edu.cn/.../termux-main stayed active because only the
     * official hosts were matched, and apt then picked official debs
     * with com.termux paths that cannot install here).
     */
    private static final String[] OFFICIAL_TERMUX_FRAGMENTS = {
        "termux.dev",
        "dl.bintray.com/termux",
        "termux.net",
        "termux-main",
        "termux-root",
        "termux-x11",
        "/termux/apt",
        "mirrors."
    };

    private static final String BACKUP_FILE_NAME = "sources.list.nobi-backup";

    /** Private preferences: only the apt-update-done flag lives here. */
    private static final String PREFS_NAME = "NobiRepoSetup";
    // v31.7: bumped so existing installs re-run cleanup (incl. pkg wrapper)
    // and apt update once on open.
    private static final String PREF_APT_UPDATE_DONE = "apt_update_done_19repos_v3";

    /** Setup script + outcome markers, all under $PREFIX/tmp. */
    private static final String SETUP_SCRIPT_NAME = "nobi-repo-setup.sh";
    private static final String DONE_MARKER_NAME = "nobi-apt-update-done";
    private static final String FAILED_MARKER_NAME = "nobi-apt-update-failed";

    /** Visible session name shown in the terminal session drawer. */
    private static final String SESSION_SHELL_NAME = "Nobi Repo Setup";

    /** How long the background run waits for the visible session to report. */
    private static final long APT_UPDATE_WAIT_TIMEOUT_MS = 10 * 60 * 1000;
    private static final long APT_UPDATE_POLL_INTERVAL_MS = 2000;

    private NobiRepoSetup() {
    }

    /**
     * Starts the check on a background thread. Safe to call on every app
     * open: concurrent calls collapse into the one in-flight run, and a
     * run that finds everything already correct does no writes and runs
     * no command. Must only be called after bootstrap is complete, so
     * that $PREFIX already exists (see TermuxActivity).
     */
    public static void ensureAsync(Context context) {
        if (context == null) return;
        if (!RUNNING.compareAndSet(false, true)) return;
        Context rawAppContext = context.getApplicationContext();
        final Context appContext = rawAppContext != null ? rawAppContext : context;
        final WeakReference<Activity> activityRef =
            context instanceof Activity ? new WeakReference<>((Activity) context) : null;
        new Thread() {
            @Override
            public void run() {
                try {
                    boolean changed = ensureRepoFiles();
                    boolean aptDone = isAptUpdateDone(appContext);
                    if (changed || !aptDone) {
                        runVisibleAptUpdate(appContext, activityRef);
                    }
                } catch (Exception e) {
                    Logger.logError(LOG_TAG, "Auto repo setup failed: " + e.getMessage());
                } finally {
                    RUNNING.set(false);
                }
            }
        }.start();
    }

    /**
     * Writes only the nobi files that are missing/wrong and comments out
     * only official Termux lines in sources.list and in non-nobi *.list
     * files under sources.list.d. Returns true if any file was actually
     * changed.
     */
    private static boolean ensureRepoFiles() {
        boolean changed = false;

        File aptDir = new File(TermuxConstants.TERMUX_PREFIX_DIR_PATH, "etc/apt");
        File sourcesListDir = new File(aptDir, "sources.list.d");
        if (!sourcesListDir.isDirectory() && !sourcesListDir.mkdirs()) {
            Logger.logError(LOG_TAG, "Cannot create apt sources directory");
            return false;
        }

        for (int i = 0; i < NOBI_FILE_NAMES.length; i++) {
            File file = new File(sourcesListDir, NOBI_FILE_NAMES[i]);
            String expected = NOBI_FILE_LINES[i];
            String existing = readFileTrimmed(file);
            if (expected.equals(existing)) continue;
            try {
                writeFile(file, expected + "\n");
                changed = true;
            } catch (IOException e) {
                Logger.logError(LOG_TAG, "Cannot write " + file.getName() + ": " + e.getMessage());
            }
        }

        if (commentOutOfficialTermuxLines(new File(aptDir, "sources.list"), true)) changed = true;

        File[] listFiles = sourcesListDir.listFiles();
        if (listFiles != null) {
            for (File file : listFiles) {
                if (!file.isFile()) continue;
                if (!file.getName().endsWith(".list")) continue;
                if (file.getName().startsWith("nobi")) continue;
                if (commentOutOfficialTermuxLines(file, false)) changed = true;
            }
        }
        if (ensurePkgWrapper()) changed = true;
        return changed;
    }

    /** Marker inside the pkg wrapper script written by ensurePkgWrapper. */
    private static final String PKG_WRAPPER_MARKER = "NobiTerminal pkg wrapper v31.7";

    /**
     * v31.7: the stock `pkg` wrapper runs mirror selection on every
     * install and re-adds an official termux-main mirror, whose debs
     * (com.termux paths) then conflict with ours (krb5/openssh). Replace
     * $PREFIX/bin/pkg with a thin apt passthrough keeping the pkg
     * subcommands Sam uses; original backed up once as
     * pkg.nobi-original. termux-change-repo is neutralised the same way
     * (official mirrors can never work here). Idempotent: re-checked on
     * every app open, so a termux-tools upgrade overwriting pkg gets
     * re-wrapped next open.
     */
    private static boolean ensurePkgWrapper() {
        boolean changed = false;
        File binDir = new File(TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH);
        String wrapper =
            "#!/bin/sh\n" +
            "# " + PKG_WRAPPER_MARKER + " - apt passthrough, no mirror selection.\n" +
            "# Official Termux mirrors carry com.termux paths and conflict here;\n" +
            "# NobiTerminal repos (nobi1-nobi19) are the only sources.\n" +
            "# Original pkg backed up as pkg.nobi-original.\n" +
            "cmd=\"$1\"; [ $# -gt 0 ] && shift\n" +
            "case \"$cmd\" in\n" +
            "  install|in) exec apt install \"$@\" ;;\n" +
            "  uninstall|remove|rm) exec apt remove \"$@\" ;;\n" +
            "  reinstall) exec apt install --reinstall \"$@\" ;;\n" +
            "  upgrade|up) apt update && exec apt upgrade \"$@\" ;;\n" +
            "  update) exec apt update \"$@\" ;;\n" +
            "  search|se) exec apt search \"$@\" ;;\n" +
            "  show|sh) exec apt show \"$@\" ;;\n" +
            "  files) exec dpkg-query -L \"$@\" ;;\n" +
            "  list-installed) exec apt list --installed \"$@\" ;;\n" +
            "  list-all) exec apt list \"$@\" ;;\n" +
            "  autoclean) exec apt autoclean \"$@\" ;;\n" +
            "  clean) exec apt clean \"$@\" ;;\n" +
            "  download) exec apt download \"$@\" ;;\n" +
            "  ''|help|-h|--help) echo \"Usage: pkg <command> [packages]\"; echo \"Commands: install uninstall reinstall upgrade update search show files list-installed list-all autoclean clean download\" ;;\n" +
            "  *) echo \"pkg: unknown command '$cmd' (try: pkg help)\" >&2; exit 1 ;;\n" +
            "esac\n";
        changed |= installWrapper(new File(binDir, "pkg"), wrapper);
        String changeRepo =
            "#!/bin/sh\n" +
            "# " + PKG_WRAPPER_MARKER + " - official mirrors disabled.\n" +
            "echo \"NobiTerminal: repositories are managed automatically (nobi1-nobi19).\"\n" +
            "echo \"Official Termux mirrors cannot be used here.\"\n";
        changed |= installWrapper(new File(binDir, "termux-change-repo"), changeRepo);
        return changed;
    }

    /** Backs up the original once, then writes the wrapper executable. */
    private static boolean installWrapper(File target, String script) {
        if (!target.isFile()) return false;
        String existing = readFile(target);
        if (existing != null && existing.contains(PKG_WRAPPER_MARKER)) return false;
        File backup = new File(target.getParentFile(), target.getName() + ".nobi-original");
        try {
            if (!backup.exists()) copyFile(target, backup);
            writeFile(target, script);
            target.setExecutable(true, false);
            return true;
        } catch (IOException e) {
            Logger.logError(LOG_TAG, "Cannot wrap " + target.getName() + ": " + e.getMessage());
            return false;
        }
    }

    /**
     * Comments out uncommented official Termux lines in the given sources
     * file. Returns true only if the file was actually rewritten. When
     * backupFirst is true (only for sources.list itself), the original is
     * backed up to sources.list.nobi-backup first, but only when no backup
     * exists yet and only when a rewrite is really needed; if the backup
     * cannot be made, the original is left untouched rather than rewritten
     * without a way back. Other lines in the file are left exactly as
     * they are, and the file is never deleted.
     */
    private static boolean commentOutOfficialTermuxLines(File sourcesFile, boolean backupFirst) {
        if (sourcesFile == null || !sourcesFile.isFile()) return false;
        String content = readFile(sourcesFile);
        if (content == null) return false;
        String[] lines = content.split("\n", -1);
        boolean needsChange = false;
        for (String line : lines) {
            if (isOfficialTermuxLine(line)) {
                needsChange = true;
                break;
            }
        }
        if (!needsChange) return false;

        if (backupFirst) {
            File backup = new File(sourcesFile.getParentFile(), BACKUP_FILE_NAME);
            if (!backup.exists()) {
                try {
                    copyFile(sourcesFile, backup);
                } catch (IOException e) {
                    Logger.logError(LOG_TAG, "Cannot back up sources.list, leaving it unchanged: " + e.getMessage());
                    return false;
                }
            }
        }

        List<String> rewritten = new ArrayList<>();
        for (String line : lines) {
            rewritten.add(isOfficialTermuxLine(line) ? "#" + line : line);
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < rewritten.size(); i++) {
            if (i > 0) out.append("\n");
            out.append(rewritten.get(i));
        }
        if (!content.endsWith("\n") && out.length() > 0) {
            // Keep the file newline-terminated like a normal sources file.
            out.append("\n");
        }
        try {
            writeFile(sourcesFile, out.toString());
        } catch (IOException e) {
            Logger.logError(LOG_TAG, "Cannot rewrite " + sourcesFile.getName() + ": " + e.getMessage());
            return false;
        }
        return true;
    }

    /** True for an uncommented deb/deb-src line pointing at official Termux. */
    private static boolean isOfficialTermuxLine(String line) {
        if (line == null) return false;
        String trimmed = line.trim();
        if (trimmed.isEmpty() || trimmed.startsWith("#")) return false;
        String[] tokens = trimmed.split("\\s+");
        if (tokens.length < 2) return false;
        if (!"deb".equals(tokens[0]) && !"deb-src".equals(tokens[0])) return false;
        for (String token : tokens) {
            String lower = token.toLowerCase(java.util.Locale.ROOT);
            for (String fragment : OFFICIAL_TERMUX_FRAGMENTS) {
                if (lower.contains(fragment)) return true;
            }
        }
        return false;
    }

    private static boolean isAptUpdateDone(Context appContext) {
        try {
            SharedPreferences prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            return prefs.getBoolean(PREF_APT_UPDATE_DONE, false);
        } catch (Exception e) {
            return false;
        }
    }

    private static void setAptUpdateDone(Context appContext, boolean done) {
        try {
            SharedPreferences prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            prefs.edit().putBoolean(PREF_APT_UPDATE_DONE, done).apply();
        } catch (Exception e) {
            Logger.logError(LOG_TAG, "Cannot save apt update state: " + e.getMessage());
        }
    }

    /**
     * Runs `apt update` VISIBLY in a new terminal session (the codebase's
     * own TermuxService terminal-session path, the same one the
     * RUN_COMMAND intent uses), then waits on the background thread for
     * the script's outcome markers. On success the apt-done flag is set;
     * on failure the flag stays clear and a Retry / Later dialog is shown
     * on the UI thread. If the session is dismissed or never reports
     * within the timeout, the flag stays clear so the next app open
     * retries — nothing is claimed as done that was not observed done.
     */
    private static void runVisibleAptUpdate(Context appContext, WeakReference<Activity> activityRef) {
        File tmpDir = new File(TermuxConstants.TERMUX_TMP_PREFIX_DIR_PATH);
        if (!tmpDir.isDirectory() && !tmpDir.mkdirs()) {
            Logger.logError(LOG_TAG, "Cannot create tmp directory, apt update skipped");
            return;
        }
        File scriptFile = new File(tmpDir, SETUP_SCRIPT_NAME);
        File doneMarker = new File(tmpDir, DONE_MARKER_NAME);
        File failedMarker = new File(tmpDir, FAILED_MARKER_NAME);
        try {
            writeFile(scriptFile, buildSetupScript());
        } catch (IOException e) {
            Logger.logError(LOG_TAG, "Cannot write setup script, apt update skipped: " + e.getMessage());
            return;
        }

        String shPath = TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH + "/sh";
        if (!new File(shPath).isFile()) {
            Logger.logError(LOG_TAG, "sh binary not found, apt update skipped");
            return;
        }

        Uri executableUri = new Uri.Builder()
            .scheme(TERMUX_SERVICE.URI_SCHEME_SERVICE_EXECUTE)
            .path(shPath).build();
        Intent execIntent = new Intent(TERMUX_SERVICE.ACTION_SERVICE_EXECUTE, executableUri);
        execIntent.setClass(appContext, TermuxService.class);
        execIntent.putExtra(TERMUX_SERVICE.EXTRA_ARGUMENTS, new String[]{scriptFile.getAbsolutePath()});
        execIntent.putExtra(TERMUX_SERVICE.EXTRA_RUNNER, Runner.TERMINAL_SESSION.getName());
        execIntent.putExtra(TERMUX_SERVICE.EXTRA_SHELL_NAME, SESSION_SHELL_NAME);
        execIntent.putExtra(TERMUX_SERVICE.EXTRA_COMMAND_LABEL, "Nobi Repo Setup apt update");
        // No EXTRA_SESSION_ACTION: TermuxService defaults to switching to
        // the new session and opening the activity, so the user sees it.
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                appContext.startForegroundService(execIntent);
            } else {
                appContext.startService(execIntent);
            }
        } catch (Exception e) {
            Logger.logError(LOG_TAG, "Cannot start visible apt update, will retry on next app open: " + e.getMessage());
            return;
        }

        long deadline = System.currentTimeMillis() + APT_UPDATE_WAIT_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            if (doneMarker.exists()) {
                setAptUpdateDone(appContext, true);
                Logger.logDebug(LOG_TAG, "apt update finished");
                return;
            }
            if (failedMarker.exists()) {
                setAptUpdateDone(appContext, false);
                Logger.logError(LOG_TAG, "apt update failed after retries, showing retry dialog");
                showRetryDialog(activityRef);
                return;
            }
            try {
                Thread.sleep(APT_UPDATE_POLL_INTERVAL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        Logger.logError(LOG_TAG, "apt update outcome unknown after timeout, will retry on next app open");
        setAptUpdateDone(appContext, false);
    }

    /**
     * The setup script the visible session runs. It prints the setup
     * steps, runs `apt update` where the user can see the live output,
     * and retries a failed update 3 times (5s, 15s, 30s gaps). Success is
     * a Hit:/Get: line for a Nobi repo in the apt output — a 404 from the
     * single repo 404 is NOT a failure, but an update that
     * fetched no Nobi index at all is. The outcome is reported back
     * through the done/failed marker files.
     */
    private static String buildSetupScript() {
        StringBuilder script = new StringBuilder();
        script.append("#!/bin/sh\n");
        script.append("# v31.5: visible Nobi repo setup + apt update with retries.\n");
        script.append("# The repo list files were already written by NobiRepoSetup; this script\n");
        script.append("# only shows the steps and runs apt update where the user can see it.\n");
        script.append("MARKER_DIR=\"$PREFIX/tmp\"\n");
        script.append("rm -f \"$MARKER_DIR/nobi-apt-update-done\" \"$MARKER_DIR/nobi-apt-update-failed\"\n");
        script.append("echo \"NobiTerminal: Nobi sources set (19 lists).\"\n");
        script.append("echo \"NobiTerminal: Official Termux sources disabled.\"\n");
        script.append("echo \"NobiTerminal: pkg wrapper installed (apt passthrough).\"\n");
        script.append("if ! command -v apt >/dev/null 2>&1; then\n");
        script.append("  echo \"NobiTerminal: apt update failed - apt not found.\"\n");
        script.append("  touch \"$MARKER_DIR/nobi-apt-update-failed\"\n");
        script.append("  exit 1\n");
        script.append("fi\n");
        script.append("echo \"NobiTerminal: Running apt update...\"\n");
        script.append("LOG=\"$MARKER_DIR/nobi-apt-update.log\"\n");
        script.append("attempt=1\n");
        script.append("while [ $attempt -le 4 ]; do\n");
        script.append("  apt update 2>&1 | tee \"$LOG\"\n");
        script.append("  if grep -qE \"^(Hit|Get):.*tale92266-hash.github.io\" \"$LOG\"; then\n");
        script.append("    echo \"NobiTerminal: apt update finished.\"\n");
        script.append("    touch \"$MARKER_DIR/nobi-apt-update-done\"\n");
        script.append("    exit 0\n");
        script.append("  fi\n");
        script.append("  if [ $attempt -eq 4 ]; then break; fi\n");
        script.append("  case $attempt in\n");
        script.append("    1) wait=5 ;;\n");
        script.append("    2) wait=15 ;;\n");
        script.append("    *) wait=30 ;;\n");
        script.append("  esac\n");
        script.append("  echo \"NobiTerminal: apt update failed - retrying $attempt/3 in ${wait}s...\"\n");
        script.append("  sleep $wait\n");
        script.append("  attempt=$((attempt + 1))\n");
        script.append("done\n");
        script.append("echo \"NobiTerminal: apt update failed - check your connection and tap Retry.\"\n");
        script.append("touch \"$MARKER_DIR/nobi-apt-update-failed\"\n");
        script.append("exit 1\n");
        return script.toString();
    }

    /**
     * Shows the Retry / Later dialog on the UI thread after all automatic
     * retries failed. Retry re-runs the whole setup; Later dismisses and
     * the next app open retries. Never shown when the activity is gone.
     */
    private static void showRetryDialog(WeakReference<Activity> activityRef) {
        if (activityRef == null) return;
        Activity activity = activityRef.get();
        if (activity == null || activity.isFinishing()) return;
        activity.runOnUiThread(() -> {
            Activity act = activityRef.get();
            if (act == null || act.isFinishing()) return;
            new AlertDialog.Builder(act)
                .setTitle(R.string.nobi_apt_update_failed_title)
                .setMessage(R.string.nobi_apt_update_failed_message)
                .setPositiveButton(R.string.nobi_apt_update_retry, (dialog, which) -> ensureAsync(act))
                .setNegativeButton(R.string.nobi_apt_update_later, null)
                .show();
        });
    }

    private static String readFile(File file) {
        if (file == null || !file.isFile()) return null;
        try (FileInputStream in = new FileInputStream(file);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            Logger.logError(LOG_TAG, "Cannot read " + file.getName() + ": " + e.getMessage());
            return null;
        }
    }

    private static String readFileTrimmed(File file) {
        String content = readFile(file);
        return content == null ? null : content.trim();
    }

    private static void writeFile(File file, String content) throws IOException {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static void copyFile(File from, File to) throws IOException {
        try (FileInputStream in = new FileInputStream(from);
             FileOutputStream out = new FileOutputStream(to)) {
            byte[] buffer = new byte[4096];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
        }
    }
}
