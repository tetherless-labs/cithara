package com.gesaracino.cithara.ui.dialog;

import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.lan.LanRemoteSession;
import com.gesaracino.cithara.lan.LanRemoteState;
import com.gesaracino.cithara.util.SleepTimerManager;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.textfield.TextInputEditText;

/**
 * The sleep timer, in a sheet over the player with a drag handle, like the lyrics. It lists the
 * durations, "End of track" and "Custom…" (minutes typed in place), and, while a timer runs, says
 * what it will do and offers to cancel it. Picking an option tells the listener and closes the sheet.
 */
public class SleepTimerDialog extends BottomSheetDialogFragment {

    public static final String TAG = "SleepTimerDialog";

    public interface SleepTimerListener {
        void onTimerSet(int minutes);
        void onTimerCancelled();

        /** Called when the user picks "End of track" (stop after current song). */
        default void onEndOfTrackSet() {}
    }

    // Sentinel values — must not collide with real minute counts.
    private static final int END_OF_TRACK = -2;
    private static final int CUSTOM       = -1;

    /**
     * Minute values parallel to {@code R.array.sleep_timer_duration_labels}.
     * END_OF_TRACK and CUSTOM must be the last two entries.
     */
    private static final int[] MINUTE_VALUES = {5, 10, 15, 20, 30, 45, 60, END_OF_TRACK, CUSTOM};

    private SleepTimerListener listener;

    public void setSleepTimerListener(SleepTimerListener listener) {
        this.listener = listener;
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // The listener is not kept across a recreation (a rotation): a sheet that cannot act closes.
        if (savedInstanceState != null && listener == null) dismissAllowingStateLoss();
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.bottom_sheet_sleep_timer, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        bindActiveTimer(view);
        bindOptions(view);
        bindCustom(view);
    }

    @Override
    public void onStart() {
        super.onStart();
        // Open at full height: the list is short, and a phone on its side has little room.
        if (getDialog() instanceof BottomSheetDialog) {
            BottomSheetBehavior<?> behavior = ((BottomSheetDialog) getDialog()).getBehavior();
            behavior.setSkipCollapsed(true);
            behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
        }
    }

    private void bindActiveTimer(View root) {
        boolean remote = LanRemoteSession.isActive();
        LanRemoteState remoteState = LanRemoteSession.current();
        boolean timerActive = remote ? remoteState.getTimerActive() : SleepTimerManager.getInstance().isActive();

        View activeRow = root.findViewById(R.id.sleep_timer_active_row);
        activeRow.setVisibility(timerActive ? View.VISIBLE : View.GONE);
        if (!timerActive) return;

        boolean isEndOfTrack = remote ? remoteState.getTimerEndOfTrack() : SleepTimerManager.getInstance().isEndOfTrack();
        String status;
        if (isEndOfTrack) {
            status = getString(R.string.sleep_timer_dialog_end_of_track_active);
        } else {
            String remaining = remote ? remoteState.getTimerRemaining() : SleepTimerManager.getInstance().getRemainingFormatted();
            status = getString(R.string.sleep_timer_dialog_active_message, remaining);
        }
        ((TextView) root.findViewById(R.id.sleep_timer_status)).setText(status);

        root.findViewById(R.id.sleep_timer_cancel).setOnClickListener(v -> {
            if (listener != null) listener.onTimerCancelled();
            dismiss();
        });
    }

    /** One 56dp row per duration, built from the localized labels. */
    private void bindOptions(View root) {
        LinearLayout options = root.findViewById(R.id.sleep_timer_options);
        String[] labels = getResources().getStringArray(R.array.sleep_timer_duration_labels);
        int rowHeight = Math.round(56 * getResources().getDisplayMetrics().density);
        int padding = Math.round(24 * getResources().getDisplayMetrics().density);

        TypedValue ripple = new TypedValue();
        requireContext().getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);

        for (int i = 0; i < labels.length && i < MINUTE_VALUES.length; i++) {
            int value = MINUTE_VALUES[i];
            TextView row = new TextView(requireContext());
            row.setText(labels[i]);
            row.setMinHeight(rowHeight);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(padding, 0, padding, 0);
            row.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyLarge);
            row.setBackgroundResource(ripple.resourceId);
            row.setClickable(true);
            row.setFocusable(true);
            row.setOnClickListener(v -> onOptionPicked(root, value));
            options.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    private void onOptionPicked(View root, int value) {
        if (value == CUSTOM) {
            View customRow = root.findViewById(R.id.sleep_timer_custom_row);
            customRow.setVisibility(View.VISIBLE);
            root.findViewById(R.id.sleep_timer_custom_minutes).requestFocus();
            return;
        }
        if (listener != null) {
            if (value == END_OF_TRACK) listener.onEndOfTrackSet();
            else listener.onTimerSet(value);
        }
        dismiss();
    }

    private void bindCustom(View root) {
        TextInputEditText minutes = root.findViewById(R.id.sleep_timer_custom_minutes);
        MaterialButton set = root.findViewById(R.id.sleep_timer_custom_set);
        set.setOnClickListener(v -> setCustom(minutes));
        minutes.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId != EditorInfo.IME_ACTION_DONE) return false;
            setCustom(minutes);
            return true;
        });
    }

    private void setCustom(TextInputEditText field) {
        CharSequence text = field.getText();
        if (TextUtils.isEmpty(text)) return;
        try {
            int minutes = Integer.parseInt(text.toString().trim());
            if (minutes <= 0) return;
            if (listener != null) listener.onTimerSet(minutes);
            dismiss();
        } catch (NumberFormatException ignored) {
            // maxLength 4 and a number keyboard: only an empty or odd paste lands here.
        }
    }
}
