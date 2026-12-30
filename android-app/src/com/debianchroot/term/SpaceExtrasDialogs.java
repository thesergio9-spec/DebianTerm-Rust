package com.debianchroot.term;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;

/**
 * Modular GitHub/Debian Dark UI dialogs for space-level power features:
 * 1) Live Processes & RAM Inspector (extracted from MainActivity).
 * 2) Per-Space Background Services & Autostart Manager.
 * 3) Per-Space Custom Bind Mounts Manager (Root & PRoot).
 */
final class SpaceExtrasDialogs {

    private SpaceExtrasDialogs() {}

    // -------------------------------------------------------------------------
    // 1. Live Processes & RAM Inspector
    // -------------------------------------------------------------------------

    static void showProcessesDialog(
        final Activity activity,
        final ExecutorService bgExecutor,
        final String spaceName,
        final String chrootPath,
        final String sessionDir,
        final Runnable onMutated
    ) {
        LinearLayout outer = new LinearLayout(activity);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackgroundColor(Color.parseColor("#0D1117"));
        outer.setPadding(dp(activity, 12), dp(activity, 12), dp(activity, 12), dp(activity, 10));

        final TextView summaryTv = new TextView(activity);
        summaryTv.setText(AppI18n.tr("Escaneando procesos...", "Scanning processes..."));
        summaryTv.setTextColor(Color.parseColor("#C9D1D9"));
        summaryTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        summaryTv.setTypeface(Typeface.MONOSPACE);
        summaryTv.setPadding(dp(activity, 10), dp(activity, 8), dp(activity, 10), dp(activity, 8));
        summaryTv.setBackground(makeRoundedBg(activity, "#161B22", "#30363D", 8));
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.bottomMargin = dp(activity, 8);
        outer.addView(summaryTv, sLp);

        LinearLayout actionRow = new LinearLayout(activity);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams arLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        arLp.bottomMargin = dp(activity, 8);

        final Button refreshBtn = makeOutlinedButton(activity, AppI18n.tr("↻ Actualizar", "↻ Refresh"), "#79C0FF", null);
        final Button cleanBtn = makeOutlinedButton(activity, AppI18n.tr("Limpiar huérfanos", "Clean orphans"), "#E3B341", null);
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        al.rightMargin = dp(activity, 4);
        LinearLayout.LayoutParams ar = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ar.leftMargin = dp(activity, 4);
        actionRow.addView(refreshBtn, al);
        actionRow.addView(cleanBtn, ar);
        outer.addView(actionRow, arLp);

        ScrollView scroll = new ScrollView(activity);
        final LinearLayout listBox = new LinearLayout(activity);
        listBox.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(listBox);
        outer.addView(scroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 340)));

        final Runnable[] loadRef = new Runnable[1];
        loadRef[0] = () -> {
            refreshBtn.setEnabled(false);
            summaryTv.setText(AppI18n.tr("Escaneando procesos...", "Scanning processes..."));
            bgExecutor.execute(() -> {
                final ChrootManager.ProcessListResult res = ChrootManager.inspectChrootProcesses(chrootPath, sessionDir);
                activity.runOnUiThread(() -> {
                    refreshBtn.setEnabled(true);
                    listBox.removeAllViews();
                    String ramStr = res.totalRssKb > 0 ? ChrootManager.formatMemoryKb(res.totalRssKb) : "0 MB";
                    String rtTag = res.usedNativeRuntime ? " · Rust RT" : "";
                    summaryTv.setText(AppI18n.trf(
                        "Procesos: %d · RAM: %s · Huérfanos: %d · NS: %d%s",
                        "Procs: %d · RAM: %s · Orphans: %d · NS: %d%s",
                        res.processes.size(), ramStr, res.orphanCount, res.mountNamespaceCount, rtTag));
                    cleanBtn.setEnabled(res.orphanCount > 0);

                    if (res.processes.isEmpty()) {
                        TextView empty = new TextView(activity);
                        empty.setText(AppI18n.tr("No hay procesos activos en este espacio.", "No active processes in this space."));
                        empty.setTextColor(Color.parseColor("#8B949E"));
                        empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
                        empty.setPadding(dp(activity, 8), dp(activity, 14), dp(activity, 8), dp(activity, 14));
                        listBox.addView(empty);
                        return;
                    }

                    for (final ChrootManager.ChrootProcessInfo p : res.processes) {
                        LinearLayout card = new LinearLayout(activity);
                        card.setOrientation(LinearLayout.HORIZONTAL);
                        card.setGravity(Gravity.CENTER_VERTICAL);
                        card.setBackground(makeRoundedBg(activity, "#161B22", "#30363D", 8));
                        card.setPadding(dp(activity, 10), dp(activity, 8), dp(activity, 8), dp(activity, 8));
                        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                        cLp.bottomMargin = dp(activity, 6);

                        LinearLayout infoCol = new LinearLayout(activity);
                        infoCol.setOrientation(LinearLayout.VERTICAL);

                        LinearLayout titleRow = new LinearLayout(activity);
                        titleRow.setOrientation(LinearLayout.HORIZONTAL);
                        titleRow.setGravity(Gravity.CENTER_VERTICAL);

                        TextView commTv = new TextView(activity);
                        commTv.setText(p.comm + "  #" + p.pid);
                        commTv.setTextColor(Color.parseColor("#E6EDF3"));
                        commTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
                        commTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
                        commTv.setSingleLine(true);
                        commTv.setEllipsize(TextUtils.TruncateAt.END);
                        titleRow.addView(commTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                        String roleLabel;
                        String rFill;
                        String rStroke;
                        String rText;
                        if ("zombie-ns".equals(p.role)) {
                            roleLabel = AppI18n.tr("Zombi NS", "Zombie NS");
                            rFill = "#2B1114"; rStroke = "#F85149"; rText = "#FF7B72";
                        } else if ("orphan".equals(p.role)) {
                            roleLabel = AppI18n.tr("Huérfano", "Orphan");
                            rFill = "#1B170A"; rStroke = "#9E6A03"; rText = "#E3B341";
                        } else if ("daemon".equals(p.role)) {
                            roleLabel = "Daemon";
                            rFill = "#11281B"; rStroke = "#238636"; rText = "#3FB950";
                        } else {
                            roleLabel = AppI18n.tr("Activo", "Active");
                            rFill = "#122138"; rStroke = "#1F6FEB"; rText = "#79C0FF";
                        }
                        TextView roleBadge = makeTonalBadge(activity, roleLabel, rFill, rStroke, rText);
                        LinearLayout.LayoutParams rbLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                        rbLp.leftMargin = dp(activity, 6);
                        titleRow.addView(roleBadge, rbLp);
                        infoCol.addView(titleRow);

                        String pRam = p.rssKb > 0 ? ChrootManager.formatMemoryKb(p.rssKb) : "<1 MB";
                        TextView cmdTv = new TextView(activity);
                        cmdTv.setText(pRam + " · " + p.cmdline);
                        cmdTv.setTextColor(Color.parseColor("#8B949E"));
                        cmdTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
                        cmdTv.setTypeface(Typeface.MONOSPACE);
                        cmdTv.setMaxLines(2);
                        cmdTv.setEllipsize(TextUtils.TruncateAt.END);
                        cmdTv.setPadding(0, dp(activity, 3), 0, 0);
                        infoCol.addView(cmdTv);

                        card.addView(infoCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                        TextView killBtn = new TextView(activity);
                        killBtn.setText("✕");
                        killBtn.setTextColor(Color.parseColor("#FF7B72"));
                        killBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
                        killBtn.setGravity(Gravity.CENTER);
                        killBtn.setPadding(dp(activity, 10), dp(activity, 6), dp(activity, 8), dp(activity, 6));
                        killBtn.setOnClickListener(v -> {
                            Runnable doKill = () -> bgExecutor.execute(() -> {
                                ChrootManager.ExecResult kr = ChrootManager.killChrootProcess(chrootPath, p.pid);
                                activity.runOnUiThread(() -> {
                                    Toast.makeText(activity,
                                        kr.isOk()
                                            ? AppI18n.trf("Proceso #%d terminado.", "Process #%d terminated.", p.pid)
                                            : "Error: " + (kr.stderr.isEmpty() ? kr.stdout : kr.stderr),
                                        Toast.LENGTH_SHORT).show();
                                    loadRef[0].run();
                                    if (onMutated != null) onMutated.run();
                                });
                            });
                            if ("daemon".equals(p.role)) {
                                new AlertDialog.Builder(activity)
                                    .setTitle(AppI18n.trf("¿Detener daemon %s (#%d)?", "Stop daemon %s (#%d)?", p.comm, p.pid))
                                    .setMessage(AppI18n.tr("Este proceso está marcado como servicio persistente.", "This process is marked as a persistent service."))
                                    .setPositiveButton(AppI18n.tr("Detener", "Stop"), (d2, w2) -> doKill.run())
                                    .setNegativeButton(AppI18n.tr("Cancelar", "Cancel"), null)
                                    .show();
                            } else {
                                doKill.run();
                            }
                        });
                        card.addView(killBtn);
                        listBox.addView(card, cLp);
                    }
                });
            });
        };

        refreshBtn.setOnClickListener(v -> loadRef[0].run());
        cleanBtn.setOnClickListener(v -> {
            cleanBtn.setEnabled(false);
            bgExecutor.execute(() -> {
                ChrootManager.ExecResult cr = ChrootManager.cleanupChrootOrphans(chrootPath, "");
                int reaped = ChrootManager.parseReapedCount(cr.stdout);
                activity.runOnUiThread(() -> {
                    Toast.makeText(activity,
                        reaped > 0
                            ? AppI18n.trf("Limpiados %d proceso(s) huérfano(s).", "Cleaned %d orphan process(es).", reaped)
                            : AppI18n.tr("Sin procesos huérfanos que limpiar.", "No orphan processes to clean."),
                        Toast.LENGTH_SHORT).show();
                    loadRef[0].run();
                    if (onMutated != null) onMutated.run();
                });
            });
        });

        new AlertDialog.Builder(activity)
            .setTitle(spaceName + " — " + AppI18n.tr("Procesos y RAM", "Processes & RAM"))
            .setView(outer)
            .setPositiveButton(AppI18n.tr("Cerrar", "Close"), null)
            .show();

        loadRef[0].run();
    }

    // -------------------------------------------------------------------------
    // 2. Per-Space Services & Autostart Manager
    // -------------------------------------------------------------------------

    static void showServicesDialog(
        final Activity activity,
        final ExecutorService bgExecutor,
        final TerminalSettings settings,
        final String spaceKey,
        final String spaceName,
        final String chrootPath,
        final String sessionDir,
        final Runnable onMutated
    ) {
        LinearLayout outer = new LinearLayout(activity);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackgroundColor(Color.parseColor("#0D1117"));
        outer.setPadding(dp(activity, 12), dp(activity, 12), dp(activity, 12), dp(activity, 10));

        final TextView summaryTv = new TextView(activity);
        summaryTv.setText(AppI18n.tr("Detectando servicios...", "Detecting services..."));
        summaryTv.setTextColor(Color.parseColor("#C9D1D9"));
        summaryTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        summaryTv.setTypeface(Typeface.MONOSPACE);
        summaryTv.setPadding(dp(activity, 10), dp(activity, 8), dp(activity, 10), dp(activity, 8));
        summaryTv.setBackground(makeRoundedBg(activity, "#161B22", "#30363D", 8));
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.bottomMargin = dp(activity, 8);
        outer.addView(summaryTv, sLp);

        LinearLayout topBtns = new LinearLayout(activity);
        topBtns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams tbLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tbLp.bottomMargin = dp(activity, 8);

        final Button refreshBtn = makeOutlinedButton(activity, AppI18n.tr("↻ Actualizar", "↻ Refresh"), "#79C0FF", null);
        final Button runAutoBtn = makeOutlinedButton(activity, AppI18n.tr("▶ Iniciar automáticos", "▶ Start autostart"), "#3FB950", null);
        LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        hl.rightMargin = dp(activity, 4);
        LinearLayout.LayoutParams hr = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        hr.leftMargin = dp(activity, 4);
        topBtns.addView(refreshBtn, hl);
        topBtns.addView(runAutoBtn, hr);
        outer.addView(topBtns, tbLp);

        ScrollView scroll = new ScrollView(activity);
        final LinearLayout listBox = new LinearLayout(activity);
        listBox.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(listBox);
        outer.addView(scroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 350)));

        final Runnable[] loadRef = new Runnable[1];
        loadRef[0] = () -> {
            refreshBtn.setEnabled(false);
            final Set<String> autoSet = new HashSet<>(settings.getSpaceAutostartServices(spaceKey));
            bgExecutor.execute(() -> {
                final SpaceServiceManager.ServiceScanResult res =
                    SpaceServiceManager.inspectServices(chrootPath, sessionDir, autoSet);
                activity.runOnUiThread(() -> {
                    refreshBtn.setEnabled(true);
                    listBox.removeAllViews();
                    String ramStr = res.totalRssKb > 0 ? ChrootManager.formatMemoryKb(res.totalRssKb) : "0 MB";
                    String rtTag = res.usedNativeRuntime ? " · Rust RT" : "";
                    summaryTv.setText(AppI18n.trf(
                        "Activos: %d / %d instalados · RAM: %s%s",
                        "Active: %d / %d installed · RAM: %s%s",
                        res.runningCount, res.installedCount, ramStr, rtTag));
                    runAutoBtn.setEnabled(!autoSet.isEmpty());

                    List<SpaceServiceManager.ServiceStatus> installedList = new ArrayList<>();
                    List<SpaceServiceManager.ServiceStatus> notInstalledList = new ArrayList<>();
                    for (SpaceServiceManager.ServiceStatus st : res.services) {
                        if (st.installed) installedList.add(st);
                        else notInstalledList.add(st);
                    }

                    if (installedList.isEmpty()) {
                        TextView empty = new TextView(activity);
                        empty.setText(AppI18n.tr(
                            "No se detectaron daemons conocidos instalados (sshd, tailscaled, nginx, mariadb, redis, cron...).",
                            "No known daemons detected as installed (sshd, tailscaled, nginx, mariadb, redis, cron...)."));
                        empty.setTextColor(Color.parseColor("#8B949E"));
                        empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                        empty.setPadding(dp(activity, 8), dp(activity, 10), dp(activity, 8), dp(activity, 10));
                        listBox.addView(empty);
                    } else {
                        for (final SpaceServiceManager.ServiceStatus st : installedList) {
                            listBox.addView(buildServiceCard(
                                activity, bgExecutor, settings, spaceKey, chrootPath, st, autoSet, loadRef[0], onMutated));
                        }
                    }

                    if (!res.customScripts.isEmpty()) {
                        TextView cHdr = new TextView(activity);
                        cHdr.setText(AppI18n.tr("SCRIPTS PERSONALIZADOS (/root/.debianterm/services.d)", "CUSTOM SCRIPTS (/root/.debianterm/services.d)"));
                        cHdr.setTextColor(Color.parseColor("#8B949E"));
                        cHdr.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
                        cHdr.setTypeface(Typeface.DEFAULT_BOLD);
                        cHdr.setPadding(dp(activity, 4), dp(activity, 10), dp(activity, 4), dp(activity, 4));
                        listBox.addView(cHdr);
                        for (String scriptName : res.customScripts) {
                            TextView sTv = new TextView(activity);
                            sTv.setText("• " + scriptName);
                            sTv.setTextColor(Color.parseColor("#C9D1D9"));
                            sTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                            sTv.setTypeface(Typeface.MONOSPACE);
                            sTv.setPadding(dp(activity, 10), dp(activity, 4), dp(activity, 10), dp(activity, 4));
                            listBox.addView(sTv);
                        }
                    }

                    if (!notInstalledList.isEmpty()) {
                        StringBuilder missingSb = new StringBuilder();
                        for (SpaceServiceManager.ServiceStatus m : notInstalledList) {
                            if (missingSb.length() > 0) missingSb.append(" · ");
                            missingSb.append(m.id);
                        }
                        TextView mTv = new TextView(activity);
                        mTv.setText(AppI18n.tr("No instalados: ", "Not installed: ") + missingSb);
                        mTv.setTextColor(Color.parseColor("#6E7681"));
                        mTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
                        mTv.setPadding(dp(activity, 4), dp(activity, 10), dp(activity, 4), dp(activity, 4));
                        listBox.addView(mTv);
                    }
                });
            });
        };

        refreshBtn.setOnClickListener(v -> loadRef[0].run());
        runAutoBtn.setOnClickListener(v -> {
            Set<String> autoIds = settings.getSpaceAutostartServices(spaceKey);
            if (autoIds.isEmpty()) return;
            runAutoBtn.setEnabled(false);
            Toast.makeText(activity, AppI18n.tr("Iniciando servicios automáticos...", "Starting autostart services..."), Toast.LENGTH_SHORT).show();
            bgExecutor.execute(() -> {
                SpaceServiceManager.ServiceScanResult scan = SpaceServiceManager.inspectServices(chrootPath, sessionDir, autoIds);
                int started = 0;
                for (SpaceServiceManager.ServiceStatus st : scan.services) {
                    if (st.installed && !st.running && autoIds.contains(st.id)) {
                        SpaceServiceManager.startService(chrootPath, st.id);
                        started++;
                    }
                }
                final int fStarted = started;
                activity.runOnUiThread(() -> {
                    Toast.makeText(activity,
                        fStarted > 0
                            ? AppI18n.trf("Iniciados %d servicio(s).", "Started %d service(s).", fStarted)
                            : AppI18n.tr("Todos los servicios automáticos ya estaban activos.", "All autostart services are already running."),
                        Toast.LENGTH_SHORT).show();
                    loadRef[0].run();
                    if (onMutated != null) onMutated.run();
                });
            });
        });

        new AlertDialog.Builder(activity)
            .setTitle(spaceName + " — " + AppI18n.tr("Servicios y autoarranque", "Services & autostart"))
            .setView(outer)
            .setPositiveButton(AppI18n.tr("Cerrar", "Close"), null)
            .show();

        loadRef[0].run();
    }

    private static View buildServiceCard(
        final Activity activity,
        final ExecutorService bgExecutor,
        final TerminalSettings settings,
        final String spaceKey,
        final String chrootPath,
        final SpaceServiceManager.ServiceStatus st,
        final Set<String> autoSet,
        final Runnable onReload,
        final Runnable onMutated
    ) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(makeRoundedBg(activity, "#161B22", "#30363D", 10));
        card.setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 10));
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.bottomMargin = dp(activity, 8);
        card.setLayoutParams(cLp);

        LinearLayout top = new LinearLayout(activity);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        View dot = new View(activity);
        GradientDrawable dBg = new GradientDrawable();
        dBg.setShape(GradientDrawable.OVAL);
        dBg.setColor(Color.parseColor(st.running ? "#3FB950" : "#484F58"));
        dot.setBackground(dBg);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(dp(activity, 8), dp(activity, 8));
        dLp.rightMargin = dp(activity, 8);
        top.addView(dot, dLp);

        TextView nameTv = new TextView(activity);
        nameTv.setText(st.title);
        nameTv.setTextColor(Color.parseColor("#E6EDF3"));
        nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        nameTv.setTypeface(Typeface.DEFAULT_BOLD);
        top.addView(nameTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        String badgeTxt;
        if (st.running) {
            String ram = st.rssKb > 0 ? ChrootManager.formatMemoryKb(st.rssKb) : "";
            badgeTxt = ram.isEmpty()
                ? AppI18n.tr("Activo", "Running")
                : (ram + (st.procCount > 1 ? (" · " + st.procCount + "p") : ""));
        } else {
            badgeTxt = AppI18n.tr("Detenido", "Stopped");
        }
        TextView badge = makeTonalBadge(
            activity,
            badgeTxt,
            st.running ? "#11281B" : "#1C2128",
            st.running ? "#238636" : "#30363D",
            st.running ? "#3FB950" : "#8B949E"
        );
        top.addView(badge);
        card.addView(top);

        TextView sub = new TextView(activity);
        String pidPart = (st.running && st.mainPid > 0) ? (" · PID " + st.mainPid) : "";
        sub.setText(st.subtitle + pidPart);
        sub.setTextColor(Color.parseColor("#8B949E"));
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        sub.setPadding(dp(activity, 16), dp(activity, 3), 0, dp(activity, 8));
        card.addView(sub);

        LinearLayout bot = new LinearLayout(activity);
        bot.setOrientation(LinearLayout.HORIZONTAL);
        bot.setGravity(Gravity.CENTER_VERTICAL);

        final Button toggleBtn = makeFilledButton(
            activity,
            st.running ? AppI18n.tr("Detener", "Stop") : AppI18n.tr("Iniciar", "Start"),
            st.running ? "#B62324" : "#238636",
            null
        );
        toggleBtn.setOnClickListener(v -> {
            toggleBtn.setEnabled(false);
            bgExecutor.execute(() -> {
                final ChrootManager.ExecResult r = st.running
                    ? SpaceServiceManager.stopService(chrootPath, st.id, st.mainPid)
                    : SpaceServiceManager.startService(chrootPath, st.id);
                activity.runOnUiThread(() -> {
                    Toast.makeText(activity,
                        r.isOk()
                            ? (st.running
                                ? AppI18n.trf("%s detenido.", "%s stopped.", st.title)
                                : AppI18n.trf("%s iniciado.", "%s started.", st.title))
                            : "Error: " + (r.stderr.isEmpty() ? r.stdout : r.stderr),
                        Toast.LENGTH_SHORT).show();
                    if (onReload != null) onReload.run();
                    if (onMutated != null) onMutated.run();
                });
            });
        });
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        btnLp.rightMargin = dp(activity, 10);
        bot.addView(toggleBtn, btnLp);

        Switch autoSw = new Switch(activity);
        autoSw.setText(AppI18n.tr("Auto ", "Auto "));
        autoSw.setTextColor(Color.parseColor("#C9D1D9"));
        autoSw.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        autoSw.setChecked(st.autostart);
        autoSw.setOnCheckedChangeListener((bw, checked) -> {
            if (checked) autoSet.add(st.id);
            else autoSet.remove(st.id);
            settings.setSpaceAutostartServices(spaceKey, autoSet);
        });
        bot.addView(autoSw);

        card.addView(bot);
        return card;
    }

    // -------------------------------------------------------------------------
    // 3. Per-Space Custom Bind Mounts Manager (Root & PRoot)
    // -------------------------------------------------------------------------

    static void showBindMountsDialog(
        final Activity activity,
        final ExecutorService bgExecutor,
        final TerminalSettings settings,
        final boolean isRoot,
        final String spaceId,
        final String spaceName,
        final String chrootPath,
        final String scriptPath,
        final RootContainerManager.ContainerSpec rootSpec,
        final ProotSpaceManager.ProotSpaceSpec prootSpec,
        final Runnable onMutated
    ) {
        final String spaceKey = SpaceBindMount.spaceKey(isRoot, spaceId);
        final List<SpaceBindMount> current = new ArrayList<>(settings.getSpaceBindMounts(spaceKey));

        ScrollView scroll = new ScrollView(activity);
        LinearLayout outer = new LinearLayout(activity);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackgroundColor(Color.parseColor("#0D1117"));
        outer.setPadding(dp(activity, 12), dp(activity, 12), dp(activity, 12), dp(activity, 10));
        scroll.addView(outer);

        TextView hintTv = new TextView(activity);
        hintTv.setText(isRoot
            ? AppI18n.tr(
                "Monta carpetas extra de Android dentro de este espacio Linux (RW o Solo lectura RO). Se aplican en vivo y al abrir nuevas sesiones.",
                "Bind-mount extra Android folders inside this Linux space (RW or Read-Only RO). Applied live and on future sessions.")
            : AppI18n.tr(
                "Expone carpetas extra de Android dentro de este espacio PRoot mediante --bind al abrir la sesión.",
                "Expose extra Android folders inside this PRoot space via --bind when launching sessions."));
        hintTv.setTextColor(Color.parseColor("#8B949E"));
        hintTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        hintTv.setPadding(dp(activity, 2), 0, dp(activity, 2), dp(activity, 10));
        outer.addView(hintTv);

        // Quick 1-tap preset chips
        TextView presetHdr = new TextView(activity);
        presetHdr.setText(AppI18n.tr("ACCESOS RÁPIDOS", "QUICK PRESETS"));
        presetHdr.setTextColor(Color.parseColor("#8B949E"));
        presetHdr.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        presetHdr.setTypeface(Typeface.DEFAULT_BOLD);
        presetHdr.setPadding(dp(activity, 2), 0, dp(activity, 2), dp(activity, 6));
        outer.addView(presetHdr);

        LinearLayout presetRow1 = new LinearLayout(activity);
        presetRow1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout presetRow2 = new LinearLayout(activity);
        presetRow2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams prLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        prLp.bottomMargin = dp(activity, 6);
        outer.addView(presetRow1, prLp);
        outer.addView(presetRow2, prLp);

        // Active mounts list container
        TextView listHdr = new TextView(activity);
        listHdr.setText(AppI18n.tr("MONTAJES CONFIGURADOS", "CONFIGURED MOUNTS"));
        listHdr.setTextColor(Color.parseColor("#8B949E"));
        listHdr.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        listHdr.setTypeface(Typeface.DEFAULT_BOLD);
        listHdr.setPadding(dp(activity, 2), dp(activity, 6), dp(activity, 2), dp(activity, 6));
        outer.addView(listHdr);

        final LinearLayout listBox = new LinearLayout(activity);
        listBox.setOrientation(LinearLayout.VERTICAL);
        outer.addView(listBox);

        // Add custom mount form card
        LinearLayout addCard = new LinearLayout(activity);
        addCard.setOrientation(LinearLayout.VERTICAL);
        addCard.setBackground(makeRoundedBg(activity, "#161B22", "#30363D", 10));
        addCard.setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 10));
        LinearLayout.LayoutParams acLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        acLp.topMargin = dp(activity, 8);

        TextView addHdr = new TextView(activity);
        addHdr.setText(AppI18n.tr("AÑADIR MONTAJE PERSONALIZADO", "ADD CUSTOM BIND MOUNT"));
        addHdr.setTextColor(Color.parseColor("#8B949E"));
        addHdr.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        addHdr.setTypeface(Typeface.DEFAULT_BOLD);
        addHdr.setPadding(0, 0, 0, dp(activity, 6));
        addCard.addView(addHdr);

        final EditText hostEt = new EditText(activity);
        hostEt.setSingleLine(true);
        hostEt.setHint(AppI18n.tr("Ruta Android (ej. /sdcard/Projects)", "Android host path (e.g. /sdcard/Projects)"));
        hostEt.setTextColor(Color.parseColor("#E6EDF3"));
        hostEt.setHintTextColor(Color.parseColor("#6E7681"));
        hostEt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        hostEt.setTypeface(Typeface.MONOSPACE);
        addCard.addView(hostEt);

        final EditText guestEt = new EditText(activity);
        guestEt.setSingleLine(true);
        guestEt.setHint(AppI18n.tr("Ruta Linux (ej. /mnt/projects)", "Linux guest path (e.g. /mnt/projects)"));
        guestEt.setTextColor(Color.parseColor("#E6EDF3"));
        guestEt.setHintTextColor(Color.parseColor("#6E7681"));
        guestEt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        guestEt.setTypeface(Typeface.MONOSPACE);
        addCard.addView(guestEt);

        final CheckBox roCb = new CheckBox(activity);
        roCb.setText(AppI18n.tr("Solo lectura (RO)", "Read-only (RO)"));
        roCb.setTextColor(Color.parseColor("#C9D1D9"));
        roCb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        roCb.setVisibility(isRoot ? View.VISIBLE : View.GONE);
        addCard.addView(roCb);

        final Runnable persistAndSync = () -> {
            settings.setSpaceBindMounts(spaceKey, current);
            final List<SpaceBindMount> snapshot = new ArrayList<>(current);
            bgExecutor.execute(() -> {
                try {
                    if (isRoot) {
                        if (rootSpec != null && !rootSpec.isDefaultLegacy) {
                            RootContainerManager.installContainerEntryScript(rootSpec, snapshot);
                        } else {
                            ChrootManager.installEntryScript(chrootPath, scriptPath, false, snapshot);
                        }
                    } else if (prootSpec != null) {
                        File rootfs = prootSpec.getRootfsDir(activity);
                        File launcher = prootSpec.getLauncherScript(activity);
                        if (rootfs.isDirectory()) {
                            ProotManager.installLauncherScript(
                                activity, rootfs, launcher, settings.isProotDisableSeccomp(), snapshot);
                        }
                    }
                } catch (Throwable ignored) {
                }
                if (onMutated != null) {
                    activity.runOnUiThread(onMutated);
                }
            });
        };

        final Runnable[] renderListRef = new Runnable[1];
        renderListRef[0] = () -> {
            listBox.removeAllViews();
            if (current.isEmpty()) {
                TextView none = new TextView(activity);
                none.setText(AppI18n.tr("Sin montajes extra configurados todavía.", "No extra mounts configured yet."));
                none.setTextColor(Color.parseColor("#6E7681"));
                none.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                none.setPadding(dp(activity, 4), dp(activity, 4), dp(activity, 4), dp(activity, 6));
                listBox.addView(none);
                return;
            }
            for (int i = 0; i < current.size(); i++) {
                final int idx = i;
                final SpaceBindMount m = current.get(i);
                LinearLayout row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setBackground(makeRoundedBg(activity, "#161B22", "#30363D", 8));
                row.setPadding(dp(activity, 10), dp(activity, 8), dp(activity, 6), dp(activity, 8));
                LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rLp.bottomMargin = dp(activity, 6);

                LinearLayout info = new LinearLayout(activity);
                info.setOrientation(LinearLayout.VERTICAL);

                TextView pathsTv = new TextView(activity);
                pathsTv.setText(m.hostPath + " → " + m.guestPath);
                pathsTv.setTextColor(Color.parseColor(m.enabled ? "#E6EDF3" : "#6E7681"));
                pathsTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                pathsTv.setTypeface(Typeface.MONOSPACE);
                pathsTv.setMaxLines(2);
                info.addView(pathsTv);

                row.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                if (isRoot) {
                    TextView modeBadge = makeTonalBadge(
                        activity,
                        m.readOnly ? "RO" : "RW",
                        m.readOnly ? "#1B170A" : "#122138",
                        m.readOnly ? "#9E6A03" : "#1F6FEB",
                        m.readOnly ? "#E3B341" : "#79C0FF"
                    );
                    modeBadge.setOnClickListener(v -> {
                        SpaceBindMount updated = m.withReadOnly(!m.readOnly);
                        current.set(idx, updated);
                        renderListRef[0].run();
                        persistAndSync.run();
                        if (updated.enabled) {
                            applyLiveRootMountToggle(activity, bgExecutor, chrootPath, updated, true);
                        }
                    });
                    LinearLayout.LayoutParams mbLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    mbLp.leftMargin = dp(activity, 6);
                    row.addView(modeBadge, mbLp);
                }

                Switch enSw = new Switch(activity);
                enSw.setChecked(m.enabled);
                enSw.setOnCheckedChangeListener((bw, checked) -> {
                    SpaceBindMount updated = m.withEnabled(checked);
                    current.set(idx, updated);
                    persistAndSync.run();
                    if (isRoot) {
                        applyLiveRootMountToggle(activity, bgExecutor, chrootPath, updated, checked);
                    }
                    renderListRef[0].run();
                });
                LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                swLp.leftMargin = dp(activity, 4);
                row.addView(enSw, swLp);

                TextView delBtn = new TextView(activity);
                delBtn.setText("✕");
                delBtn.setTextColor(Color.parseColor("#FF7B72"));
                delBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
                delBtn.setPadding(dp(activity, 8), dp(activity, 4), dp(activity, 6), dp(activity, 4));
                delBtn.setOnClickListener(v -> {
                    current.remove(idx);
                    renderListRef[0].run();
                    persistAndSync.run();
                    if (isRoot) {
                        applyLiveRootMountToggle(activity, bgExecutor, chrootPath, m, false);
                    }
                });
                row.addView(delBtn);

                listBox.addView(row, rLp);
            }
        };

        List<SpaceBindMount> presets = SpaceBindMount.getQuickPresets();
        String[] presetLabels = {
            "+ Descargas", "+ Documentos", "+ Cámara (RO)", "+ Música (RO)"
        };
        for (int i = 0; i < presets.size(); i++) {
            final SpaceBindMount preset = presets.get(i);
            Button pBtn = makeOutlinedButton(activity, presetLabels[i], "#79C0FF", v -> {
                for (SpaceBindMount ex : current) {
                    if (ex.guestPath.equals(preset.guestPath)) {
                        Toast.makeText(activity,
                            AppI18n.tr("Ya existe un montaje en ", "A mount already exists at ") + preset.guestPath,
                            Toast.LENGTH_SHORT).show();
                        return;
                    }
                }
                SpaceBindMount toAdd = isRoot ? preset : new SpaceBindMount(preset.hostPath, preset.guestPath, false, true);
                current.add(toAdd);
                renderListRef[0].run();
                persistAndSync.run();
                if (isRoot) {
                    applyLiveRootMountToggle(activity, bgExecutor, chrootPath, toAdd, true);
                }
            });
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i % 2 == 0) bLp.rightMargin = dp(activity, 4);
            else bLp.leftMargin = dp(activity, 4);
            (i < 2 ? presetRow1 : presetRow2).addView(pBtn, bLp);
        }

        Button addBtn = makeFilledButton(activity, AppI18n.tr("+ Añadir montaje", "+ Add mount"), "#238636", v -> {
            String h = hostEt.getText().toString();
            String g = guestEt.getText().toString();
            String err = SpaceBindMount.validate(h, g);
            if (err != null) {
                Toast.makeText(activity, err, Toast.LENGTH_LONG).show();
                return;
            }
            SpaceBindMount m = new SpaceBindMount(h, g, isRoot && roCb.isChecked(), true);
            for (SpaceBindMount ex : current) {
                if (ex.guestPath.equals(m.guestPath)) {
                    Toast.makeText(activity,
                        AppI18n.tr("Ya existe un montaje en ", "A mount already exists at ") + m.guestPath,
                        Toast.LENGTH_SHORT).show();
                    return;
                }
            }
            current.add(m);
            hostEt.setText("");
            guestEt.setText("");
            roCb.setChecked(false);
            renderListRef[0].run();
            persistAndSync.run();
            if (isRoot) {
                applyLiveRootMountToggle(activity, bgExecutor, chrootPath, m, true);
            }
        });
        LinearLayout.LayoutParams abLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        abLp.topMargin = dp(activity, 6);
        addCard.addView(addBtn, abLp);
        outer.addView(addCard, acLp);

        renderListRef[0].run();

        new AlertDialog.Builder(activity)
            .setTitle(spaceName + " — " + AppI18n.tr("Montajes personalizados", "Custom bind mounts"))
            .setView(scroll)
            .setPositiveButton(AppI18n.tr("Listo", "Done"), null)
            .show();
    }

    private static void applyLiveRootMountToggle(
        final Activity activity,
        final ExecutorService bgExecutor,
        final String chrootPath,
        final SpaceBindMount mount,
        final boolean doMount
    ) {
        bgExecutor.execute(() -> {
            String suBin = ChrootManager.resolveWorkingSuPath();
            String cmd = doMount
                ? SpaceBindMount.buildLiveMountCommand(chrootPath, mount)
                : SpaceBindMount.buildLiveUmountCommand(chrootPath, mount);
            ChrootManager.ExecResult res = ChrootManager.execWithBinary(suBin, true, cmd, 10);
            ChrootManager.invalidateStatusCache();
            if (!res.isOk()) {
                activity.runOnUiThread(() -> Toast.makeText(activity,
                    AppI18n.tr("Guardado para el próximo inicio (", "Saved for next launch (")
                        + (res.stderr.isEmpty() ? "exit " + res.exitCode : res.stderr.trim()) + ")",
                    Toast.LENGTH_SHORT).show());
            }
        });
    }

    // -------------------------------------------------------------------------
    // 4. Native Root Space Importer (.img / Directory / Droidspaces)
    // -------------------------------------------------------------------------

    static void showImportSpaceDialog(
        final Activity activity,
        final ExecutorService bgExecutor,
        final TerminalSettings settings,
        final Runnable onImported
    ) {
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setBackgroundColor(Color.parseColor("#0D1117"));
        content.setPadding(dp(activity, 14), dp(activity, 12), dp(activity, 14), dp(activity, 10));

        TextView intro = new TextView(activity);
        intro.setText(AppI18n.tr(
            "Importa cualquier imagen .img (ext4) o carpeta rootfs Linux —incluidos espacios detenidos de Droidspaces— al motor nativo de DebianTerm.",
            "Import any Linux rootfs .img (ext4) or directory —including stopped Droidspaces spaces— into DebianTerm's native engine."));
        intro.setTextColor(Color.parseColor("#8B949E"));
        intro.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        intro.setPadding(0, 0, 0, dp(activity, 10));
        content.addView(intro);

        // Section 1: Auto-discovered spaces
        LinearLayout detectCard = makeSectionCard(activity, content,
            AppI18n.tr("ESPACIOS DETECTADOS EN EL DISPOSITIVO", "DETECTED SPACES ON DEVICE"));

        LinearLayout scanHeader = new LinearLayout(activity);
        scanHeader.setOrientation(LinearLayout.HORIZONTAL);
        scanHeader.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams shLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        shLp.bottomMargin = dp(activity, 8);

        final TextView scanStatusTv = new TextView(activity);
        scanStatusTv.setText(AppI18n.tr("Buscando Droidspaces, .img y espacios sin registrar...",
            "Scanning Droidspaces, .img files & unregistered spaces..."));
        scanStatusTv.setTextColor(Color.parseColor("#8B949E"));
        scanStatusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        scanHeader.addView(scanStatusTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final Button rescanBtn = makeOutlinedButton(activity, AppI18n.tr("↻ Buscar", "↻ Scan"), "#79C0FF", null);
        rescanBtn.setMinimumHeight(dp(activity, 30));
        rescanBtn.setPadding(dp(activity, 8), dp(activity, 4), dp(activity, 8), dp(activity, 4));
        scanHeader.addView(rescanBtn);
        detectCard.addView(scanHeader, shLp);

        final LinearLayout detectedList = new LinearLayout(activity);
        detectedList.setOrientation(LinearLayout.VERTICAL);
        detectCard.addView(detectedList);

        // Section 2: Source path & type
        LinearLayout srcCard = makeSectionCard(activity, content,
            AppI18n.tr("ORIGEN (.IMG O CARPETA ROOTFS)", "SOURCE (.IMG OR ROOTFS DIRECTORY)"));

        LinearLayout srcPathRow = new LinearLayout(activity);
        srcPathRow.setOrientation(LinearLayout.HORIZONTAL);
        srcPathRow.setGravity(Gravity.CENTER_VERTICAL);

        final EditText srcPathEdit = new EditText(activity);
        srcPathEdit.setSingleLine(true);
        srcPathEdit.setTextColor(Color.parseColor("#E6EDF3"));
        srcPathEdit.setHintTextColor(Color.parseColor("#6E7681"));
        srcPathEdit.setTypeface(Typeface.MONOSPACE);
        srcPathEdit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        srcPathEdit.setHint("/data/local/Droidspaces/Containers/debian/rootfs.img");
        srcPathRow.addView(srcPathEdit, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final Button probeBtn = makeOutlinedButton(activity, AppI18n.tr("🔍 Leer", "🔍 Probe"), "#79C0FF", null);
        probeBtn.setMinimumHeight(dp(activity, 34));
        probeBtn.setPadding(dp(activity, 8), dp(activity, 4), dp(activity, 8), dp(activity, 4));
        LinearLayout.LayoutParams prLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        prLp.leftMargin = dp(activity, 6);
        srcPathRow.addView(probeBtn, prLp);
        srcCard.addView(srcPathRow);

        final TextView detectedSizeTv = new TextView(activity);
        detectedSizeTv.setTextColor(Color.parseColor("#3FB950"));
        detectedSizeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        detectedSizeTv.setTypeface(Typeface.MONOSPACE);
        detectedSizeTv.setPadding(0, dp(activity, 4), 0, dp(activity, 2));
        detectedSizeTv.setVisibility(View.GONE);
        srcCard.addView(detectedSizeTv);

        final RadioGroup srcTypeGroup = new RadioGroup(activity);
        srcTypeGroup.setOrientation(LinearLayout.HORIZONTAL);
        srcTypeGroup.setPadding(0, dp(activity, 4), 0, 0);
        final RadioButton rbSrcImg = new RadioButton(activity);
        rbSrcImg.setId(View.generateViewId());
        rbSrcImg.setText(AppI18n.tr("Imagen .img (ext4)", ".img Disk (ext4)"));
        rbSrcImg.setTextColor(Color.parseColor("#E6EDF3"));
        rbSrcImg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        rbSrcImg.setPadding(0, 0, dp(activity, 12), 0);
        final RadioButton rbSrcDir = new RadioButton(activity);
        rbSrcDir.setId(View.generateViewId());
        rbSrcDir.setText(AppI18n.tr("Carpeta rootfs", "Rootfs directory"));
        rbSrcDir.setTextColor(Color.parseColor("#E6EDF3"));
        rbSrcDir.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        srcTypeGroup.addView(rbSrcImg);
        srcTypeGroup.addView(rbSrcDir);
        rbSrcImg.setChecked(true);
        srcCard.addView(srcTypeGroup);

        final TextView activeWarnTv = new TextView(activity);
        activeWarnTv.setText(AppI18n.tr(
            "⚠ Este espacio aparece activo o montado. Deténlo primero (p. ej. en Droidspaces) antes de importar.",
            "⚠ This space appears active or mounted. Stop it first (e.g. in Droidspaces) before importing."));
        activeWarnTv.setTextColor(Color.parseColor("#E3B341"));
        activeWarnTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        activeWarnTv.setBackground(makeRoundedBg(activity, "#2B2111", "#9E6A03", 8));
        activeWarnTv.setPadding(dp(activity, 8), dp(activity, 6), dp(activity, 8), dp(activity, 6));
        activeWarnTv.setVisibility(View.GONE);
        LinearLayout.LayoutParams awLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        awLp.topMargin = dp(activity, 6);
        srcCard.addView(activeWarnTv, awLp);

        // Section 3: Destination & mode
        LinearLayout dstCard = makeSectionCard(activity, content,
            AppI18n.tr("DESTINO EN DEBIANTERM", "DEBIANTERM DESTINATION"));

        final EditText nameEdit = new EditText(activity);
        nameEdit.setSingleLine(true);
        nameEdit.setTextColor(Color.parseColor("#E6EDF3"));
        nameEdit.setHintTextColor(Color.parseColor("#6E7681"));
        nameEdit.setHint(AppI18n.tr("Nombre del espacio (ej. Debian Droidspaces)", "Space name (e.g. Debian Droidspaces)"));
        dstCard.addView(nameEdit);

        final TextView previewTv = new TextView(activity);
        previewTv.setTypeface(Typeface.MONOSPACE);
        previewTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        previewTv.setTextColor(Color.parseColor("#79C0FF"));
        previewTv.setPadding(0, dp(activity, 4), 0, dp(activity, 6));
        dstCard.addView(previewTv);

        TextView modeLbl = new TextView(activity);
        modeLbl.setText(AppI18n.tr("Modo de importación:", "Import mode:"));
        modeLbl.setTextColor(Color.parseColor("#8B949E"));
        modeLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        modeLbl.setTypeface(Typeface.DEFAULT_BOLD);
        dstCard.addView(modeLbl);

        final RadioGroup modeGroup = new RadioGroup(activity);
        modeGroup.setOrientation(LinearLayout.VERTICAL);

        final RadioButton rbCopy = new RadioButton(activity);
        rbCopy.setId(View.generateViewId());
        rbCopy.setText(AppI18n.tr(
            "Copiar (Seguro — conserva el original intacto)",
            "Copy (Safe — keeps original untouched)"));
        rbCopy.setTextColor(Color.parseColor("#E6EDF3"));
        rbCopy.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);

        final RadioButton rbMove = new RadioButton(activity);
        rbMove.setId(View.generateViewId());
        rbMove.setText(AppI18n.tr(
            "Mover (Instantáneo, 0 MB extra — traslada el archivo a DebianTerm)",
            "Move (Instant, 0 extra MB — transfers file into DebianTerm)"));
        rbMove.setTextColor(Color.parseColor("#E6EDF3"));
        rbMove.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);

        final RadioButton rbAdopt = new RadioButton(activity);
        rbAdopt.setId(View.generateViewId());
        rbAdopt.setText(AppI18n.tr(
            "Adoptar en el sitio (Instantáneo — ya está en /data/local/debian-containers)",
            "Adopt in place (Instant — already in /data/local/debian-containers)"));
        rbAdopt.setTextColor(Color.parseColor("#3FB950"));
        rbAdopt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        rbAdopt.setVisibility(View.GONE);

        modeGroup.addView(rbCopy);
        modeGroup.addView(rbMove);
        modeGroup.addView(rbAdopt);
        rbCopy.setChecked(true);
        dstCard.addView(modeGroup);

        final LinearLayout formatBox = new LinearLayout(activity);
        formatBox.setOrientation(LinearLayout.VERTICAL);
        formatBox.setPadding(0, dp(activity, 6), 0, 0);

        TextView fmtLbl = new TextView(activity);
        fmtLbl.setText(AppI18n.tr("Formato destino:", "Destination format:"));
        fmtLbl.setTextColor(Color.parseColor("#8B949E"));
        fmtLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        fmtLbl.setTypeface(Typeface.DEFAULT_BOLD);
        formatBox.addView(fmtLbl);

        final RadioGroup dstFmtGroup = new RadioGroup(activity);
        dstFmtGroup.setOrientation(LinearLayout.HORIZONTAL);
        final RadioButton rbDstImg = new RadioButton(activity);
        rbDstImg.setId(View.generateViewId());
        rbDstImg.setText(AppI18n.tr("Disco .img (ext4)", ".img Disk (ext4)"));
        rbDstImg.setTextColor(Color.parseColor("#E6EDF3"));
        rbDstImg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        rbDstImg.setPadding(0, 0, dp(activity, 12), 0);
        final RadioButton rbDstDir = new RadioButton(activity);
        rbDstDir.setId(View.generateViewId());
        rbDstDir.setText(AppI18n.tr("Carpeta (DIR)", "Directory (DIR)"));
        rbDstDir.setTextColor(Color.parseColor("#E6EDF3"));
        rbDstDir.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        dstFmtGroup.addView(rbDstImg);
        dstFmtGroup.addView(rbDstDir);
        rbDstImg.setChecked(true);
        formatBox.addView(dstFmtGroup);

        final LinearLayout sizeBox = new LinearLayout(activity);
        sizeBox.setOrientation(LinearLayout.VERTICAL);
        sizeBox.setPadding(0, dp(activity, 4), 0, 0);
        TextView sizeLbl = new TextView(activity);
        sizeLbl.setText(AppI18n.tr("Capacidad destino .img (sparse, se autoajusta si el origen ocupa más):",
            "Destination .img capacity (sparse, auto-expanded if source needs more):"));
        sizeLbl.setTextColor(Color.parseColor("#8B949E"));
        sizeLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        sizeBox.addView(sizeLbl);

        HorizontalScrollView sizeScroll = new HorizontalScrollView(activity);
        sizeScroll.setHorizontalScrollBarEnabled(false);
        final RadioGroup sizeGroup = new RadioGroup(activity);
        sizeGroup.setOrientation(LinearLayout.HORIZONTAL);
        final RadioButton rbSameSize = new RadioButton(activity);
        rbSameSize.setId(View.generateViewId());
        rbSameSize.setText(AppI18n.tr("Igual al origen", "Same as source"));
        rbSameSize.setTextColor(Color.parseColor("#3FB950"));
        rbSameSize.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        rbSameSize.setPadding(0, 0, dp(activity, 8), 0);
        sizeGroup.addView(rbSameSize);

        final int[] presetMbs = RootContainerManager.IMAGE_SIZE_PRESETS_MB;
        final RadioButton[] sizeBtns = new RadioButton[presetMbs.length];
        for (int i = 0; i < presetMbs.length; i++) {
            RadioButton rb = new RadioButton(activity);
            rb.setId(View.generateViewId());
            rb.setText(RootContainerManager.formatSizeMb(presetMbs[i]));
            rb.setTextColor(Color.parseColor("#E6EDF3"));
            rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            rb.setPadding(0, 0, dp(activity, 8), 0);
            sizeBtns[i] = rb;
            sizeGroup.addView(rb);
        }
        rbSameSize.setChecked(true);
        sizeScroll.addView(sizeGroup);
        sizeBox.addView(sizeScroll);
        formatBox.addView(sizeBox);
        dstCard.addView(formatBox);

        final Switch nsSwitch = new Switch(activity);
        nsSwitch.setText(AppI18n.tr("Aislamiento con Namespaces Linux", "Linux Namespaces isolation"));
        nsSwitch.setTextColor(Color.parseColor("#C9D1D9"));
        nsSwitch.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        nsSwitch.setChecked(true);
        nsSwitch.setPadding(0, dp(activity, 8), 0, dp(activity, 2));
        dstCard.addView(nsSwitch);

        final List<RootContainerManager.ContainerSpec> existingRoot = settings.getAllRootContainers();
        final SpaceImportManager.ImportCandidate[] selectedCand = new SpaceImportManager.ImportCandidate[1];
        final boolean[] programmaticPathEdit = new boolean[1];
        final List<LinearLayout> candidateCards = new ArrayList<>();

        final Runnable updatePreview = () -> {
            String src = srcPathEdit.getText().toString().trim();
            String rawName = nameEdit.getText().toString().trim();
            if (rawName.isEmpty()) {
                rawName = SpaceImportManager.deriveSuggestedName(src);
            }
            boolean isCopy = rbCopy.isChecked();
            boolean isAdopt = rbAdopt.isChecked() && rbAdopt.getVisibility() == View.VISIBLE;
            boolean srcIsImg = rbSrcImg.isChecked();

            formatBox.setVisibility(isCopy ? View.VISIBLE : View.GONE);
            sizeBox.setVisibility(isCopy && rbDstImg.isChecked() ? View.VISIBLE : View.GONE);
            rbSameSize.setVisibility(srcIsImg ? View.VISIBLE : View.GONE);
            if (!srcIsImg && rbSameSize.isChecked()) {
                for (int i = 0; i < presetMbs.length; i++) {
                    if (presetMbs[i] == RootContainerManager.DEFAULT_IMAGE_SIZE_MB) {
                        sizeBtns[i].setChecked(true);
                        break;
                    }
                }
            }
            SpaceImportManager.ImportCandidate sc = selectedCand[0];
            if (sc != null && sc.isImage() && sc.virtualSizeMb > 0) {
                rbSameSize.setText(AppI18n.trf("Igual (%s)", "Same (%s)",
                    SpaceImportManager.formatPreciseMb(sc.virtualSizeMb)));
                detectedSizeTv.setText("✓ " + sc.getSizeSummary()
                    + (isCopy ? "" : (" · " + AppI18n.tr("conserva tamaño original", "keeps original size"))));
                detectedSizeTv.setVisibility(View.VISIBLE);
            } else if (sc != null && !sc.isImage()) {
                detectedSizeTv.setText("✓ " + sc.getSizeSummary()
                    + (!sc.distroHint.isEmpty() ? (" · " + DebianUpgradeManager.shortDisplayName(sc.distroHint)) : ""));
                detectedSizeTv.setVisibility(View.VISIBLE);
            } else {
                rbSameSize.setText(AppI18n.tr("Igual al origen", "Same as source"));
                detectedSizeTv.setVisibility(View.GONE);
            }

            if (isAdopt && selectedCand[0] != null && selectedCand[0].canAdoptInPlace()) {
                RootContainerManager.ContainerSpec adSpec = SpaceImportManager.buildAdoptSpec(
                    selectedCand[0], rawName, nsSwitch.isChecked());
                String target = adSpec.isImageContainer() ? adSpec.imagePath : adSpec.rootfsPath;
                previewTv.setText("ID: " + adSpec.id + "  →  " + target + " (in-place)");
            } else {
                String id = RootContainerManager.ensureUniqueId(rawName, existingRoot);
                boolean dstIsImg = isCopy ? rbDstImg.isChecked() : srcIsImg;
                String target = dstIsImg
                    ? (RootContainerManager.BASE_CONTAINERS_DIR + "/" + id + ".img")
                    : (RootContainerManager.BASE_CONTAINERS_DIR + "/" + id + "/rootfs");
                previewTv.setText("ID: " + id + "  →  " + target);
            }
        };

        probeBtn.setOnClickListener(v -> {
            final String p = srcPathEdit.getText().toString().trim();
            if (!SpaceImportManager.isValidSourcePath(p)) {
                Toast.makeText(activity, AppI18n.tr("Escribe una ruta absoluta válida primero.", "Enter a valid absolute path first."), Toast.LENGTH_SHORT).show();
                return;
            }
            probeBtn.setEnabled(false);
            detectedSizeTv.setText(AppI18n.tr("Leyendo tamaño y estado...", "Reading size & status..."));
            detectedSizeTv.setVisibility(View.VISIBLE);
            bgExecutor.execute(() -> {
                final SpaceImportManager.ImportCandidate probed = SpaceImportManager.probeSinglePath(p);
                activity.runOnUiThread(() -> {
                    probeBtn.setEnabled(true);
                    if (probed == null) {
                        detectedSizeTv.setText(AppI18n.tr("⚠ No encontrado o no es un .img/rootfs Linux válido", "⚠ Not found or invalid Linux .img/rootfs"));
                        detectedSizeTv.setTextColor(Color.parseColor("#FF7B72"));
                        return;
                    }
                    detectedSizeTv.setTextColor(Color.parseColor("#3FB950"));
                    selectedCand[0] = probed;
                    programmaticPathEdit[0] = true;
                    try {
                        srcPathEdit.setText(probed.sourcePath);
                    } finally {
                        programmaticPathEdit[0] = false;
                    }
                    if (nameEdit.getText().toString().trim().isEmpty()) {
                        nameEdit.setText(probed.suggestedName);
                    }
                    if (probed.isImage()) {
                        rbSrcImg.setChecked(true);
                        rbDstImg.setChecked(true);
                        rbSameSize.setChecked(true);
                    } else {
                        rbSrcDir.setChecked(true);
                    }
                    if (probed.canAdoptInPlace()) {
                        rbAdopt.setVisibility(View.VISIBLE);
                    }
                    activeWarnTv.setVisibility(probed.activeOrMounted ? View.VISIBLE : View.GONE);
                    updatePreview.run();
                });
            });
        });

        srcPathEdit.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int after) {}
            @Override public void afterTextChanged(Editable s) {
                if (!programmaticPathEdit[0]) {
                    selectedCand[0] = null;
                    rbAdopt.setVisibility(View.GONE);
                    if (rbAdopt.isChecked()) rbCopy.setChecked(true);
                    activeWarnTv.setVisibility(View.GONE);
                    for (LinearLayout c : candidateCards) {
                        c.setBackground(makeRoundedBg(activity, "#0D1117", "#30363D", 8));
                    }
                    String t = s.toString().trim();
                    if (t.endsWith(".img")) {
                        rbSrcImg.setChecked(true);
                    }
                }
                updatePreview.run();
            }
        });
        nameEdit.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int after) {}
            @Override public void afterTextChanged(Editable s) { updatePreview.run(); }
        });
        modeGroup.setOnCheckedChangeListener((g, id) -> updatePreview.run());
        srcTypeGroup.setOnCheckedChangeListener((g, id) -> updatePreview.run());
        dstFmtGroup.setOnCheckedChangeListener((g, id) -> updatePreview.run());
        updatePreview.run();

        final Runnable runScan = () -> {
            rescanBtn.setEnabled(false);
            scanStatusTv.setText(AppI18n.tr("Escaneando almacenamiento...", "Scanning storage..."));
            detectedList.removeAllViews();
            candidateCards.clear();
            bgExecutor.execute(() -> {
                final List<SpaceImportManager.ImportCandidate> found =
                    SpaceImportManager.discoverImportables(settings.getAllRootContainers());
                activity.runOnUiThread(() -> {
                    rescanBtn.setEnabled(true);
                    detectedList.removeAllViews();
                    candidateCards.clear();
                    if (found.isEmpty()) {
                        scanStatusTv.setText(AppI18n.tr(
                            "No se detectaron espacios externos automáticamente. Puedes escribir la ruta abajo.",
                            "No external spaces detected automatically. You can type a path below."));
                        return;
                    }
                    scanStatusTv.setText(AppI18n.trf(
                        "%d espacio(s) encontrado(s) — toca uno para seleccionar:",
                        "%d space(s) found — tap one to select:",
                        found.size()));
                    for (final SpaceImportManager.ImportCandidate cand : found) {
                        final LinearLayout card = new LinearLayout(activity);
                        card.setOrientation(LinearLayout.VERTICAL);
                        card.setBackground(makeRoundedBg(activity, "#0D1117", "#30363D", 8));
                        card.setPadding(dp(activity, 10), dp(activity, 8), dp(activity, 10), dp(activity, 8));
                        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                        cLp.bottomMargin = dp(activity, 6);

                        LinearLayout topRow = new LinearLayout(activity);
                        topRow.setOrientation(LinearLayout.HORIZONTAL);
                        topRow.setGravity(Gravity.CENTER_VERTICAL);

                        TextView nm = new TextView(activity);
                        nm.setText(cand.suggestedName);
                        nm.setTextColor(Color.parseColor("#E6EDF3"));
                        nm.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
                        nm.setTypeface(Typeface.DEFAULT_BOLD);
                        nm.setSingleLine(true);
                        nm.setEllipsize(TextUtils.TruncateAt.END);
                        topRow.addView(nm, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                        String bFill = SpaceImportManager.ORIGIN_DROIDSPACES.equals(cand.sourceOrigin) ? "#1C2333"
                            : (SpaceImportManager.ORIGIN_DEBIANTERM_UNREGISTERED.equals(cand.sourceOrigin) ? "#11281B" : "#2B2111");
                        String bStroke = SpaceImportManager.ORIGIN_DROIDSPACES.equals(cand.sourceOrigin) ? "#388BFD"
                            : (SpaceImportManager.ORIGIN_DEBIANTERM_UNREGISTERED.equals(cand.sourceOrigin) ? "#238636" : "#9E6A03");
                        String bText = SpaceImportManager.ORIGIN_DROIDSPACES.equals(cand.sourceOrigin) ? "#79C0FF"
                            : (SpaceImportManager.ORIGIN_DEBIANTERM_UNREGISTERED.equals(cand.sourceOrigin) ? "#3FB950" : "#E3B341");
                        TextView origBadge = makeTonalBadge(activity,
                            cand.getOriginBadge() + " · " + (cand.isImage() ? ".img" : "DIR"),
                            bFill, bStroke, bText);
                        topRow.addView(origBadge);
                        card.addView(topRow);

                        TextView pathTv = new TextView(activity);
                        pathTv.setText(cand.sourcePath);
                        pathTv.setTextColor(Color.parseColor("#8B949E"));
                        pathTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
                        pathTv.setTypeface(Typeface.MONOSPACE);
                        pathTv.setSingleLine(true);
                        pathTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                        pathTv.setPadding(0, dp(activity, 3), 0, 0);
                        card.addView(pathTv);

                        String metaText = cand.getSizeSummary();
                        if (!cand.distroHint.isEmpty()) {
                            metaText = DebianUpgradeManager.shortDisplayName(cand.distroHint) + " · " + metaText;
                        }
                        if (cand.activeOrMounted) {
                            metaText += " · " + AppI18n.tr("⚠ Activo/Montado", "⚠ Active/Mounted");
                        }
                        TextView metaTv = new TextView(activity);
                        metaTv.setText(metaText);
                        metaTv.setTextColor(Color.parseColor(cand.activeOrMounted ? "#E3B341" : "#9EA7B3"));
                        metaTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
                        metaTv.setPadding(0, dp(activity, 2), 0, 0);
                        card.addView(metaTv);

                        card.setOnClickListener(v -> {
                            for (LinearLayout other : candidateCards) {
                                other.setBackground(makeRoundedBg(activity, "#0D1117", "#30363D", 8));
                            }
                            card.setBackground(makeRoundedBg(activity, "#162032", "#58A6FF", 8));
                            selectedCand[0] = cand;
                            programmaticPathEdit[0] = true;
                            try {
                                srcPathEdit.setText(cand.sourcePath);
                            } finally {
                                programmaticPathEdit[0] = false;
                            }
                            nameEdit.setText(cand.suggestedName);
                            if (cand.isImage()) {
                                rbSrcImg.setChecked(true);
                                rbDstImg.setChecked(true);
                                rbSameSize.setChecked(true);
                            } else {
                                rbSrcDir.setChecked(true);
                                for (int i = 0; i < presetMbs.length; i++) {
                                    if (presetMbs[i] == RootContainerManager.DEFAULT_IMAGE_SIZE_MB) {
                                        sizeBtns[i].setChecked(true);
                                        break;
                                    }
                                }
                            }
                            if (cand.canAdoptInPlace()) {
                                rbAdopt.setVisibility(View.VISIBLE);
                                rbAdopt.setChecked(true);
                            } else {
                                rbAdopt.setVisibility(View.GONE);
                                if (rbAdopt.isChecked()) rbCopy.setChecked(true);
                            }
                            activeWarnTv.setVisibility(cand.activeOrMounted ? View.VISIBLE : View.GONE);
                            updatePreview.run();
                        });

                        candidateCards.add(card);
                        detectedList.addView(card, cLp);
                    }
                });
            });
        };
        rescanBtn.setOnClickListener(v -> runScan.run());

        ScrollView scroll = new ScrollView(activity);
        scroll.addView(content);

        AlertDialog dialog = new AlertDialog.Builder(activity)
            .setTitle(AppI18n.tr("📥 Importar espacio existente", "📥 Import existing space"))
            .setView(scroll)
            .setPositiveButton(AppI18n.tr("Importar", "Import"), null)
            .setNegativeButton(AppI18n.tr("Cancelar", "Cancel"), null)
            .create();

        dialog.setOnShowListener(d -> {
            Button posBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            posBtn.setOnClickListener(v -> {
                final String srcPath = srcPathEdit.getText().toString().trim();
                if (!SpaceImportManager.isValidSourcePath(srcPath)) {
                    Toast.makeText(activity, AppI18n.tr(
                        "Ingresa una ruta absoluta válida (ej. /data/local/Droidspaces/Containers/debian/rootfs.img).",
                        "Enter a valid absolute path (e.g. /data/local/Droidspaces/Containers/debian/rootfs.img)."),
                        Toast.LENGTH_LONG).show();
                    return;
                }
                final String srcType = rbSrcImg.isChecked()
                    ? RootContainerManager.TYPE_IMG
                    : RootContainerManager.TYPE_DIR;
                final String importMode = (rbAdopt.isChecked() && rbAdopt.getVisibility() == View.VISIBLE)
                    ? SpaceImportManager.MODE_ADOPT
                    : (rbMove.isChecked() ? SpaceImportManager.MODE_MOVE : SpaceImportManager.MODE_COPY);

                if (SpaceImportManager.MODE_MOVE.equals(importMode)
                    && !SpaceImportManager.isMoveAllowedForPath(srcPath)) {
                    Toast.makeText(activity, AppI18n.tr(
                        "No se permite mover esta ruta protegida. Usa Copiar.",
                        "Moving this protected path is not allowed. Use Copy."), Toast.LENGTH_LONG).show();
                    return;
                }

                String displayName = nameEdit.getText().toString().trim();
                if (displayName.isEmpty()) {
                    displayName = SpaceImportManager.deriveSuggestedName(srcPath);
                }

                final boolean keepSourceSize = SpaceImportManager.MODE_COPY.equals(importMode)
                    && RootContainerManager.TYPE_IMG.equals(srcType)
                    && rbDstImg.isChecked()
                    && rbSameSize.isChecked();

                final RootContainerManager.ContainerSpec targetSpec;
                if (SpaceImportManager.MODE_ADOPT.equals(importMode)
                    && selectedCand[0] != null && selectedCand[0].canAdoptInPlace()) {
                    targetSpec = SpaceImportManager.buildAdoptSpec(selectedCand[0], displayName, nsSwitch.isChecked());
                } else {
                    String uniqueId = RootContainerManager.ensureUniqueId(displayName, settings.getAllRootContainers());
                    String dstType = SpaceImportManager.MODE_COPY.equals(importMode)
                        ? (rbDstImg.isChecked() ? RootContainerManager.TYPE_IMG : RootContainerManager.TYPE_DIR)
                        : srcType;
                    int sizeMb = (keepSourceSize && selectedCand[0] != null && selectedCand[0].virtualSizeMb > 0)
                        ? RootContainerManager.clampImageSizeMb(selectedCand[0].virtualSizeMb)
                        : RootContainerManager.DEFAULT_IMAGE_SIZE_MB;
                    if (!keepSourceSize) {
                        for (int i = 0; i < sizeBtns.length; i++) {
                            if (sizeBtns[i].isChecked()) {
                                sizeMb = presetMbs[i];
                                break;
                            }
                        }
                    }
                    String hint = selectedCand[0] != null ? selectedCand[0].distroHint : "";
                    String rel = SpaceImportManager.detectDistroReleaseFromHint(hint);
                    targetSpec = RootContainerManager.ContainerSpec.createManaged(
                        uniqueId, displayName, dstType, rel, sizeMb, nsSwitch.isChecked());
                }

                final Runnable doExecute = () -> {
                    dialog.dismiss();
                    LinearLayout progBox = new LinearLayout(activity);
                    progBox.setOrientation(LinearLayout.HORIZONTAL);
                    progBox.setGravity(Gravity.CENTER_VERTICAL);
                    progBox.setBackgroundColor(Color.parseColor("#0D1117"));
                    progBox.setPadding(dp(activity, 18), dp(activity, 18), dp(activity, 18), dp(activity, 18));
                    ProgressBar pb = new ProgressBar(activity);
                    progBox.addView(pb);
                    TextView msg = new TextView(activity);
                    msg.setText(SpaceImportManager.MODE_COPY.equals(importMode)
                        ? AppI18n.tr("Copiando rootfs y preparando espacio nativo...",
                            "Copying rootfs & preparing native space...")
                        : AppI18n.tr("Importando y registrando espacio nativo...",
                            "Importing & registering native space..."));
                    msg.setTextColor(Color.parseColor("#E6EDF3"));
                    msg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
                    msg.setPadding(dp(activity, 14), 0, 0, 0);
                    progBox.addView(msg, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                    AlertDialog progDlg = new AlertDialog.Builder(activity)
                        .setTitle(AppI18n.tr("Importando espacio", "Importing space"))
                        .setView(progBox)
                        .setCancelable(false)
                        .create();
                    progDlg.show();

                    bgExecutor.execute(() -> {
                        List<SpaceBindMount> mounts = settings.getSpaceBindMounts(
                            SpaceBindMount.spaceKey(true, targetSpec.id));
                        final SpaceImportManager.ImportResult res = SpaceImportManager.executeImport(
                            srcPath, srcType, importMode, targetSpec, keepSourceSize, mounts);
                        activity.runOnUiThread(() -> {
                            try { progDlg.dismiss(); } catch (Throwable ignored) {}
                            if (res.success && res.finalSpec != null) {
                                settings.upsertCustomRootContainer(res.finalSpec);
                                Toast.makeText(activity, res.message, Toast.LENGTH_LONG).show();
                                if (onImported != null) onImported.run();
                            } else {
                                String detail = res.message;
                                if (res.logs != null && !res.logs.isEmpty() && !res.logs.equals(res.message)) {
                                    String tail = res.logs.length() > 1200
                                        ? res.logs.substring(res.logs.length() - 1200)
                                        : res.logs;
                                    detail = res.message + "\n\n--- Log ---\n" + tail;
                                }
                                ScrollView errScroll = new ScrollView(activity);
                                TextView errTv = new TextView(activity);
                                errTv.setText(detail);
                                errTv.setTextColor(Color.parseColor("#E6EDF3"));
                                errTv.setTypeface(Typeface.MONOSPACE);
                                errTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                                errTv.setPadding(dp(activity, 16), dp(activity, 12), dp(activity, 16), dp(activity, 12));
                                errTv.setTextIsSelectable(true);
                                errScroll.setBackgroundColor(Color.parseColor("#0D1117"));
                                errScroll.addView(errTv);
                                new AlertDialog.Builder(activity)
                                    .setTitle(AppI18n.tr("No se pudo importar", "Import failed"))
                                    .setView(errScroll)
                                    .setPositiveButton("OK", null)
                                    .show();
                            }
                        });
                    });
                };

                if (SpaceImportManager.MODE_MOVE.equals(importMode)) {
                    new AlertDialog.Builder(activity)
                        .setTitle(AppI18n.tr("Confirmar movimiento", "Confirm move"))
                        .setMessage(AppI18n.trf(
                            "Se moverá '%s' a '%s' (0 MB extra). Si provenía de Droidspaces, ya no arrancará desde esa app.\n\n¿Continuar?",
                            "'%s' will be moved to '%s' (0 extra MB). If it came from Droidspaces, it will no longer boot from that app.\n\nContinue?",
                            srcPath, targetSpec.isImageContainer() ? targetSpec.imagePath : targetSpec.rootfsPath))
                        .setPositiveButton(AppI18n.tr("Mover", "Move"), (cd, cw) -> doExecute.run())
                        .setNegativeButton(AppI18n.tr("Cancelar", "Cancel"), null)
                        .show();
                } else {
                    doExecute.run();
                }
            });
        });

        dialog.show();
        runScan.run();
    }

    private static LinearLayout makeSectionCard(Context ctx, LinearLayout parent, String headerText) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(makeRoundedBg(ctx, "#161B22", "#30363D", 10));
        card.setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(ctx, 10);
        TextView hdr = new TextView(ctx);
        hdr.setText(headerText);
        hdr.setTextColor(Color.parseColor("#8B949E"));
        hdr.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        hdr.setTypeface(Typeface.DEFAULT_BOLD);
        hdr.setPadding(0, 0, 0, dp(ctx, 6));
        card.addView(hdr);
        parent.addView(card, lp);
        return card;
    }

    // -------------------------------------------------------------------------
    // Shared GitHub/Debian Dark UI Primitives
    // -------------------------------------------------------------------------

    private static int dp(Context ctx, int value) {
        return Math.round(value * ctx.getResources().getDisplayMetrics().density);
    }

    private static GradientDrawable makeRoundedBg(Context ctx, String fillHex, String strokeHex, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.parseColor(fillHex));
        d.setCornerRadius(dp(ctx, radiusDp));
        if (strokeHex != null && !strokeHex.isEmpty()) {
            d.setStroke(dp(ctx, 1), Color.parseColor(strokeHex));
        }
        return d;
    }

    private static TextView makeTonalBadge(Context ctx, String text, String fillHex, String strokeHex, String textHex) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(Color.parseColor(textHex));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(ctx, 7), dp(ctx, 2), dp(ctx, 7), dp(ctx, 2));
        tv.setBackground(makeRoundedBg(ctx, fillHex, strokeHex, 10));
        return tv;
    }

    private static Button makeFilledButton(Context ctx, String text, String bgHex, View.OnClickListener listener) {
        Button b = new Button(ctx);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setBackground(makeRoundedBg(ctx, bgHex, null, 8));
        b.setMinHeight(0);
        b.setMinimumHeight(dp(ctx, 36));
        b.setPadding(dp(ctx, 10), dp(ctx, 6), dp(ctx, 10), dp(ctx, 6));
        if (listener != null) b.setOnClickListener(listener);
        return b;
    }

    private static Button makeOutlinedButton(Context ctx, String text, String textHex, View.OnClickListener listener) {
        Button b = new Button(ctx);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(Color.parseColor(textHex));
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        b.setBackground(makeRoundedBg(ctx, "#21262D", "#30363D", 8));
        b.setMinHeight(0);
        b.setMinimumHeight(dp(ctx, 36));
        b.setPadding(dp(ctx, 10), dp(ctx, 6), dp(ctx, 10), dp(ctx, 6));
        if (listener != null) b.setOnClickListener(listener);
        return b;
    }
}
