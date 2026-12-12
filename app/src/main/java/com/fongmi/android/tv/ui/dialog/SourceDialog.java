package com.fongmi.android.tv.ui.dialog;

import android.text.InputType;
import android.text.format.DateFormat;
import android.widget.EditText;
import android.widget.LinearLayout;

import androidx.fragment.app.FragmentActivity;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.api.source.SourceHealth;
import com.fongmi.android.tv.api.source.SourceManager;
import com.fongmi.android.tv.api.source.SourceSetting;
import com.fongmi.android.tv.api.source.SourceStore;
import com.fongmi.android.tv.databinding.DialogSourceBinding;
import com.fongmi.android.tv.ui.adapter.SourceAdapter;
import com.fongmi.android.tv.utils.ResUtil;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.List;

/**
 * 「自動倉口」設定與檢測結果。電視版與手機版共用。
 */
public class SourceDialog extends BaseAlertDialog implements SourceAdapter.OnClickListener, SourceManager.Listener {

    private DialogSourceBinding binding;
    private SourceAdapter adapter;
    private Runnable onChanged;
    private boolean quick;

    public static SourceDialog create() {
        return new SourceDialog();
    }

    /**
     * 首頁「換倉口」用的精簡模式：只列出可用的倉口，點一下就切換。
     */
    public SourceDialog quick() {
        this.quick = true;
        return this;
    }

    public SourceDialog onChanged(Runnable onChanged) {
        this.onChanged = onChanged;
        return this;
    }

    public void show(FragmentActivity activity) {
        show(activity.getSupportFragmentManager(), null);
    }

    /**
     * 設定頁上的一行摘要，例如「開 · 8/10 可用 · 上次 12:30」。
     */
    public static String getSummary() {
        String state = ResUtil.getString(SourceSetting.isEnabled() ? R.string.source_on : R.string.source_off);
        long last = SourceSetting.getLastCheck();
        if (last <= 0) return state + " · " + ResUtil.getString(R.string.source_never);
        List<SourceHealth> items = SourceStore.get().getAll();
        int ok = 0;
        for (SourceHealth item : items) if (item.isOk()) ok++;
        String time = DateFormat.format("MM/dd HH:mm", last).toString();
        return ResUtil.getString(R.string.source_summary, state, ok, items.size(), time);
    }

    @Override
    protected ViewBinding getBinding() {
        return binding = DialogSourceBinding.inflate(getLayoutInflater());
    }

    @Override
    protected MaterialAlertDialogBuilder getBuilder() {
        return builder().setView(getBinding().getRoot());
    }

    @Override
    protected void initView() {
        adapter = new SourceAdapter(this);
        binding.recycler.setItemAnimator(null);
        binding.recycler.setAdapter(adapter);
        if (quick) {
            binding.title.setText(R.string.source_pick);
            binding.actions.setVisibility(android.view.View.GONE);
            binding.actions2.setVisibility(android.view.View.GONE);
            binding.actions3.setVisibility(android.view.View.GONE);
        }
        refresh();
    }

    @Override
    protected void initEvent() {
        binding.auto.setOnClickListener(v -> toggleAuto());
        binding.interval.setOnClickListener(v -> nextInterval());
        binding.catalog.setOnClickListener(v -> editCatalog());
        binding.check.setOnClickListener(v -> checkNow());
        binding.fallbackSite.setOnClickListener(v -> {
            com.fongmi.android.tv.setting.Setting.putAutoFallback(!com.fongmi.android.tv.setting.Setting.isAutoFallback());
            refresh();
        });
        binding.fallbackDepot.setOnClickListener(v -> {
            SourceSetting.putDepotFallback(!SourceSetting.isDepotFallback());
            refresh();
        });
    }

    @Override
    public void onStart() {
        super.onStart();
        setWidth(getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT ? 0.94f : 0.75f);
        SourceManager.get().addListener(this);
        if (SourceManager.get().isRunning()) onProgress(SourceManager.get().getDone(), SourceManager.get().getTotal());
        if (quick) binding.recycler.post(() -> {
            if (binding != null && binding.recycler.getChildCount() > 0) binding.recycler.getChildAt(0).requestFocus();
        });
        else binding.check.requestFocus();
    }

    @Override
    public void onStop() {
        super.onStop();
        SourceManager.get().removeListener(this);
    }

    private void refresh() {
        binding.auto.setText(getString(R.string.source_auto, getString(SourceSetting.isEnabled() ? R.string.source_on : R.string.source_off)));
        binding.fallbackSite.setText(getString(R.string.source_fallback_site, getString(com.fongmi.android.tv.setting.Setting.isAutoFallback() ? R.string.source_on : R.string.source_off)));
        binding.fallbackDepot.setText(getString(R.string.source_fallback_depot, getString(SourceSetting.isDepotFallback() ? R.string.source_on : R.string.source_off)));
        binding.interval.setText(getString(R.string.source_interval, SourceSetting.getIntervalHours()));
        binding.check.setText(SourceManager.get().isRunning() ? R.string.source_cancel : R.string.source_check_now);
        List<SourceHealth> items = SourceStore.get().getRanked();
        if (quick) items = usable(items);
        adapter.setItems(items, VodConfig.getUrl());
        binding.status.setText(items.isEmpty() ? getString(R.string.source_empty) : getSummary());
        if (onChanged != null) onChanged.run();
    }

    private static List<SourceHealth> usable(List<SourceHealth> items) {
        List<SourceHealth> result = new java.util.ArrayList<>();
        for (SourceHealth item : items) if (item.isOk()) result.add(item);
        return result;
    }

    private void toggleAuto() {
        SourceSetting.putEnabled(!SourceSetting.isEnabled());
        refresh();
    }

    private void nextInterval() {
        int current = SourceSetting.getIntervalHours();
        int next = SourceSetting.INTERVALS[0];
        for (int i = 0; i < SourceSetting.INTERVALS.length; i++) {
            if (SourceSetting.INTERVALS[i] == current) next = SourceSetting.INTERVALS[(i + 1) % SourceSetting.INTERVALS.length];
        }
        SourceSetting.putIntervalHours(next);
        SourceManager.get().reschedule();
        refresh();
    }

    private void editCatalog() {
        int padding = ResUtil.dp2px(24);
        LinearLayout layout = new LinearLayout(requireContext());
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(padding, padding / 2, padding, 0);
        EditText catalogs = new EditText(requireContext());
        catalogs.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_VARIATION_URI);
        catalogs.setMinLines(3);
        catalogs.setHint(R.string.source_catalogs_hint);
        catalogs.setText(SourceSetting.getCatalogText());
        EditText proxy = new EditText(requireContext());
        proxy.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        proxy.setSingleLine(true);
        proxy.setHint(R.string.source_proxy_hint);
        proxy.setText(SourceSetting.getGithubProxy());
        layout.addView(catalogs);
        layout.addView(proxy);
        new MaterialAlertDialogBuilder(requireActivity()).setTitle(R.string.source_catalogs).setView(layout).setNegativeButton(R.string.dialog_negative, null).setNeutralButton(R.string.source_reset, (dialog, which) -> {
            SourceSetting.putCatalogText(SourceSetting.DEFAULT_CATALOG);
            SourceSetting.putGithubProxy("");
        }).setPositiveButton(R.string.dialog_positive, (dialog, which) -> {
            SourceSetting.putCatalogText(catalogs.getText().toString());
            SourceSetting.putGithubProxy(proxy.getText().toString());
        }).show();
    }

    private void checkNow() {
        if (SourceManager.get().isRunning()) SourceManager.get().cancel();
        else SourceManager.get().checkAll(false);
        binding.check.setText(SourceManager.get().isRunning() ? R.string.source_cancel : R.string.source_check_now);
    }

    @Override
    public void onItemClick(SourceHealth item) {
        if (!item.isOk()) return;
        SourceManager.get().switchTo(item);
        dismiss();
    }

    @Override
    public void onProgress(int done, int total) {
        if (binding == null) return;
        binding.status.setText(getString(R.string.source_checking, done, total));
        binding.check.setText(R.string.source_cancel);
    }

    @Override
    public void onFinish() {
        if (binding != null && isAdded()) refresh();
    }
}
