/*
 * Copyright (C) 2011-2012 Dominik Schürmann <dominik@dominikschuermann.de>
 *
 * This file is part of AdAway.
 *
 * AdAway is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * AdAway is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with AdAway.  If not, see <http://www.gnu.org/licenses/>.
 *
 */

package org.adaway.ui.hosts;

import android.app.Activity;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.coordinatorlayout.widget.CoordinatorLayout;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.floatingactionbutton.FloatingActionButton;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import org.adaway.AdAwayApplication;
import org.adaway.R;
import org.adaway.db.AppDatabase;
import org.adaway.db.dao.HostsSourceDao;
import org.adaway.db.entity.HostsSource;
import org.adaway.helper.PreferenceHelper;
import org.adaway.model.adblocking.AdBlockMethod;
import org.adaway.model.source.SourceUpdateService;
import org.adaway.ui.adblocking.ApplyConfigurationSnackbar;
import org.adaway.ui.home.HomeActivity;
import org.adaway.ui.home.VpnLeakStatusObserver;
import org.adaway.ui.source.SourceEditActivity;
import org.adaway.util.AppExecutors;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

import static org.adaway.ui.source.SourceEditActivity.SOURCE_ID;

/**
 * This class is a {@link Fragment} to display and manage hosts sources.
 * <p>
 * Uses a categorized view inspired by uBlock Origin, organizing filter lists
 * into expandable categories (Ads, Privacy, Malware, Social, etc.).
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
public class HostsSourcesFragment extends Fragment implements HostsSourcesViewCallback {
    /**
     * The view model (<code>null</code> if view is not created).
     */
    private HostsSourcesViewModel mViewModel;
    private CategorizedSourcesAdapter mAdapter;
    private CoordinatorLayout coordinatorLayout;
    @Nullable
    private BottomSheetDialog mAddSourceSheet;
    private List<HostsSource> lastSources = new ArrayList<>();

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        // Get activity
        Activity activity = requireActivity();
        // Initialize view model
        this.mViewModel = new ViewModelProvider(requireActivity()).get(HostsSourcesViewModel.class);
        LifecycleOwner lifecycleOwner = getViewLifecycleOwner();
        // Create fragment view
        View view = inflater.inflate(R.layout.hosts_sources_fragment, container, false);
        setHasOptionsMenu(true);
        
        /*
         * Configure snackbar.
         */
        // Get lists layout to attached snackbar to
        coordinatorLayout = view.findViewById(R.id.coordinator);
        // Create apply snackbar
        ApplyConfigurationSnackbar applySnackbar =
                new ApplyConfigurationSnackbar(coordinatorLayout, this.mViewModel);
        // Bind snackbar to view models
        this.mViewModel.getApplyStatus().observe(lifecycleOwner,
                status -> applySnackbar.refreshSourceState());
        this.mViewModel.getHostsSources().observe(lifecycleOwner, this.mViewModel::onSourcesChanged);
        if (PreferenceHelper.getAdBlockMethod(requireContext()) == AdBlockMethod.VPN) {
            lifecycleOwner.getLifecycle().addObserver(
                    new VpnLeakStatusObserver(requireContext(),
                            this.mViewModel::onVpnStateChanged));
        }
        WorkManager.getInstance(requireContext())
                .getWorkInfosForUniqueWorkLiveData(SourceUpdateService.WORK_NAME_NOW)
                .observe(lifecycleOwner, work -> {
                    // REPLACE creates a single update-now request, not an apply chain.
                    if (work == null) return;
                    WorkInfo info = work.size() == 1 ? work.get(0) : null;
                    boolean succeeded = info != null && info.getState() == WorkInfo.State.SUCCEEDED;
                    this.mViewModel.observeAutomaticWork(info == null ? null : info.getId().toString(),
                            succeeded, succeeded ? info.getOutputData().getString(
                                    SourceUpdateService.APPLIED_CONFIGURATION) : null,
                            succeeded ? info.getOutputData().getString(
                                    SourceUpdateService.DOWNLOADED_CONFIGURATION) : null);
                });
        
        /*
         * Configure recycler view with categorized adapter.
         */
        RecyclerView recyclerView = view.findViewById(R.id.hosts_sources_list);
        recyclerView.setHasFixedSize(false); // Categories expand/collapse
        
        // Use LinearLayoutManager
        LinearLayoutManager linearLayoutManager = new LinearLayoutManager(activity);
        recyclerView.setLayoutManager(linearLayoutManager);
        
        // Create the new categorized adapter (uBlock-style)
        SourceCategoryViewState categoryState =
                new ViewModelProvider(requireActivity()).get(SourceCategoryViewState.class);
        mAdapter = new CategorizedSourcesAdapter(this, categoryState);
        recyclerView.setAdapter(mAdapter);
        TextView checkMessage = view.findViewById(R.id.source_metadata_check_message);
        View checkStatus = view.findViewById(R.id.source_metadata_check_status);
        View dismissCheck = view.findViewById(R.id.dismiss_source_metadata_check);
        dismissCheck.setOnClickListener(v -> mViewModel.dismissMetadataCheck());
        mViewModel.getMetadataCheckMessage().observe(lifecycleOwner, message -> {
            checkStatus.setVisibility(message == null ? View.GONE : View.VISIBLE);
            if (message != null) {
                checkMessage.setText(message);
                dismissCheck.setVisibility(message == R.string.status_check ? View.GONE : View.VISIBLE);
            }
        });
        View selectionError = view.findViewById(R.id.source_selection_error);
        mViewModel.getFailedSelections().observe(lifecycleOwner, failed -> {
            selectionError.setVisibility(failed.isEmpty() ? View.GONE : View.VISIBLE);
            // A rolled-back transaction does not cause Room to emit.
            if (!failed.isEmpty()) mAdapter.updateSources(lastSources);
        });
        
        // Bind adapter to view model
        this.mViewModel.getHostsSources().observe(lifecycleOwner, sources -> {
            lastSources = sources != null ? new ArrayList<>(sources) : new ArrayList<>();
            mAdapter.updateSources(sources);
        });
        
        /*
         * Add floating action button for adding sources.
         * Shows a bottom sheet with options to browse catalog or add custom.
         */
        FloatingActionButton button = view.findViewById(R.id.hosts_sources_add);
        button.setOnClickListener(actionButton -> showAddSourceOptions());
        
        // Return fragment view
        return view;
    }

    @Override
    public void onDestroyView() {
        BottomSheetDialog sheet = mAddSourceSheet;
        mAddSourceSheet = null;
        if (sheet != null) sheet.dismiss();
        super.onDestroyView();
    }

    @Override
    public void onCreateOptionsMenu(@NonNull Menu menu, @NonNull MenuInflater inflater) {
        inflater.inflate(R.menu.hosts_sources_menu, menu);
        super.onCreateOptionsMenu(menu, inflater);
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        return handleMenuItem(item) || super.onOptionsItemSelected(item);
    }

    boolean handleMenuItem(@NonNull MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.action_hosts_check_updates) {
            mViewModel.checkForSourceUpdates();
            return true;
        } else if (id == R.id.action_hosts_update_all) {
            updateAllSources();
            return true;
        } else if (id == R.id.action_hosts_save_filter_set) {
            promptSaveFilterSet();
            return true;
        } else if (id == R.id.action_hosts_apply_filter_set) {
            promptApplyFilterSet();
            return true;
        } else if (id == R.id.action_hosts_schedule_filter_set) {
            promptScheduleFilterSet();
            return true;
        } else if (id == R.id.action_hosts_manage_filter_sets) {
            promptManageFilterSets();
            return true;
        } else if (id == R.id.action_hosts_manage_schedules) {
            startActivity(new Intent(requireContext(), SchedulesActivity.class));
            return true;
        }
        return false;
    }

    @Override
    public void requestAddCustomSource() {
        showAddSourceOptions();
    }

    private void promptSaveFilterSet() {
        TextInputLayout layout = new TextInputLayout(requireContext());
        layout.setHint(getString(R.string.filter_set_name_hint));
        TextInputEditText editText = new TextInputEditText(requireContext());
        layout.addView(editText);

        androidx.appcompat.app.AlertDialog dialog = new androidx.appcompat.app.AlertDialog.Builder(requireContext())
                .setTitle(R.string.menu_save_filter_set)
                .setView(layout)
                .setPositiveButton(R.string.button_save, null)
                .setNegativeButton(R.string.button_cancel, null)
                .create();
        dialog.setOnShowListener(ignored ->
                dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE)
                        .setOnClickListener(view -> {
                            String rawName = editText.getText() != null
                                    ? editText.getText().toString() : "";
                            FilterSetStore.SetNameValidation validation =
                                    FilterSetStore.validateSetName(rawName,
                                            FilterSetStore.getSetNames(requireContext()));
                            int error = getFilterSetNameError(validation);
                            if (error != 0) {
                                layout.setError(getString(error));
                                return;
                            }
                            layout.setError(null);
                            String name = FilterSetStore.normalizeActiveProfile(rawName);
                            saveFilterSet(name);
                            dialog.dismiss();
                        }));
        dialog.show();
    }

    private void promptManageFilterSets() {
        List<String> names = getManageableFilterSetNames();
        if (names.isEmpty()) {
            Toast.makeText(requireContext(), R.string.filter_set_manage_none, Toast.LENGTH_SHORT).show();
            return;
        }
        String[] arr = names.toArray(new String[0]);
        new androidx.appcompat.app.AlertDialog.Builder(requireContext())
                .setTitle(R.string.filter_set_manage_title)
                .setItems(arr, (dialog, which) -> showManageFilterSetActions(arr[which]))
                .setNegativeButton(R.string.button_cancel, null)
                .show();
    }

    @NonNull
    private List<String> getManageableFilterSetNames() {
        List<String> names = new ArrayList<>(FilterSetStore.getSetNames(requireContext()));
        names.removeIf(name -> FilterSetStore.isReservedSetName(name));
        Collections.sort(names, (left, right) -> FilterSetStore.canonicalSetName(left)
                .compareTo(FilterSetStore.canonicalSetName(right)));
        return names;
    }

    private void showManageFilterSetActions(@NonNull String name) {
        CharSequence[] actions = new CharSequence[]{
                getString(R.string.filter_set_rename),
                getString(R.string.filter_set_delete)
        };
        new androidx.appcompat.app.AlertDialog.Builder(requireContext())
                .setTitle(getString(R.string.filter_set_manage_actions_title, name))
                .setItems(actions, (dialog, which) -> {
                    if (which == 0) {
                        promptRenameFilterSet(name);
                    } else {
                        confirmDeleteFilterSet(name);
                    }
                })
                .setNegativeButton(R.string.button_cancel, null)
                .show();
    }

    private void promptRenameFilterSet(@NonNull String name) {
        TextInputLayout layout = new TextInputLayout(requireContext());
        layout.setHint(getString(R.string.filter_set_name_hint));
        TextInputEditText editText = new TextInputEditText(requireContext());
        editText.setText(name);
        editText.setSelectAllOnFocus(true);
        layout.addView(editText);

        androidx.appcompat.app.AlertDialog dialog =
                new androidx.appcompat.app.AlertDialog.Builder(requireContext())
                        .setTitle(R.string.filter_set_rename_title)
                        .setView(layout)
                        .setPositiveButton(R.string.filter_set_rename, null)
                        .setNegativeButton(R.string.button_cancel, null)
                        .create();
        dialog.setOnShowListener(ignored ->
                dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE)
                        .setOnClickListener(view -> {
                            String rawName = editText.getText() != null
                                    ? editText.getText().toString() : "";
                            Set<String> existingNames =
                                    new HashSet<>(FilterSetStore.getSetNames(requireContext()));
                            existingNames.remove(name);
                            FilterSetStore.SetNameValidation validation =
                                    FilterSetStore.validateSetName(rawName, existingNames);
                            int error = getFilterSetNameError(validation);
                            if (error != 0) {
                                layout.setError(getString(error));
                                return;
                            }
                            layout.setError(null);
                            String newName = FilterSetStore.normalizeActiveProfile(rawName);
                            if (FilterSetStore.renameSet(requireContext(), name, newName)) {
                                Toast.makeText(requireContext(), R.string.filter_set_renamed, Toast.LENGTH_SHORT).show();
                            }
                            dialog.dismiss();
                        }));
        dialog.show();
    }

    private void confirmDeleteFilterSet(@NonNull String name) {
        new androidx.appcompat.app.AlertDialog.Builder(requireContext())
                .setTitle(R.string.filter_set_delete_title)
                .setMessage(getString(R.string.filter_set_delete_message, name))
                .setPositiveButton(R.string.filter_set_delete, (dialog, which) -> {
                    if (FilterSetStore.deleteSet(requireContext(), name)) {
                        Toast.makeText(requireContext(), R.string.filter_set_deleted, Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(R.string.button_cancel, null)
                .show();
    }

    private int getFilterSetNameError(@NonNull FilterSetStore.SetNameValidation validation) {
        switch (validation) {
            case EMPTY:
                return R.string.filter_set_name_empty;
            case RESERVED:
                return R.string.filter_set_name_reserved;
            case DUPLICATE:
                return R.string.filter_set_name_duplicate;
            case OK:
            default:
                return 0;
        }
    }

    private void saveFilterSet(String name) {
        Context appCtx = requireContext().getApplicationContext();
        View anchor = coordinatorLayout;
        AppExecutors executors = AppExecutors.getInstance();
        // Snapshot and assign the active profile in one queue entry, after earlier switch writes.
        CompletableFuture.supplyAsync(() -> {
            Set<String> enabledUrls = AppDatabase.getInstance(appCtx).hostsSourceDao().getEnabled()
                    .stream().map(HostsSource::getUrl).collect(Collectors.toSet());
            if (FilterSetStore.PROFILE_CUSTOM.equals(name)) {
                FilterSetStore.saveCustomProfile(appCtx, enabledUrls);
            } else {
                int error = getFilterSetNameError(FilterSetStore.validateSetName(name,
                        FilterSetStore.getSetNames(appCtx)));
                if (error != 0) return error;
                FilterSetStore.saveSet(appCtx, name, enabledUrls);
                FilterSetStore.setActiveProfile(appCtx, name);
            }
            return R.string.filter_set_saved;
        }, executors.diskIO()).whenCompleteAsync((message, failure) -> {
            if (anchor.isAttachedToWindow()) {
                Toast.makeText(appCtx, failure == null ? message : R.string.source_edit_save_failed,
                        Toast.LENGTH_SHORT).show();
            }
        }, executors.mainThread());
    }

    private void promptApplyFilterSet() {
        Set<String> names = FilterSetStore.getSetNames(requireContext());
        if (names == null || names.isEmpty()) {
            Toast.makeText(requireContext(), R.string.filter_set_none, Toast.LENGTH_SHORT).show();
            return;
        }
        String[] arr = names.toArray(new String[0]);
        new androidx.appcompat.app.AlertDialog.Builder(requireContext())
                .setTitle(R.string.menu_apply_filter_set)
                .setItems(arr, (d, which) -> previewApplyFilterSet(arr[which]))
                .setNegativeButton(R.string.button_cancel, null)
                .show();
    }

    private void previewApplyFilterSet(@NonNull String name) {
        android.content.Context appCtx = requireContext().getApplicationContext();
        if (!FilterSetStore.hasSet(appCtx, name) || !FilterSetStore.hasSetUrls(appCtx, name)) {
            Toast.makeText(requireContext(), R.string.filter_set_missing, Toast.LENGTH_SHORT).show();
            return;
        }
        Set<String> targetUrls = FilterSetStore.getSetUrls(appCtx, name);
        applyFilterSet(name, targetUrls);
    }

    private void applyFilterSet(@NonNull String name, @NonNull Set<String> enabledUrls) {
        Context appCtx = requireContext().getApplicationContext();
        // Both the first confirmation and any retry belong to the set that was previewed.
        String id = FilterSetStore.getSetIdForDisplayName(appCtx, name);
        FilterProfileDiff diff = selectionImpact(lastSources, enabledUrls);
        boolean active = name.equals(FilterSetStore.getActiveProfile(appCtx));
        boolean exact = !diff.hasChanges() && diff.getMissingCount() == 0;
        if (exact && (active || !diff.isEmptyProfile())) {
            showNoChangeFilterSetDialog(name, active, (dialog, which) ->
                    applyConfirmedFilterSet(name, enabledUrls, id, diff, true));
            return;
        }
        DialogInterface.OnClickListener confirm = (dialog, which) ->
                applyConfirmedFilterSet(name, enabledUrls, id, diff, false);
        if (diff.isEmptyProfile()) {
            showEmptyFilterSetConfirmation(diff, confirm);
        } else if (diff.isMissingOnlyProfile()) {
            showMissingOnlyFilterSetConfirmation(diff, confirm);
        } else {
            showApplyFilterSetConfirmation(name, diff, confirm);
        }
    }

    private void showEmptyFilterSetConfirmation(@NonNull FilterProfileDiff diff,
            DialogInterface.OnClickListener confirm) {
        new androidx.appcompat.app.AlertDialog.Builder(requireContext())
                .setTitle(R.string.filter_set_apply_empty_title)
                .setMessage(getString(R.string.filter_set_apply_empty_message,
                        diff.getDisableCount()))
                .setPositiveButton(R.string.checkbox_list_context_apply, confirm)
                .setNegativeButton(R.string.button_cancel, null)
                .show();
    }

    private void showMissingOnlyFilterSetConfirmation(@NonNull FilterProfileDiff diff,
            DialogInterface.OnClickListener confirm) {
        new androidx.appcompat.app.AlertDialog.Builder(requireContext())
                .setTitle(R.string.filter_set_apply_missing_only_title)
                .setMessage(getString(R.string.filter_set_apply_missing_only_message,
                        diff.getDisableCount()))
                .setPositiveButton(R.string.checkbox_list_context_apply, confirm)
                .setNegativeButton(R.string.button_cancel, null)
                .show();
    }

    private void showNoChangeFilterSetDialog(@NonNull String name, boolean active,
            DialogInterface.OnClickListener confirm) {
        androidx.appcompat.app.AlertDialog.Builder builder =
                new androidx.appcompat.app.AlertDialog.Builder(requireContext())
                        .setTitle(R.string.filter_set_apply_no_change_title)
                        .setMessage(active
                                ? getString(R.string.filter_set_apply_no_change_active_message)
                                : getString(R.string.filter_set_apply_set_active_message, name));
        if (active) {
            builder.setPositiveButton(R.string.button_close, null);
        } else {
            builder.setPositiveButton(R.string.filter_set_apply_set_active_button, confirm)
                    .setNegativeButton(R.string.button_cancel, null);
        }
        builder.show();
    }

    private void showApplyFilterSetConfirmation(@NonNull String name,
            @NonNull FilterProfileDiff diff, DialogInterface.OnClickListener confirm) {
        new androidx.appcompat.app.AlertDialog.Builder(requireContext())
                .setTitle(getString(R.string.filter_set_apply_preview_title, name))
                .setMessage(buildApplyFilterSetPreviewMessage(diff))
                .setPositiveButton(R.string.checkbox_list_context_apply, confirm)
                .setNegativeButton(R.string.button_cancel, null)
                .show();
    }

    @NonNull
    private String buildApplyFilterSetPreviewMessage(@NonNull FilterProfileDiff diff) {
        StringBuilder message = new StringBuilder(diff.hasChanges()
                ? getString(R.string.filter_set_apply_preview_message,
                        diff.getEnableCount(), diff.getDisableCount(),
                        diff.getKeepEnabledCount())
                : getString(R.string.filter_set_apply_preview_no_changes));
        if (diff.weakensProtection()) {
            message.append('\n').append(getString(
                    R.string.filter_set_apply_preview_disable_warning));
        }
        if (diff.getMissingCount() > 0) {
            message.append('\n').append(getString(
                    R.string.filter_set_apply_preview_missing, diff.getMissingCount()));
        }
        return message.toString();
    }

    @NonNull
    private static FilterProfileDiff selectionImpact(List<HostsSource> sources, Set<String> target) {
        Set<String> availableUrls = new HashSet<>();
        Set<String> enabledUrls = new HashSet<>();
        for (HostsSource source : sources) {
            if (source.getId() != HostsSource.USER_SOURCE_ID && source.getUrl() != null) {
                availableUrls.add(source.getUrl());
                if (source.isEnabled()) enabledUrls.add(source.getUrl());
            }
        }
        return FilterProfileDiff.resolve(enabledUrls, target, availableUrls);
    }

    private void applyConfirmedFilterSet(@NonNull String name, @NonNull Set<String> enabledUrls,
            @Nullable String confirmedId, FilterProfileDiff reviewed, boolean identityOnly) {
        Context appCtx = requireContext().getApplicationContext();
        View status = coordinatorLayout.findViewById(R.id.filter_set_apply_status);
        TextView message = status.findViewById(R.id.filter_set_apply_message);
        View retry = status.findViewById(R.id.filter_set_apply_retry);
        // Only the latest confirmed request owns this view's progress or retry action.
        Object request = new Object();
        status.setTag(request);
        retry.setOnClickListener(null);
        retry.setVisibility(View.GONE);
        message.setText(R.string.notification_configuration_installing);
        status.setVisibility(View.VISIBLE);

        AppExecutors executors = AppExecutors.getInstance();
        HostsSourcesViewModel owner = mViewModel;
        submitConfirmedFilterSet(appCtx, owner, name, enabledUrls, confirmedId, reviewed, identityOnly,
                executors.diskIO())
                .whenCompleteAsync((refusalMessage, failure) -> {
            if (!identityOnly) owner.savedSetSelectionFinished();
            if (failure != null) timber.log.Timber.w(failure, "Could not apply saved filter set.");
            if (!status.isAttachedToWindow() || status.getTag() != request) return;
            status.setTag(null);
            if (failure != null) {
                message.setText(R.string.notification_configuration_failed);
                retry.setOnClickListener(v ->
                        applyConfirmedFilterSet(name, enabledUrls, confirmedId, reviewed, identityOnly));
                retry.setVisibility(View.VISIBLE);
            } else if (refusalMessage != 0) {
                message.setText(refusalMessage);
            } else {
                status.setVisibility(View.GONE);
                Toast.makeText(appCtx, R.string.filter_set_applied, Toast.LENGTH_SHORT).show();
            }
        }, executors.mainThread());
    }

    static CompletableFuture<Integer> submitConfirmedFilterSet(Context appCtx,
            HostsSourcesViewModel owner, String name, Set<String> enabledUrls,
            @Nullable String confirmedId, java.util.concurrent.Executor disk) {
        return submitConfirmedFilterSet(appCtx, owner, name, enabledUrls, confirmedId, null, false, disk);
    }

    private static CompletableFuture<Integer> submitConfirmedFilterSet(Context appCtx,
            HostsSourcesViewModel owner, String name, Set<String> enabledUrls,
            @Nullable String confirmedId, @Nullable FilterProfileDiff reviewed, boolean identityOnly,
            java.util.concurrent.Executor disk) {
        if (!identityOnly) owner.beginSavedSetSelection();
        try {
            return CompletableFuture.supplyAsync(() -> {
                boolean committed = false;
                try {
                    if (confirmedId == null) return R.string.filter_set_missing;
                    AppDatabase db = AppDatabase.getInstance(appCtx);
                    HostsSourceDao dao = db.hostsSourceDao();
                    db.beginTransaction();
                    try {
                        int error = FilterSetStore.confirmedProfileError(appCtx, name, confirmedId, enabledUrls);
                        if (error != 0) return error;
                        if (reviewed != null && !reviewed.hasSameImpact(
                                selectionImpact(dao.getAll(), enabledUrls))) {
                            return R.string.filter_set_changed_since_preview;
                        }
                        if (!identityOnly) dao.applySourceSelections(enabledUrls);
                        // Manage does not wait for source/rule writes. Refuse and roll them back
                        // if an edit won before this decision, including on the identity-only path.
                        error = FilterSetStore.confirmedProfileError(appCtx, name, confirmedId, enabledUrls);
                        if (error != 0) return error;
                        db.setTransactionSuccessful();
                    } finally {
                        db.endTransaction();
                    }
                    committed = !identityOnly;
                    FilterSetStore.activateCommittedProfile(appCtx, confirmedId, enabledUrls);
                    return 0;
                } finally {
                    if (!identityOnly) owner.finishSavedSetSelection(committed);
                }
            }, disk);
        } catch (java.util.concurrent.RejectedExecutionException error) {
            if (!identityOnly) owner.finishSavedSetSelection(false);
            CompletableFuture<Integer> apply = new CompletableFuture<>();
            apply.completeExceptionally(error);
            return apply;
        }
    }

    private void promptScheduleFilterSet() {
        // Let user schedule current selection or any saved set.
        Set<String> names = new HashSet<>(FilterSetStore.getSetNames(requireContext()));
        List<String> options = new ArrayList<>();
        options.add(getString(R.string.filter_set_schedule_current_selection));
        options.addAll(names);
        String[] arr = options.toArray(new String[0]);

        androidx.appcompat.app.AlertDialog picker = new androidx.appcompat.app.AlertDialog.Builder(requireContext())
                .setTitle(R.string.menu_schedule_filter_set)
                .setItems(arr, null)
                .setNegativeButton(R.string.button_cancel, null)
                .show();
        picker.getListView().setOnItemClickListener((parent, item, which, id) -> {
            if (which != 0) {
                picker.dismiss();
                promptScheduleForOne(arr[which], null);
                return;
            }
            // Leave Cancel available while waiting for prior writes. Nothing is saved yet.
            picker.getListView().setEnabled(false);
            Context appCtx = requireContext().getApplicationContext();
            View anchor = coordinatorLayout;
            AppExecutors executors = AppExecutors.getInstance();
            CompletableFuture.supplyAsync(() -> AppDatabase.getInstance(appCtx).hostsSourceDao()
                    .getEnabled().stream().map(HostsSource::getUrl).collect(Collectors.toSet()),
                    executors.diskIO()).whenCompleteAsync((urls, failure) -> {
                if (!picker.isShowing()) return;
                picker.dismiss();
                if (!anchor.isAttachedToWindow() || !isResumed()) return;
                if (failure == null) {
                    promptScheduleForOne(arr[which], urls);
                } else {
                    Toast.makeText(appCtx, R.string.source_edit_save_failed, Toast.LENGTH_SHORT).show();
                }
            }, executors.mainThread());
        });
    }

    @NonNull
    private String createScheduledSelectionName() {
        Set<String> names = FilterSetStore.getSetNames(requireContext());
        String baseName = getString(R.string.filter_set_schedule_current_selection_saved_name);
        String candidate = baseName;
        int suffix = 2;
        while (FilterSetStore.validateSetName(candidate, names)
                != FilterSetStore.SetNameValidation.OK) {
            candidate = baseName + " " + suffix;
            suffix++;
        }
        return candidate;
    }

    private void promptScheduleForOne(String name, @Nullable Set<String> pendingUrls) {
        Context context = requireContext();
        SchedulePicker picker = pendingUrls == null
                ? SchedulePicker.forSet(context, name) : SchedulePicker.unsaved();
        picker.show(context, name, R.string.filter_set_schedule_off, true,
                (cadence, day, hour, minute, label) -> {
                    if (cadence == FilterSetStore.SCHEDULE_OFF) {
                        if (pendingUrls == null) {
                            FilterSetStore.setSchedule(context, name, cadence);
                            FilterSetUpdateService.syncPreferences(context);
                        }
                    } else {
                        saveConfirmedSchedule(name, pendingUrls, cadence, day, hour, minute);
                    }
                    showScheduleApplied(label);
                });
    }

    private void saveConfirmedSchedule(String name, @Nullable Set<String> pendingUrls,
            int schedule, int weekdayIso, int hour, int minute) {
        if (pendingUrls != null) {
            FilterSetStore.saveScheduledSet(requireContext(), createScheduledSelectionName(),
                    pendingUrls, schedule, weekdayIso, hour, minute);
        } else {
            FilterSetStore.setSchedule(requireContext(), name, schedule, weekdayIso, hour, minute);
        }
        FilterSetUpdateService.syncPreferences(requireContext());
    }

    private void showScheduleApplied(@NonNull CharSequence scheduleLabel) {
        Toast.makeText(requireContext(), getString(R.string.filter_set_schedule_applied, scheduleLabel),
                Toast.LENGTH_SHORT).show();
    }

    /**
     * Shows a bottom sheet with source-creation choices.
     * Scheduling stays in the Sources toolbar and Manage schedules screen.
     */
    private void showAddSourceOptions() {
        if (!isResumed() || mAddSourceSheet != null) return;
        BottomSheetDialog dialog = new BottomSheetDialog(requireContext());
        mAddSourceSheet = dialog;
        dialog.setOnDismissListener(ignored -> {
            if (mAddSourceSheet == dialog) mAddSourceSheet = null;
        });
        View sheetView = getLayoutInflater().inflate(
                R.layout.hosts_add_options_sheet,
                (ViewGroup) requireView(),
                false
        );
        
        // Browse catalog option — opens Discover tab in HomeActivity (catalog is embedded there)
        View catalogOption = sheetView.findViewById(R.id.browseCatalogOption);
        catalogOption.setOnClickListener(v -> {
            if (!consumeAddSourceSheet(dialog)) return;
            Intent intent = new Intent(requireContext(), HomeActivity.class);
            intent.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            intent.putExtra(HomeActivity.EXTRA_NAV_DISCOVER, true);
            startActivity(intent);
        });
        
        // Add custom source option
        View customOption = sheetView.findViewById(R.id.addCustomOption);
        customOption.setOnClickListener(v -> {
            if (consumeAddSourceSheet(dialog)) startSourceEdition(null);
        });

        dialog.setContentView(sheetView);
        dialog.show();
    }

    private boolean consumeAddSourceSheet(BottomSheetDialog dialog) {
        // A queued tap may outlive its view, or arrive after a new sheet opens.
        if (mAddSourceSheet != dialog || !isResumed() || !dialog.isShowing()) return false;
        mAddSourceSheet = null;
        dialog.dismiss();
        return true;
    }

    @Override
    public void setEnabled(HostsSource source, boolean enabled) {
        this.mViewModel.setSourceEnabled(source, enabled);
    }

    @Override
    public void setGroupEnabled(List<Integer> sourceIds, boolean enabled) {
        mViewModel.setGroupEnabled(sourceIds, enabled);
    }

    @Override
    public void edit(HostsSource source) {
        startSourceEdition(source);
    }

    @Override
    public void updateSource(HostsSource source) {
        runUpdateSources(source);
    }

    @Override
    public void updateAllSources() {
        runUpdateSources(null);
    }

    private void startSourceEdition(@Nullable HostsSource source) {
        Intent intent = new Intent(requireContext(), SourceEditActivity.class);
        if (source != null) {
            intent.putExtra(SOURCE_ID, source.getId());
        }
        startActivity(intent);
    }

    /**
     * Update sources (download + parse) then apply the adblocking config.
     * If {@code source} is null, updates all enabled sources.
     */
    private void runUpdateSources(@Nullable HostsSource source) {
        this.mViewModel.updateSources(source == null ? null : source.getId());
    }
}
