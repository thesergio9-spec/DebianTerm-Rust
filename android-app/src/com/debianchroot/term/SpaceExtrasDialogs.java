package com.debianchroot.term;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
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
