package org.adaway.ui.source;

import android.content.ContentResolver;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.format.DateFormat;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.View;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AppCompatActivity;
import androidx.lifecycle.ViewModelProvider;

import org.adaway.R;
import org.adaway.databinding.SourceEditActivityBinding;
import org.adaway.db.AppDatabase;
import org.adaway.db.dao.HostsSourceDao;
import org.adaway.db.entity.HostsSource;
import org.adaway.helper.ThemeHelper;
import org.adaway.model.source.FilterListsSourceMetadata;
import org.adaway.ui.hosts.FilterSetUpdateService;
import org.adaway.util.AppExecutors;
import org.adaway.util.SourceHttpPolicy;

import java.time.DayOfWeek;
import java.time.format.TextStyle;
import java.util.Locale;

import static android.view.View.INVISIBLE;
import static android.view.View.VISIBLE;
import static java.util.Objects.requireNonNull;
import static org.adaway.ui.Animations.hideView;
import static org.adaway.ui.Animations.setHidden;
import static org.adaway.ui.Animations.setShown;
import static org.adaway.ui.Animations.showView;

/**
 * This activity create, edit and delete a hosts source.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
public class SourceEditActivity extends AppCompatActivity {
    /**
     * The source identifier extra.
     */
    public static final String SOURCE_ID = "sourceId";
    /**
     * Optional extras to prefill fields when adding a new source.
     */
    public static final String EXTRA_INITIAL_LABEL = "initialLabel";
    public static final String EXTRA_INITIAL_URL = "initialUrl";
    public static final String EXTRA_INITIAL_ALLOW = "initialAllow";
    public static final String EXTRA_INITIAL_REDIRECT = "initialRedirect";
    public static final String EXTRA_FILTER_LIST_ID = "filterListId";
    public static final String EXTRA_FILTER_LIST_NAME = "filterListName";
    public static final String EXTRA_FILTER_LIST_SYNTAX_IDS = "filterListSyntaxIds";
    public static final String EXTRA_FILTER_LIST_TAG_IDS = "filterListTagIds";
    public static final String EXTRA_FILTER_LIST_LANGUAGE_IDS = "filterListLanguageIds";
    public static final String EXTRA_FILTER_LIST_SELECTED_URL = "filterListSelectedUrl";
    /**
     * The any type mime type.
     */
    private static final String ANY_MIME_TYPE = "*/*";
    private static final String STATE_DRAFT = "sourceDraft";

    private static final int SCHEDULE_OFF = 0;
    private static final int SCHEDULE_DAILY = 1;
    private static final int SCHEDULE_WEEKLY = 2;

    private SourceEditActivityBinding binding;
    private HostsSourceDao hostsSourceDao;
    private SourceEditViewModel mViewModel;
    private ActivityResultLauncher<Intent> startActivityLauncher;
    private boolean editing;
    private boolean formInitialized;
    private boolean restoringState;
    private boolean filePicked;
    private HostsSource edited;
    private int initialFilterListId;
    @Nullable
    private int[] initialFilterListSyntaxIds;
    @Nullable
    private int[] initialFilterListTagIds;
    @Nullable
    private int[] initialFilterListLanguageIds;
    @Nullable
    private String initialFilterListName;
    @Nullable
    private String initialFilterListSelectedUrl;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ThemeHelper.applyTheme(this);
        /*
         * Set view content.
         */
        this.binding = SourceEditActivityBinding.inflate(getLayoutInflater());
        setContentView(this.binding.getRoot());
        /*
         * Configure actionbar.
         */
        ActionBar actionBar = getSupportActionBar();
        if (actionBar != null) {
            actionBar.setDisplayHomeAsUpEnabled(true);
        }
        /*
         * Get database access.
         */
        this.hostsSourceDao = AppDatabase.getInstance(this).hostsSourceDao();
        this.mViewModel = new ViewModelProvider(this).get(SourceEditViewModel.class);
        // Register for activity
        registerForStartActivity();
        // Set up values
        Bundle draft = savedInstanceState == null ? null : savedInstanceState.getBundle(STATE_DRAFT);
        checkInitialValueFromIntent(draft);
        this.mViewModel.getStatus().observe(this, this::renderMutationStatus);
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        if (!this.formInitialized) return;
        Bundle draft = new Bundle();
        draft.putString("label", requireNonNull(this.binding.labelEditText.getText()).toString());
        draft.putString("url", requireNonNull(this.binding.locationEditText.getText()).toString());
        draft.putString("file", this.binding.fileLocationTextView.getText().toString());
        draft.putBoolean("filePicked", this.filePicked);
        draft.putBoolean("isFile", this.binding.typeButtonGroup.getCheckedButtonId() == R.id.file_button);
        draft.putBoolean("allow", this.binding.allowFormatButton.isChecked());
        draft.putBoolean("redirect", this.binding.redirectedHostsCheckbox.isChecked());
        outState.putBundle(STATE_DRAFT, draft);
    }

    @Override
    protected void onRestoreInstanceState(@NonNull Bundle savedInstanceState) {
        // Restoring a checked type is not a request to launch the document picker.
        this.restoringState = true;
        try {
            super.onRestoreInstanceState(savedInstanceState);
        } finally {
            this.restoringState = false;
        }
        renderMutationStatus(this.mViewModel.getStatus().getValue());
    }

    private void registerForStartActivity() {
        this.startActivityLauncher = registerForActivityResult(new StartActivityForResult(), result -> {
            Uri uri;
            Intent data = result.getData();
            if (result.getResultCode() == RESULT_OK
                    && data != null
                    && (uri = data.getData()) != null) {
                if (!ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) {
                    this.binding.fileLocationTextView.setError(getString(R.string.source_edit_location_invalid));
                    return;
                }
                if (!SourceDocumentAccess.canSelect(getContentResolver(), uri, data.getFlags())) {
                    this.binding.fileLocationTextView.setError(getString(R.string.source_edit_file_grant_denied));
                    return;
                }
                this.binding.fileLocationTextView.setText(uri.toString());
                this.filePicked = true;
                this.binding.fileLocationTextView.setError(null);
            }
        });
    }

    private void checkInitialValueFromIntent(@Nullable Bundle draft) {
        Intent intent = getIntent();
        int sourceId = intent.getIntExtra(SOURCE_ID, -1);
        this.editing = sourceId != -1;
        if (draft != null) {
            this.filePicked = draft.getBoolean("filePicked");
            this.binding.labelEditText.setText(draft.getString("label"));
            this.binding.locationEditText.setText(draft.getString("url"));
            this.binding.fileLocationTextView.setText(draft.getString("file"));
            this.binding.typeButtonGroup.check(draft.getBoolean("isFile")
                    ? R.id.file_button : R.id.url_button);
            this.binding.formatButtonGroup.check(draft.getBoolean("allow")
                    ? R.id.allow_format_button : R.id.block_format_button);
            this.binding.redirectedHostsCheckbox.setChecked(draft.getBoolean("redirect"));
            initializeForm();
        }
        if (this.editing) {
            renderFormState();
            AppExecutors.getInstance().diskIO().execute(() -> {
                HostsSource source = this.hostsSourceDao.getById(sourceId).orElse(null);
                AppExecutors.getInstance().mainThread().execute(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (source == null) {
                        if (!this.mViewModel.isMutationBlocked()) {
                            Toast.makeText(this, R.string.source_edit_missing, Toast.LENGTH_SHORT).show();
                        }
                        finish();
                        return;
                    }
                    this.edited = source;
                    if (!this.formInitialized) {
                        // Material buttons ignore setChecked while disabled. Bind listeners
                        // after the source has supplied its initial type and format.
                        setFormEnabled(true);
                        applyInitialValues(source);
                        initializeForm();
                    }
                    invalidateOptionsMenu();
                });
            });
        } else {
            setTitle(R.string.source_edit_add_title);
            // Prefill from optional extras
            String initialLabel = intent.getStringExtra(EXTRA_INITIAL_LABEL);
            if (draft == null && initialLabel != null) {
                this.binding.labelEditText.setText(initialLabel);
            }
            String initialUrl = intent.getStringExtra(EXTRA_INITIAL_URL);
            if (draft == null && initialUrl != null) {
                this.binding.typeButtonGroup.check(R.id.url_button);
                this.binding.locationEditText.setText(initialUrl);
            }
            boolean initialAllow = intent.getBooleanExtra(EXTRA_INITIAL_ALLOW, false);
            boolean initialRedirect = intent.getBooleanExtra(EXTRA_INITIAL_REDIRECT, false);
            this.initialFilterListId = intent.getIntExtra(EXTRA_FILTER_LIST_ID, 0);
            this.initialFilterListName = intent.getStringExtra(EXTRA_FILTER_LIST_NAME);
            this.initialFilterListSyntaxIds = intent.getIntArrayExtra(EXTRA_FILTER_LIST_SYNTAX_IDS);
            this.initialFilterListTagIds = intent.getIntArrayExtra(EXTRA_FILTER_LIST_TAG_IDS);
            this.initialFilterListLanguageIds =
                    intent.getIntArrayExtra(EXTRA_FILTER_LIST_LANGUAGE_IDS);
            this.initialFilterListSelectedUrl =
                    intent.getStringExtra(EXTRA_FILTER_LIST_SELECTED_URL);
            if (draft == null) {
                this.binding.blockFormatButton.setChecked(!initialAllow);
                this.binding.allowFormatButton.setChecked(initialAllow);
                this.binding.redirectedHostsCheckbox.setChecked(!initialAllow && initialRedirect);
                initializeForm();
            }
            hideAddSourceAdvancedControls();
        }
    }

    private void initializeForm() {
        this.formInitialized = true;
        bindLocation();
        bindFormats();
        renderFormState();
    }

    private void renderFormState() {
        boolean isFile = this.binding.typeButtonGroup.getCheckedButtonId() == R.id.file_button;
        setFormEnabled(this.formInitialized && !this.mViewModel.isMutationBlocked());
        this.binding.urlTextInputLayout.setVisibility(isFile ? INVISIBLE : VISIBLE);
        this.binding.fileLocationTextView.setVisibility(isFile ? VISIBLE : INVISIBLE);
        int redirectVisibility = this.binding.allowFormatButton.isChecked() ? View.GONE : VISIBLE;
        this.binding.redirectedHostsCheckbox.setVisibility(redirectVisibility);
        this.binding.redirectedHostsWarningTextView.setVisibility(redirectVisibility);
        if (!this.editing) hideAddSourceAdvancedControls();
    }

    private void setFormEnabled(boolean enabled) {
        boolean isFile = this.binding.typeButtonGroup.getCheckedButtonId() == R.id.file_button;
        this.binding.labelEditText.setEnabled(enabled);
        this.binding.urlButton.setEnabled(enabled);
        this.binding.fileButton.setEnabled(enabled);
        this.binding.blockFormatButton.setEnabled(enabled);
        this.binding.allowFormatButton.setEnabled(enabled);
        this.binding.redirectedHostsCheckbox.setEnabled(enabled);
        this.binding.locationEditText.setEnabled(enabled && !isFile);
        this.binding.fileLocationTextView.setEnabled(enabled);
    }

    private void hideAddSourceAdvancedControls() {
        this.binding.formatTextView.setVisibility(View.GONE);
        this.binding.formatButtonGroup.setVisibility(View.GONE);
        this.binding.redirectedHostsCheckbox.setVisibility(View.GONE);
        this.binding.redirectedHostsWarningTextView.setVisibility(View.GONE);
    }

    private void applyInitialValues(HostsSource source) {
        this.binding.labelEditText.setText(source.getLabel());
        this.binding.blockFormatButton.setChecked(!source.isAllowEnabled());
        this.binding.allowFormatButton.setChecked(source.isAllowEnabled());
        switch (source.getType()) {
            case URL:
                this.binding.typeButtonGroup.check(R.id.url_button);
                this.binding.locationEditText.setText(source.getUrl());
                break;
            case FILE:
                this.binding.typeButtonGroup.check(R.id.file_button);
                this.binding.fileLocationTextView.setText(source.getUrl());
                this.binding.fileLocationTextView.setVisibility(VISIBLE);
                this.binding.urlTextInputLayout.setVisibility(INVISIBLE);
                break;
        }
        this.binding.redirectedHostsCheckbox.setChecked(source.isRedirectEnabled());
        if (source.isAllowEnabled()) {
            setHidden(this.binding.redirectedHostsCheckbox);
            setHidden(this.binding.redirectedHostsWarningTextView);
        } else {
            setShown(this.binding.redirectedHostsCheckbox);
            setShown(this.binding.redirectedHostsWarningTextView);
        }
    }

    private void bindLocation() {
        this.binding.typeButtonGroup.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (this.restoringState) return;
            // Keep always one button checked
            if (group.getCheckedButtonId() == View.NO_ID) {
                group.check(checkedId);
                return;
            }
            if (isChecked) {
                boolean isFile = checkedId == R.id.file_button;
                this.binding.locationEditText.setEnabled(!isFile);
                if (isFile) {
                    openDocument();
                }
                this.binding.urlTextInputLayout.setVisibility(isFile ? INVISIBLE : VISIBLE);
                this.binding.fileLocationTextView.setVisibility(isFile ? VISIBLE : INVISIBLE);
            }
        });
        this.binding.fileLocationTextView.setOnClickListener(view -> openDocument());
    }

    private void bindFormats() {
        this.binding.blockFormatButton.addOnCheckedChangeListener((button, isChecked) -> {
            if (this.restoringState) return;
            if (isChecked) {
                showView(this.binding.redirectedHostsCheckbox);
                showView(this.binding.redirectedHostsWarningTextView);
            } else {
                hideView(this.binding.redirectedHostsCheckbox);
                hideView(this.binding.redirectedHostsWarningTextView);
            }
        });
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        MenuInflater inflater = getMenuInflater();
        inflater.inflate(R.menu.source_edit_menu, menu);
        menu.findItem(R.id.delete_action).setVisible(this.editing);
        menu.findItem(R.id.auto_update_action).setVisible(this.editing);
        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        boolean ready = !this.mViewModel.isMutationBlocked()
                && (!this.editing || this.edited != null);
        menu.findItem(R.id.apply_action).setEnabled(ready);
        menu.findItem(R.id.delete_action).setEnabled(ready);
        menu.findItem(R.id.auto_update_action).setEnabled(ready);
        return super.onPrepareOptionsMenu(menu);
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        if ((item.getItemId() == R.id.apply_action || item.getItemId() == R.id.delete_action
                || item.getItemId() == R.id.auto_update_action)
                && (this.mViewModel.isMutationBlocked()
                || (this.editing && this.edited == null))) {
            return true;
        }
        // Check item identifier
        if (item.getItemId() == R.id.delete_action) {
            confirmDeleteSource();
            return true;
        } else if (item.getItemId() == R.id.apply_action) {
            HostsSource source = validate();
            if (source == null) {
                return true;
            }
            this.mViewModel.saveSource(this.editing ? this.edited.getId() : -1, source, this.filePicked);
            return true;
        } else if (item.getItemId() == R.id.auto_update_action) {
            if (!this.editing) {
                return false;
            }
            HostsSource source = validate();
            if (source == null) {
                return true;
            }
            if (!this.edited.getUrl().equals(source.getUrl())) {
                (this.binding.typeButtonGroup.getCheckedButtonId() == R.id.url_button
                        ? this.binding.locationEditText : this.binding.fileLocationTextView)
                        .setError(getString(R.string.source_edit_schedule_save_first));
                return true;
            }
            promptAutoUpdateSchedule(this.edited.getUrl());
            return true;
        }
        return false;
    }

    private void confirmDeleteSource() {
        HostsSource source = this.edited;
        if (source == null) {
            return;
        }
        new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle(R.string.source_edit_delete_confirm_title)
                .setMessage(getString(
                        R.string.source_edit_delete_confirm_message,
                        source.getLabel()))
                .setNegativeButton(R.string.button_cancel, null)
                .setPositiveButton(R.string.source_edit_delete_confirm_action,
                        (dialog, which) -> this.mViewModel.deleteSource(source.getId()))
                .show();
    }

    private void renderMutationStatus(SourceEditViewModel.Status status) {
        if (isFinishing() || isDestroyed()) return;
        renderFormState();
        invalidateOptionsMenu();
        if (status == SourceEditViewModel.Status.SUCCEEDED) {
            finish();
            return;
        }
        if (status != SourceEditViewModel.Status.IDLE) {
            this.binding.locationEditText.setError(null);
            this.binding.fileLocationTextView.setError(null);
        }
        if (status.mError != 0) {
            if (this.binding.typeButtonGroup.getCheckedButtonId() == R.id.url_button) {
                this.binding.locationEditText.setError(getString(status.mError));
            } else {
                this.binding.fileLocationTextView.setError(getString(status.mError));
            }
        }
    }

    private void promptAutoUpdateSchedule(String url) {
        CharSequence[] scheduleOptions = new CharSequence[]{
                getString(R.string.filter_set_schedule_off),
                getString(R.string.filter_set_schedule_daily),
                getString(R.string.filter_set_schedule_weekly)
        };
        new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle(R.string.source_edit_auto_update)
                .setItems(scheduleOptions, (d, which) -> {
                    if (which == 0) {
                        SourceScheduleStore.save(this, url, SCHEDULE_OFF, 1, 3, 0);
                        FilterSetUpdateService.enable(this);
                        return;
                    }
                    if (which == 1) {
                        pickTime((hour, minute) -> {
                            SourceScheduleStore.save(this, url, SCHEDULE_DAILY, 1, hour, minute);
                            FilterSetUpdateService.enable(this);
                        });
                        return;
                    }
                    pickDayOfWeek(dowIso -> pickTime((hour, minute) -> {
                        SourceScheduleStore.save(this, url, SCHEDULE_WEEKLY, dowIso, hour, minute);
                        FilterSetUpdateService.enable(this);
                    }));
                })
                .setNegativeButton(R.string.button_cancel, null)
                .show();
    }

    private interface TimePicked {
        void onPicked(int hour24, int minute);
    }

    private void pickTime(@NonNull TimePicked picked) {
        java.util.Calendar c = java.util.Calendar.getInstance();
        int hour = c.get(java.util.Calendar.HOUR_OF_DAY);
        int minute = c.get(java.util.Calendar.MINUTE);
        new android.app.TimePickerDialog(
                this,
                (view, hourOfDay, minuteOfHour) -> picked.onPicked(hourOfDay, minuteOfHour),
                hour,
                minute,
                DateFormat.is24HourFormat(this)
        ).show();
    }

    private interface DayPicked {
        void onPicked(int isoDay);
    }

    private void pickDayOfWeek(@NonNull DayPicked picked) {
        new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle(R.string.filter_set_schedule_pick_day)
                .setItems(getWeekdayLabels(), (d, which) -> picked.onPicked(which + 1))
                .setNegativeButton(R.string.button_cancel, null)
                .show();
    }

    @NonNull
    private String[] getWeekdayLabels() {
        String[] labels = new String[DayOfWeek.values().length];
        for (int i = 0; i < labels.length; i++) {
            labels[i] = DayOfWeek.of(i + 1)
                    .getDisplayName(TextStyle.FULL, Locale.getDefault());
        }
        return labels;
    }

    private HostsSource validate() {
        String label = requireNonNull(this.binding.labelEditText.getText()).toString().trim();
        String url;
        if (this.binding.typeButtonGroup.getCheckedButtonId() == R.id.url_button) {
            url = requireNonNull(this.binding.locationEditText.getText()).toString().trim();
            if (url.isEmpty()) {
                this.binding.locationEditText.setError(getString(R.string.source_edit_url_location_required));
                return null;
            }
            if (url.contains(" ") || !SourceHttpPolicy.isRemoteUrl(url)) {
                this.binding.locationEditText.setError(getString(R.string.source_edit_location_invalid));
                return null;
            }
        } else {
            url = this.binding.fileLocationTextView.getText().toString();
            if (!HostsSource.isValidUrl(url)) {
                this.binding.fileLocationTextView.setError(getString(R.string.source_edit_location_invalid));
                return null;
            }
        }
        if (label.isEmpty()) {
            String host = Uri.parse(url).getHost();
            label = host != null && !host.isEmpty() ? host : url;
        }
        HostsSource source = new HostsSource();
        source.setLabel(label);
        source.setUrl(url);
        boolean allowFormat = this.binding.allowFormatButton.isChecked();
        source.setAllowEnabled(allowFormat);
        source.setRedirectEnabled(!allowFormat && this.binding.redirectedHostsCheckbox.isChecked());
        if (!this.editing && this.initialFilterListId > 0) {
            FilterListsSourceMetadata.apply(source, this.initialFilterListId,
                    this.initialFilterListName, this.initialFilterListSyntaxIds,
                    this.initialFilterListTagIds, this.initialFilterListLanguageIds,
                    this.initialFilterListSelectedUrl != null ? this.initialFilterListSelectedUrl
                            : url);
        } else if (this.editing && this.edited != null
                && url.equals(this.edited.getUrl())) {
            FilterListsSourceMetadata.copy(this.edited, source);
        }
        return source;
    }

    private void openDocument() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(ANY_MIME_TYPE);
        this.startActivityLauncher.launch(intent);
    }
}
